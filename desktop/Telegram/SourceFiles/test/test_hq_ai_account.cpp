#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_local.h"
#include "ayu/ai/hq_ai_provider.h"
#include "rpl/rpl.h"
#include <QtCore/QCoreApplication>
#include <QtCore/QDateTime>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QUrlQuery>
#include <QtNetwork/QTcpServer>
#include <QtNetwork/QTcpSocket>
#include <QtNetwork/QNetworkProxy>
#include <QtNetwork/QNetworkReply>
#include <openssl/rsa.h>
#include <openssl/sha.h>
#include <openssl/objects.h>
#include <cassert>

namespace base::assertion {
void log(const char *, const char *, int) { std::abort(); }
} // namespace base::assertion

namespace {

QUrl browser;
QJsonObject disk;
QString client, subject, fault;
int port = 0, refreshes = 0, exchanges = 0, cancelled = 0, changed = 0;
bool failWrite = false;
RSA *key = nullptr;

QByteArray Encode(const QByteArray &bytes) {
	return bytes.toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals);
}

QString Big(const BIGNUM *bn) {
	auto data = QByteArray(BN_num_bytes(bn), Qt::Uninitialized);
	BN_bn2bin(bn, reinterpret_cast<unsigned char*>(data.data()));
	return QString::fromLatin1(Encode(data));
}

QByteArray Json(const QJsonObject &obj) {
	return QJsonDocument(obj).toJson(QJsonDocument::Compact);
}

QString Jwt() {
	const auto query = QUrlQuery(browser);
	auto body = QJsonObject{
		{ "iss", fault == "issuer" ? "wrong" : "https://auth.openai.com" },
		{ "aud", fault == "aud" ? "bad" : "issued" },
		{ "exp", QDateTime::currentSecsSinceEpoch() + (fault == "expired" ? -1 : 900) },
		{ "nonce", fault == "nonce" ? QString("bad") : query.queryItemValue("nonce") },
		{ "sub", fault == "other" ? "other" : "user" },
		{ "email", "test@example.invalid" },
	};
	const auto input = Encode(R"({"kid":"one","alg":"RS256"})") + '.' + Encode(Json(body));
	unsigned char hash[32], signature[256];
	unsigned int size = 0;
	SHA256(reinterpret_cast<const unsigned char*>(input.data()), input.size(), hash);
	assert(RSA_sign(NID_sha256, hash, 32, signature, &size, key));
	if (fault == "signature") {
		signature[0] ^= 1;
	}
	return QString::fromLatin1(input + '.' + Encode(QByteArray(
		reinterpret_cast<char*>(signature), size)));
}

void Serve(QTcpSocket *socket) {
	const auto raw = socket->peek(socket->bytesAvailable());
	const auto split = raw.indexOf("\r\n\r\n");
	if (split < 0) return;
	const auto data = raw.mid(split + 4);
	for (const auto &line : raw.left(split).split('\n')) {
		if (line.toLower().startsWith("content-length:") && data.size() < line.mid(15).toInt()) return;
	}
	socket->readAll();
	auto status = QByteArray("200 OK");
	auto obj = QJsonObject();
	if (raw.startsWith("GET /.well-known/jwks.json ") && fault == "blocked") {
		status = "403 Forbidden";
		obj["error"] = QJsonObject{ { "code", "unsupported_country_region_territory" } };
	} else if (raw.startsWith("GET /.well-known/jwks.json ")) {
		obj["keys"] = QJsonArray{ QJsonObject{
			{ "kid", "one" }, { "kty", "RSA" },
			{ "n", Big(RSA_get0_n(key)) }, { "e", Big(RSA_get0_e(key)) },
		} };
	} else if (raw.startsWith("GET /.well-known/openid-configuration ")) {
		obj["revocation_endpoint"] = HqAi::Local::AuthUrl("/revoke").toString();
	} else if (raw.startsWith("POST /revoke ")) {
		assert(data.contains("token=rotated"));
	} else {
		assert(raw.startsWith("POST /api/accounts/oauth/token "));
		const auto form = QUrlQuery(QString::fromLatin1(data));
		assert(form.queryItemValue("client_id") == "issued");
		if (form.queryItemValue("grant_type") == "refresh_token") {
			++refreshes;
			assert(form.queryItemValue("refresh_token") == "original");
			if (fault == "offline" || fault == "revoked") {
				status = fault == "offline" ? "503 Offline" : "400 Bad";
				obj["error"] = "invalid_grant";
			} else {
				obj = { { "access_token", "renewed" }, { "refresh_token", "rotated" },
					{ "expires_in", 3600 } };
			}
		} else {
			++exchanges;
			if (fault == "invalid_grant") {
				status = "400 Bad";
			}
			const auto query = QUrlQuery(browser);
			assert(form.queryItemValue("redirect_uri") == query.queryItemValue("redirect_uri"));
			const auto verifier = form.queryItemValue("code_verifier").toLatin1();
			unsigned char hash[32];
			SHA256(reinterpret_cast<const unsigned char*>(verifier.data()), verifier.size(), hash);
			assert(Encode(QByteArray(reinterpret_cast<char*>(hash), 32)) ==
				query.queryItemValue("code_challenge").toLatin1());
			obj = { { "access_token", "test-access" }, { "refresh_token", "original" },
				{ "id_token", Jwt() }, { "expires_in", 1 },
				{ "scope", fault == "scope" ? "openid" : "openid chatgpt.tokens.use.direct" } };
		}
	}
	if (fault == "invalid_grant") {
		obj = { { "error", "invalid_grant" } };
	}
	const auto bytes = Json(obj);
	socket->write("HTTP/1.1 " + status + "\r\nConnection: close\r\nContent-Length: "
		+ QByteArray::number(bytes.size()) + "\r\n\r\n" + bytes);
	socket->disconnectFromHost();
}

void Wait(std::function<bool()> ready) {
	const auto until = QDeadlineTimer(4000);
	while (!ready()) {
		assert(!until.hasExpired());
		QCoreApplication::processEvents(QEventLoop::AllEvents, 20);
		QCoreApplication::sendPostedEvents(nullptr, QEvent::DeferredDelete);
	}
}

void Callback(bool bad = false, QByteArray method = "GET", QByteArray host = {}) {
	const auto query = QUrlQuery(browser);
	const auto url = QUrl(query.queryItemValue("redirect_uri", QUrl::FullyDecoded));
	auto socket = QTcpSocket();
	socket.setProxy(QNetworkProxy::NoProxy);
	socket.connectToHost(QHostAddress::LocalHost, url.port());
	assert(socket.waitForConnected());
	const auto state = bad ? QByteArray("wrong") : query.queryItemValue("state").toLatin1();
	socket.write(method + " /auth/callback?state=" + state + "&client_id=issued&"
		+ (fault == "denied" ? "error=access_denied" : "code=fake") + " HTTP/1.1\r\nHost: "
		+ (host.isEmpty() ? url.authority().toLatin1() : host) + "\r\n\r\n");
	Wait([&] { return socket.state() == QAbstractSocket::UnconnectedState; });
	const auto response = socket.readAll();
	assert(response.startsWith(bad || method != "GET" || !host.isEmpty()
		? "HTTP/1.1 404" : "HTTP/1.1 200"));
	assert(!response.contains(state));
}

} // namespace

namespace HqAi {
QString ErrorText(const Failure &failure) { return QString("refused %1").arg(failure.status); }
QString ErrorCode(const Failure &failure) { return failure.code; }
void CancelRequests() { ++cancelled; }
namespace Local {
QJsonObject Read() { return disk; }
void SaveLater(QJsonObject record, std::function<void(bool)> done) {
	done(Save(record));
}

bool Save(const QJsonObject &record) {
	if (failWrite) return false;
	disk = record;
	return true;
}
QString Host() { return "urn:uuid:fake"; }
QString Client() { return client; }
bool Matches(const QString &sub) { return subject == sub; }
bool Registered(const QJsonObject &record, bool enabled) {
	subject = record["sub"].toString();
	client = record["client_id"].toString();
	return enabled;
}
void Changed() { ++changed; }
void Configure(QNetworkAccessManager &manager) { manager.setProxy(QNetworkProxy::NoProxy); }
QUrl AuthUrl(const QString &path) { return QUrl(QString("http://127.0.0.1:%1").arg(port) + path); }
bool Open(const QUrl &url) { browser = url; return true; }
QString Translate(const char *en, const char *) { return QString::fromUtf8(en); }
} // namespace Local
} // namespace HqAi

int main(int argc, char **argv) {
	using namespace HqAi;
	auto app = QCoreApplication(argc, argv);
	auto server = QTcpServer();
	server.setProxy(QNetworkProxy::NoProxy);
	assert(server.listen(QHostAddress::LocalHost));
	port = server.serverPort();
	QObject::connect(&server, &QTcpServer::newConnection, [&] {
		const auto socket = server.nextPendingConnection();
		QObject::connect(socket, &QTcpSocket::readyRead, [=] { Serve(socket); });
	});
	key = RSA_new();
	auto exponent = BN_new();
	BN_set_word(exponent, RSA_F4);
	assert(RSA_generate_key_ex(key, 2048, exponent, nullptr));
	BN_free(exponent);
	auto busy = QTcpServer();
	busy.listen(QHostAddress::LocalHost, 1455);
	SignIn([](QString, bool) {});
	Wait([] { return !browser.isEmpty(); });
	const auto initial = QUrlQuery(browser);
	assert(QUrl(initial.queryItemValue("redirect_uri", QUrl::FullyDecoded)).port() != 1455);
	assert(initial.queryItemValue("client_id") == "dynamic_agent_client");
	assert(initial.queryItemValue("agent_name_hint") == "HQGram");
	assert(initial.queryItemValue("code_challenge_method") == "S256");
	Callback(true);
	Callback(false, "POST");
	Callback(false, "GET", "localhost");
	Callback(false, "GET", QByteArray(16384, 'x'));
	assert(SigningIn() && !exchanges);
	CancelSignIn();
	assert(!SigningIn());
	auto login = [&](QString mode, bool success) {
		fault = mode;
		auto finished = false;
		browser.clear();
		SignIn([&](QString error, bool) {
			assert(error.isEmpty() == success);
			finished = true;
		});
		Wait([&] { return finished || !browser.isEmpty(); });
		if (fault == "blocked") {
			assert(finished && browser.isEmpty() && !SigningIn());
			return;
		}
		Callback();
		Wait([&] { return finished; });
	};
	login("blocked", false);
	login("denied", false);
	assert(!exchanges);
	for (auto mode : { "nonce", "aud", "issuer", "signature", "expired" }) {
		login(mode, false);
		assert(!SignedIn());
	}
	login("invalid_grant", false);
	login("scope", true);
	assert(QUrlQuery(browser).queryItemValue("client_id") == "issued");
	assert(SignedIn() && !Enabled());
	login("other", false);
	assert(disk["sub"] == "user" && !Enabled());
	login("", true);
	assert(Enabled());
	SetModel("first");
	SetEffort("high");
	SetModel("second");
	assert(Effort().isEmpty());
	SetEffort("xhigh");
	SetEffort("ultra");
	SetEffort("persistent");
	assert(Effort() == "xhigh");
	SetModel("first");
	assert(Effort() == "high");
	SetEffort({});
	assert(Effort().isEmpty());
	SetModel("second");
	assert(Effort() == "xhigh");
	assert(ActiveProvider().subscription() && ActiveProvider().name == "ChatGPT");
	assert(ActiveProvider().images && ActiveProvider().files);
	auto providerChanges = 0;
	auto providerLifetime = rpl::lifetime();
	ProviderChanges() | rpl::on_next([&] { ++providerChanges; }, providerLifetime);
	assert(Providers().empty());
	const auto subscriptionModel = ModelSlug();
	Permit(1, 99);
	AcceptChat(9);
	SetCapabilities(true, true, true, 32000);
	assert(ActiveProvider().context == 32000);
	const auto oldChat = QJsonObject{{"current", "subscription-current"},
		{"conversations", QJsonArray{QJsonObject{{"id", "subscription-current"}, {"title", "Subscription conversation"}}}},
		{"automatic", QJsonArray{"archive"}}, {"public_channels", true}, {"news", true}};
	assert(SaveChatData(1, oldChat));
	auto openai = Provider();
	openai.id = "openai";
	openai.name = "OpenAI";
	openai.base = QUrl("https://api.openai.com/v1");
	openai.images = openai.files = true;
	const auto openaiKey = QByteArray("sk-test-only-openai-1234");
	const auto initialCancelled = cancelled;
	assert(ConnectProvider(openai, openaiKey));
	assert(cancelled > initialCancelled && changed > 0);
	assert(SignedIn() && Enabled() && !ActiveProvider().subscription());
	assert(ActiveProvider().maskedKey == QString::fromUtf8("sk-…1234"));
	assert(Providers().size() == 1 && Providers()[0].id == "openai");
	assert(ModelSlug().isEmpty() && Effort().isEmpty());
	assert(ActiveProvider().images && ActiveProvider().files && ActiveProvider().context == 0);
	assert(!Permitted(1, 99) && !ChatIntroduced(9) && ChatData(1).isEmpty());
	auto token = QByteArray();
	WithToken(&app, [&](QByteArray value, QString error) {
		assert(error.isEmpty());
		token = value;
	});
	assert(token == openaiKey);
	SetModel("first");
	SetEffort("low");
	SetCapabilities(false, false, false, 8000);
	assert(ActiveProvider().context == 8000 && !ActiveProvider().tools);
	SetModel("vision");
	SetCapabilities(true, true, false, 64000);
	assert(ActiveProvider().images && ActiveProvider().context == 64000);
	SetModel("first");
	assert(Effort() == "low" && !ActiveProvider().tools && !ActiveProvider().images);
	assert(ActiveProvider().recent.front() == "first");
	SetModel("unknown");
	assert(ActiveProvider().images && ActiveProvider().files && ActiveProvider().context == 0);
	SetModel("first");
	SetDataCollection(true);
	assert(ActiveProvider().allowDataCollection);
	Permit(1, 88);
	AcceptChat(9);
	const auto ownChat = QJsonObject{{"current", "openai-current"}, {"all_chats", true},
		{"conversations", QJsonArray{QJsonObject{{"id", "openai-current"}, {"title", "Provider conversation"}}}},
		{"automatic", QJsonArray{"archive"}}, {"public_channels", true}, {"news", true},
		{"news_closed", "yes"}};
	assert(SaveChatData(1, ownChat));
	assert(SaveDigestData(1, QJsonArray{QJsonObject{{"enabled", true}, {"provider", "openai"}}}));
	assert(DigestData(2).isEmpty());
	failWrite = true;
	assert(!SaveDigestData(1, {}));
	assert(DigestData(1).first().toObject()["enabled"].toBool());
	failWrite = false;
	assert(SelectProvider({}));
	assert(!DigestData(1).first().toObject()["enabled"].toBool());
	assert(SaveDigestData(1, {}));
	assert(ActiveProvider().subscription() && ModelSlug() == subscriptionModel);
	assert(Effort() == "xhigh" && Permitted(1, 99) && ChatIntroduced(9));
	assert(ActiveProvider().context == 32000);
	assert(!ChatData(1).contains("current"));
	assert(ChatData(1)["conversations"].toArray().size() == 1);
	assert(SelectProvider("openai"));
	assert(!ChatData(1).value("all_chats").toBool());
	assert(ModelSlug() == "first" && Effort() == "low" && Permitted(1, 88));
	assert(!ChatData(1).contains("current"));
	assert(ChatData(1)["conversations"].toArray().size() == 1);
	auto moved = openai;
	moved.base = QUrl("https://other.invalid/v1");
	assert(!ConnectProvider(moved, openaiKey));
	assert(!ConnectProvider(openai, "bad\nheader"));
	assert(ActiveProvider().base == openai.base);
	assert(!SelectProvider("unknown"));
	failWrite = true;
	assert(!SelectProvider({}));
	assert(ActiveProvider().id == "openai");
	assert(!ConnectProvider(openai, "sk-test-new-key-4321"));
	WithToken(&app, [&](QByteArray value, QString error) {
		assert(error.isEmpty() && value == openaiKey);
	});
	failWrite = false;
	assert(SaveChatData(1, ownChat));
	const auto beforeReplacement = providerChanges;
	assert(ConnectProvider(openai, "sk-test-new-key-4321"));
	assert(providerChanges == beforeReplacement + 1);
	assert(!ChatData(1).contains("current"));
	WithToken(&app, [&](QByteArray value, QString error) {
		assert(error.isEmpty() && value == "sk-test-new-key-4321");
	});
	assert(ConnectProvider(openai, openaiKey));
	auto ollama = Provider();
	ollama.id = "ollama";
	ollama.name = "Ollama";
	ollama.local = true;
	ollama.base = QUrl("http://localhost:11434/v1");
	assert(ConnectProvider(ollama, {}));
	assert(ActiveProvider().local && ActiveProvider().maskedKey.isEmpty());
	assert(ActiveProvider().context == 8000);
	SetModel("local-model");
	SetCapabilities(true, false, false, 0);
	assert(ActiveProvider().context == 0);
	const auto unchanged = changed;
	SetCapabilities(true, false, false, 0);
	assert(changed == unchanged);
	WithToken(&app, [&](QByteArray value, QString error) {
		assert(error.isEmpty() && value.isEmpty());
	});
	assert(Providers().size() == 2);
	assert(RemoveProvider("openai", false));
	assert(Providers().size() == 1 && !SelectProvider("openai"));
	assert(!Json(disk["providers"].toObject()["openai"].toObject()).contains(openaiKey));
	assert(ConnectProvider(openai, openaiKey));
	assert(!Permitted(1, 88) && !ChatIntroduced(9));
	assert(ChatData(1)["conversations"].toArray().size() == 1);
	assert(!ChatData(1)["public_channels"].toBool());
	assert(!ChatData(1)["news"].toBool());
	assert(!ChatData(1).contains("news_closed"));
	assert(ChatData(1)["automatic"].toArray().empty());
	assert(RemoveProvider("openai", true));
	assert(ActiveProvider().subscription() && !disk["providers"].toObject().contains("openai"));
	assert(RemoveProvider("ollama", true));
	assert(Providers().empty());
	assert(Revoke(1, 99));
	Permit(1, 2);
	assert(Permitted(1, 2) && !Permitted(3, 2));
	Permit(1, 3);
	Permit(11, 2);
	Permit(1, 4);
	failWrite = true;
	assert(!Revoke(1, 4) && !Permitted(1, 4));
	assert(!SaveChatData(1, {{"all_chats", true}}));
	assert(!ChatData(1).value("all_chats").toBool());
	failWrite = false;
	assert(Revoke(1, 3));
	assert(Permissions(1) == std::vector<quint64>{ 2 });
	assert(SaveChatData(1, ownChat));
	assert(RevokeAll(1));
	assert(!ChatData(1).value("all_chats").toBool());
	assert(!ChatData(1).contains("public_channels") && !ChatData(1).contains("news"));
	assert(!ChatData(1).contains("news_closed") && ChatData(1).contains("conversations"));
	assert(Permissions(1).empty() && Permitted(11, 2));
	AcceptChat(1);
	assert(ChatIntroduced(1) && !ChatIntroduced(11));
	SaveChatData(1, { { "title", "test" } });
	assert(ChatData(1)["title"] == "test" && ChatData(11).isEmpty());
	assert(SaveChatData(11, ownChat));
	ResetPermissions();
	assert(!ChatData(11).value("all_chats").toBool());
	assert(!ChatData(11).contains("public_channels") && !ChatData(11).contains("news"));
	assert(!ChatData(11).contains("news_closed"));
	assert(!Permitted(1, 2));
	auto count = 0;
	const auto failed = [&](QByteArray token, QString error) {
		assert(token.isEmpty() && !error.isEmpty());
		++count;
	};
	fault = "offline";
	WithToken(&app, failed);
	Wait([&] { return count == 1; });
	assert(Enabled());
	fault.clear();
	failWrite = true;
	WithToken(&app, failed);
	WithToken(&app, failed);
	Wait([&] { return count == 3; });
	assert(refreshes == 2 && disk["refresh_token"] == "original");
	failWrite = false;
	WithToken(&app, [&](QByteArray token, QString error) {
		assert(token == "renewed" && error.isEmpty());
		++count;
	});
	assert(count == 4 && refreshes == 2 && disk["refresh_token"] == "rotated");
	assert(ConnectProvider(openai, openaiKey));
	assert(SelectProvider({}));
	failWrite = true;
	SignOut([](QString error) { assert(!error.isEmpty()); });
	assert(SignedIn() && !disk.isEmpty());
	failWrite = false;
	SignOut([&](QString error) { assert(error.isEmpty()); ++count; });
	assert(!SignedIn() && !Enabled() && Providers().size() == 1);
	assert(!disk.contains("refresh_token") && !disk.contains("access_token"));
	assert(ChatData(1).isEmpty() && !ChatIntroduced(1));
	Wait([&] { return count == 5; });
	login("", true);
	assert(Providers().size() == 1);
	assert(SelectProvider("openai"));
	WithToken(&app, [&](QByteArray value, QString error) {
		assert(value == openaiKey && error.isEmpty());
	});
	assert(SelectProvider({}));
	fault = "revoked";
	WithToken(&app, failed);
	Wait([&] { return count == 6; });
	assert(!SignedIn() && !Enabled() && Providers().size() == 1);
	assert(SelectProvider("openai") && Enabled() && !SignedIn());
	WithToken(&app, [&](QByteArray value, QString error) {
		assert(value == openaiKey && error.isEmpty());
	});
	assert(RemoveProvider("openai", true));
	assert(!Enabled() && disk.isEmpty());
	assert(ConnectProvider(openai, openaiKey));
	failWrite = true;
	ClearAccount();
	assert(!Enabled() && Providers().empty() && !disk.isEmpty());
	WithToken(&app, failed);
	assert(count == 7);
	failWrite = false;
	ClearAccount();
	assert(disk.isEmpty());
	assert(ConnectProvider(openai, openaiKey));
	ClearAccount();
	assert(disk.isEmpty() && !Enabled() && Providers().empty());
	RSA_free(key);
}
