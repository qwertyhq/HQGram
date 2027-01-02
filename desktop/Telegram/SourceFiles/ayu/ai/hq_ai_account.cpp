#include "ayu/ai/hq_ai_account.h"

#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_local.h"
#include "ayu/ai/hq_ai_provider.h"
#include "rpl/event_stream.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QCryptographicHash>
#include <QtCore/QDateTime>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QPointer>
#include <QtCore/QTimer>
#include <QtCore/QUrlQuery>

#include <algorithm>
#include <QtNetwork/QNetworkProxy>
#include <QtNetwork/QNetworkReply>
#include <QtNetwork/QTcpServer>
#include <QtNetwork/QTcpSocket>
#include <openssl/evp.h>
#include <openssl/rand.h>
#include <openssl/rsa.h>

namespace HqAi {

namespace {

using Local::Translate;
using TokenDone = std::function<void(QByteArray, QString)>;
using LoginDone = std::function<void(QString, bool)>;
constexpr auto kToken = "/api/accounts/oauth/token";
constexpr auto kResource = "https://api.openai.com/v1";
constexpr auto kDynamic = "dynamic_agent_client";
constexpr auto kHeaderLimit = 16 * 1024;
constexpr auto kRefreshMargin = 120;
rpl::event_stream<> ProviderUpdates;
rpl::event_stream<quint64> Resets;

QString LoginError() {
	return Translate("Could not sign in. Try again.", "Не удалось войти. Повторите попытку.");
}

// The name the service gave to the trouble, so that a person can pass it on.
QString WithCode(QString text, const QString &name, int status = 0) {
	auto failure = Failure();
	failure.code = name;
	failure.status = status;
	const auto code = ErrorCode(failure);
	return code.isEmpty() ? text
		: text + '\n' + Translate("Code: %1", "Код: %1").arg(code);
}

QString ServerCode(const QJsonObject &data) {
	return data["error"].toString(data["error"].toObject()["code"].toString());
}

// An answer of the sign-in server that is not a success.
QString AnswerError(int status, const QJsonObject &data) {
	auto failure = Failure();
	failure.status = status;
	return WithCode(
		(status == 403) ? ErrorText(failure) : LoginError(),
		ServerCode(data),
		status);
}

QString SaveError() {
	return Translate("Could not save your sign-in. Check free disk space.",
		"Не удалось сохранить вход. Проверьте свободное место на диске.");
}

QString Random() {
	auto bytes = QByteArray(32, Qt::Uninitialized);
	return RAND_bytes(reinterpret_cast<unsigned char*>(bytes.data()), bytes.size()) == 1
		? QString::fromLatin1(bytes.toBase64(QByteArray::Base64UrlEncoding
			| QByteArray::OmitTrailingEquals))
		: QString();
}

QByteArray Decode(const QByteArray &data) {
	return QByteArray::fromBase64(data, QByteArray::Base64UrlEncoding
		| QByteArray::AbortOnBase64DecodingErrors);
}

BIGNUM *Number(const QJsonValue &value) {
	const auto data = Decode(value.toString().toLatin1());
	return BN_bin2bn(reinterpret_cast<const unsigned char*>(data.constData()),
		data.size(), nullptr);
}

bool Verified(
		const QJsonObject &key,
		const QByteArray &input,
		const QByteArray &signature) {
	using Rsa = std::unique_ptr<RSA, decltype(&RSA_free)>;
	using Bn = std::unique_ptr<BIGNUM, decltype(&BN_free)>;
	auto rsa = Rsa(RSA_new(), RSA_free);
	auto n = Bn(Number(key["n"]), BN_free);
	auto e = Bn(Number(key["e"]), BN_free);
	if (!rsa || !n || !e || BN_num_bits(n.get()) < 2048
		|| !BN_is_odd(e.get()) || BN_is_one(e.get())
		|| !RSA_set0_key(rsa.get(), n.get(), e.get(), nullptr)) {
		return false;
	}
	n.release();
	e.release();
	const auto hash = QCryptographicHash::hash(input, QCryptographicHash::Sha256);
	return RSA_verify(NID_sha256,
		reinterpret_cast<const unsigned char*>(hash.constData()),
		hash.size(),
		reinterpret_cast<const unsigned char*>(signature.constData()),
		signature.size(),
		rsa.get()) == 1;
}

QJsonObject Identity(
		const QString &jwt,
		const QJsonArray &keys,
		const QString &client,
		const QString &nonce) {
	const auto parts = jwt.toLatin1().split('.');
	if (parts.size() != 3) {
		return {};
	}
	const auto header = QJsonDocument::fromJson(Decode(parts[0])).object();
	const auto kid = header["kid"].toString();
	if (header["alg"] != "RS256" || kid.isEmpty()) {
		return {};
	}
	for (const auto &entry : keys) {
		const auto key = entry.toObject();
		if (key["kid"] != kid || key["kty"] != "RSA"
			|| key["use"].toString("sig") != "sig"
			|| key["alg"].toString("RS256") != "RS256"
			|| !Verified(key, parts[0] + '.' + parts[1], Decode(parts[2]))) {
			continue;
		}
		const auto body = QJsonDocument::fromJson(Decode(parts[1])).object();
		const auto aud = body["aud"];
		if (body["iss"] == "https://auth.openai.com"
			&& (aud == client || aud.toArray().contains(client))
			&& (!body.contains("azp") || body["azp"] == client)
			&& body["nonce"] == nonce
			&& body["exp"].toInteger() > QDateTime::currentSecsSinceEpoch()
			&& !body["sub"].toString().isEmpty()) {
			return body;
		}
	}
	return {};
}

struct Waiter {
	QPointer<QObject> context;
	TokenDone done;
};

struct Attempt : QObject {
	QString state = Random();
	QString nonce = Random();
	QString verifier = Random();
	QString client;
	QString redirect;
	bool returning = false;
	QTcpServer server;
	LoginDone done;
};

struct Account : QObject {
	QJsonObject record = Local::Read();
	QNetworkAccessManager network;
	Attempt *attempt = nullptr;
	QNetworkReply *refresh = nullptr;
	std::vector<Waiter> waiting;
	bool dirty = false;
	QString retryClient;
};

Account &Current() {
	static const auto result = [] {
		const auto account = new Account();
		account->setParent(qApp);
		return account;
	}();
	return *result;
}

QString ProviderId() {
	return Current().record.value("active_provider").toString();
}

QJsonObject ProviderRecords() {
	return Current().record.value("providers").toObject();
}

QJsonObject SettingsRecord() {
	const auto id = ProviderId();
	return id.isEmpty() ? Current().record : ProviderRecords()[id].toObject();
}

void PutSettings(QJsonObject data) {
	const auto id = ProviderId();
	if (id.isEmpty()) {
		Current().record = std::move(data);
	} else {
		auto providers = ProviderRecords();
		providers[id] = std::move(data);
		Current().record["providers"] = providers;
	}
}

void PutSetting(const QString &name, QJsonValue value) {
	auto data = SettingsRecord();
	if (value.isUndefined()) {
		data.remove(name);
	} else {
		data[name] = std::move(value);
	}
	PutSettings(std::move(data));
}

bool SubscriptionEnabled() {
	return !Current().record.value("sub").toString().isEmpty()
		&& Current().record.value("scope").toString().split(' ')
			.contains("chatgpt.tokens.use.direct");
}

bool ProviderConnected(const QJsonObject &record) {
	return record["connected"].toBool()
		&& (record["local"].toBool() || !record["key"].toString().isEmpty());
}

QJsonObject PausedDigests(const QJsonObject &record) {
	auto digests = record["digests"].toObject();
	for (auto i = digests.begin(); i != digests.end(); ++i) {
		auto list = i.value().toArray();
		for (auto j = 0; j < list.size(); ++j) {
			auto config = list[j].toObject();
			config["enabled"] = false;
			list[j] = config;
		}
		i.value() = list;
	}
	return digests;
}

QJsonObject WithoutSubscription(const QJsonObject &record) {
	auto result = QJsonObject();
	if (record.contains("digests")) {
		result["digests"] = PausedDigests(record);
	}
	if (!record["providers"].toObject().isEmpty()) {
		result["providers"] = record["providers"];
	}
	if (!record["active_provider"].toString().isEmpty()) {
		result["active_provider"] = record["active_provider"];
	}
	return result;
}

void ResetCurrentConversation(QJsonObject &record) {
	auto dialogs = record.value("dialogs").toObject();
	for (auto i = dialogs.begin(); i != dialogs.end(); ++i) {
		auto data = i.value().toObject();
		data.remove("current");
		data.remove("all_chats");
		i.value() = data;
	}
	if (!dialogs.empty()) {
		record["dialogs"] = dialogs;
	}
}

bool SaveRecord(QJsonObject record) {
	if (record.contains("digests")
		&& record.value("active_provider").toString() != ProviderId()) {
		record["digests"] = PausedDigests(record);
	}
	if (!Local::Save(record)) {
		return false;
	}
	Current().record = std::move(record);
	Current().dirty = false;
	return true;
}

Provider ProviderInfo(const QString &id, const QJsonObject &record) {
	auto result = Provider();
	result.id = id;
	result.name = id.isEmpty() ? QString("ChatGPT") : record["name"].toString();
	result.base = QUrl(record["base"].toString());
	result.local = !id.isEmpty() && record["local"].toBool();
	result.allowDataCollection = record["allow_data_collection"].toBool();
	for (const auto &item : record["recent"].toArray()) {
		result.recent.push_back(item.toString());
	}
	const auto key = record["key"].toString();
	if (!result.local && !key.isEmpty()) {
		result.maskedKey = (key.startsWith("sk-") ? QString::fromUtf8("sk-…")
			: QString::fromUtf8("…")) + (key.size() > 8 ? key.right(4) : QString());
	}
	const auto capabilities = record["capabilities"].toObject()[record["model"].toString()].toObject();
	result.tools = capabilities["tools"].toBool(record["tools"].toBool(true));
	result.images = capabilities["images"].toBool(record["images"].toBool(id.isEmpty()));
	result.files = capabilities["files"].toBool(record["files"].toBool(id.isEmpty()));
	result.context = capabilities["context"].toInt(result.local ? 8000 : 0);
	return result;
}

QByteArray Form(const QJsonObject &fields) {
	auto result = QByteArray();
	for (auto i = fields.begin(); i != fields.end(); ++i) {
		if (!result.isEmpty()) {
			result += '&';
		}
		result += QUrl::toPercentEncoding(i.key()) + '='
			+ QUrl::toPercentEncoding(i.value().toString());
	}
	return result;
}

QNetworkReply *Request(
		const QString &path,
		const QJsonObject &fields,
		std::function<void(int, QJsonObject)> done) {
	auto &network = Current().network;
	Local::Configure(network);
	auto request = QNetworkRequest(Local::AuthUrl(path));
	request.setAttribute(QNetworkRequest::RedirectPolicyAttribute,
		QNetworkRequest::ManualRedirectPolicy);
	request.setAttribute(QNetworkRequest::CookieLoadControlAttribute,
		QNetworkRequest::Manual);
	request.setAttribute(QNetworkRequest::CookieSaveControlAttribute,
		QNetworkRequest::Manual);
	request.setTransferTimeout(30000);
	request.setRawHeader("Content-Type", "application/x-www-form-urlencoded");
	const auto reply = fields.isEmpty()
		? network.get(request)
		: network.post(request, Form(fields));
	QObject::connect(reply, &QNetworkReply::finished, reply, [=] {
		reply->deleteLater();
		const auto status = reply->attribute(
			QNetworkRequest::HttpStatusCodeAttribute).toInt();
		const auto ok = (reply->error() == QNetworkReply::NoError);
		done((status == 200 && !ok) ? 0 : status,
			QJsonDocument::fromJson(reply->readAll()).object());
	});
	return reply;
}

void Finish(QString error = {}, bool first = false) {
	auto &a = Current();
	const auto attempt = std::exchange(a.attempt, nullptr);
	if (!attempt) {
		return;
	}
	attempt->server.close();
	const auto done = std::move(attempt->done);
	attempt->deleteLater();
	Local::Changed();
	done(error, first);
}

void Stop() {
	auto &a = Current();
	CancelRequests();
	a.waiting.clear();
	if (const auto reply = std::exchange(a.refresh, nullptr)) {
		reply->disconnect();
		reply->abort();
		reply->deleteLater();
	}
}

void LoginRequest(
		Attempt *attempt,
		const QString &path,
		const QJsonObject &fields,
		std::function<void(QJsonObject)> done) {
	const auto reply = Request(path, fields, [=](int status, QJsonObject data) {
		if (Current().attempt != attempt) {
			return;
		} else if (status == 200) {
			done(data);
		} else {
			if (!attempt->returning && data["error"] == "invalid_grant") {
				Current().retryClient = fields["client_id"].toString();
			}
			Finish(AnswerError(status, data));
		}
	});
	QObject::connect(attempt, &QObject::destroyed, reply, &QNetworkReply::abort);
}

bool ApplyTokens(QJsonObject &record, const QJsonObject &tokens) {
	const auto expires = tokens["expires_in"].toInteger();
	if (tokens["access_token"].toString().isEmpty() || expires <= 0
		|| expires > std::numeric_limits<int>::max()) {
		return false;
	}
	for (const auto key : { "access_token", "refresh_token", "scope" }) {
		if (tokens.contains(key)) {
			record[key] = tokens[key];
		}
	}
	record["expires"] = QDateTime::currentSecsSinceEpoch() + expires;
	return true;
}

void Exchange(Attempt *attempt, const QString &code, const QString &client) {
	LoginRequest(attempt, kToken, {
		{ "grant_type", "authorization_code" },
		{ "client_id", client },
		{ "code", code },
		{ "code_verifier", attempt->verifier },
		{ "redirect_uri", attempt->redirect },
		{ "resource", kResource },
	}, [=](QJsonObject tokens) {
		LoginRequest(attempt, "/.well-known/jwks.json", {}, [=](QJsonObject jwks) {
			const auto jwt = tokens["id_token"].toString();
			const auto id = Identity(jwt, jwks["keys"].toArray(), client, attempt->nonce);
			const auto sub = id["sub"].toString();
			auto record = QJsonObject{
				{ "client_id", client },
				{ "id_token", jwt },
				{ "sub", sub },
				{ "email", id["email"] },
			};
			if (Current().record.contains("digests")) {
				record["digests"] = PausedDigests(Current().record);
			}
			const auto providers = Current().record.value("providers").toObject();
			if (!providers.empty()) {
				record["providers"] = providers;
			}
			const auto mismatch = attempt->returning && (SignedIn()
				? Current().record.value("sub") != sub
				: !Local::Matches(sub));
			if (!sub.isEmpty() && mismatch) {
				Finish(Translate("This is a different ChatGPT account. To switch, choose “Use another ChatGPT account”.",
					"Это другой аккаунт ChatGPT. Чтобы сменить аккаунт, нажмите «Войти в другой аккаунт»."));
			} else if (sub.isEmpty() || !ApplyTokens(record, tokens)) {
				Finish(LoginError());
			} else if (!Local::Save(record)) {
				Finish(SaveError());
			} else {
				Stop();
				Current().record = record;
				Current().retryClient.clear();
				Current().dirty = false;
				ProviderUpdates.fire({});
				Finish({}, Local::Registered(record, SubscriptionEnabled()));
			}
		});
	});
}

void Respond(QTcpSocket *socket, bool accepted) {
	const auto text = accepted
		? Translate("Return to HQGram.", "Вернитесь в HQGram.").toUtf8()
		: QByteArray("Not found");
	socket->write(accepted ? "HTTP/1.1 200 OK\r\n" : "HTTP/1.1 404 Not Found\r\n");
	socket->write("Connection: close\r\nCache-Control: no-store\r\n"
		"Referrer-Policy: no-referrer\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n");
	socket->write(text);
	socket->disconnectFromHost();
}

void Callback(Attempt *attempt, QTcpSocket *socket) {
	const auto raw = socket->peek(kHeaderLimit);
	const auto end = raw.indexOf("\r\n\r\n");
	if (end < 0 && raw.size() < kHeaderLimit) {
		return;
	}
	QObject::disconnect(socket, &QTcpSocket::readyRead, attempt, nullptr);
	auto lines = raw.left(end).split('\n');
	const auto request = lines.takeFirst().trimmed().split(' ');
	const auto expected = "127.0.0.1:" + QByteArray::number(attempt->server.serverPort());
	auto hosts = 0;
	for (const auto &line : lines) {
		const auto colon = line.indexOf(':');
		if (colon <= 0 || line.left(colon).trimmed() != line.left(colon)) {
			Respond(socket, false);
			return;
		}
		if (line.left(colon).toLower() == "host") {
			if (line.mid(colon + 1).trimmed() != expected) {
				Respond(socket, false);
				return;
			}
			++hosts;
		}
	}
	const auto target = request.value(1);
	const auto url = QUrl::fromEncoded(target, QUrl::StrictMode);
	const auto query = QUrlQuery(url);
	if (end < 0 || !attempt->server.isListening() || hosts != 1
		|| request.size() != 3 || request[0] != "GET"
		|| (request[2] != "HTTP/1.1" && request[2] != "HTTP/1.0")
		|| !target.startsWith("/auth/callback?") || !url.isValid()
		|| query.allQueryItemValues("state") != QStringList{ attempt->state }) {
		Respond(socket, false);
		return;
	}
	attempt->server.close();
	socket->setParent(qApp);
	Respond(socket, true);
	const auto code = query.queryItemValue("code", QUrl::FullyDecoded);
	const auto client = query.hasQueryItem("client_id")
		? query.queryItemValue("client_id", QUrl::FullyDecoded)
		: attempt->client;
	if (query.hasQueryItem("error")) {
		Finish(WithCode(Translate("Sign-in was declined.", "Вход отклонён."),
			query.queryItemValue("error", QUrl::FullyDecoded)));
	} else if (code.isEmpty() || client.isEmpty() || client == kDynamic
		|| (!attempt->client.isEmpty() && client != attempt->client)) {
		Finish(LoginError());
	} else {
		Exchange(attempt, code, client);
	}
}

void Flush() {
	auto &a = Current();
	a.dirty = !Local::Save(a.record);
}

void FlushLater(std::function<void()> failed = {}) {
	const auto record = Current().record;
	Local::SaveLater(record, [record, failed = std::move(failed)](bool ok) {
		if (!ok && Current().record == record) {
			Current().dirty = true;
			if (failed) failed();
		}
	});
}

void CompleteRefresh(int status, const QJsonObject &tokens) {
	auto &a = Current();
	a.refresh = nullptr;
	auto error = QString();
	const auto code = ServerCode(tokens);
	if (status == 200 && ApplyTokens(a.record, tokens)) {
		Flush();
		if (a.dirty) {
			error = SaveError();
			QTimer::singleShot(5000, &a, [] {
				if (Current().dirty) {
					Flush();
				}
			});
		}
	} else if (status >= 400 && status < 500 && QStringList{
			"invalid_grant", "invalid_refresh_token", "token_expired",
			"refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused",
		}.contains(code)) {
		a.record = WithoutSubscription(a.record);
		Flush();
	} else if (code == "invalid_client") {
		error = Translate("Sign in to ChatGPT again.", "Войдите в ChatGPT ещё раз.");
	} else {
		error = Translate("Could not renew access. Try again later.",
			"Не удалось продлить доступ. Повторите попытку позже.");
	}
	const auto enabled = SubscriptionEnabled();
	if (!enabled) {
		error = LoginError();
	}
	const auto waiting = std::exchange(a.waiting, {});
	for (const auto &item : waiting) {
		if (item.context) {
			item.done(error.isEmpty() ? a.record["access_token"].toString().toUtf8()
				: QByteArray(), error);
		}
	}
	if (!enabled) {
		CancelRequests();
		ProviderUpdates.fire({});
		Local::Changed();
	}
}

QString Permission(quint64 selfId, quint64 peerId) {
	return QString::number(selfId) + '/' + QString::number(peerId);
}

} // namespace

bool SignedIn() {
	return !Current().record.value("sub").toString().isEmpty();
}

bool Enabled() {
	const auto id = ProviderId();
	return id.isEmpty() ? SubscriptionEnabled() : ProviderConnected(ProviderRecords()[id].toObject());
}

bool Returning() {
	return !Local::Client().isEmpty();
}

bool SigningIn() {
	return Current().attempt != nullptr;
}

QString Email() {
	return Current().record.value("email").toString();
}

void SignIn(LoginDone done, bool different) {
	auto &a = Current();
	if (a.attempt || a.refresh) {
		done(LoginError(), false);
		return;
	}
	const auto attempt = a.attempt = new Attempt();
	attempt->setParent(&a);
	attempt->done = std::move(done);
	if (!different && !a.retryClient.isEmpty()) {
		attempt->client = a.retryClient;
	} else if (!different) {
		attempt->client = a.record["client_id"].toString(Local::Client());
		attempt->returning = !attempt->client.isEmpty();
	} else {
		a.retryClient.clear();
	}
	auto &server = attempt->server;
	server.setProxy(QNetworkProxy::NoProxy);
	if (attempt->state.isEmpty() || attempt->nonce.isEmpty() || attempt->verifier.isEmpty()
		|| (!server.listen(QHostAddress::LocalHost, 1455)
			&& !server.listen(QHostAddress::LocalHost, 0))) {
		Finish(LoginError());
		return;
	}
	QObject::connect(&server, &QTcpServer::newConnection, attempt, [=] {
		while (const auto socket = attempt->server.nextPendingConnection()) {
			socket->setReadBufferSize(kHeaderLimit);
			QObject::connect(socket, &QTcpSocket::disconnected, socket, &QObject::deleteLater);
			QObject::connect(socket, &QTcpSocket::readyRead, attempt, [=] {
				Callback(attempt, socket);
			});
			QTimer::singleShot(10000, socket, &QTcpSocket::abort);
		}
	});
	QTimer::singleShot(300000, attempt, [=] {
		if (Current().attempt == attempt) {
			Finish(LoginError());
		}
	});
	attempt->redirect = QString("http://127.0.0.1:%1/auth/callback").arg(server.serverPort());
	const auto challenge = QCryptographicHash::hash(
		attempt->verifier.toLatin1(), QCryptographicHash::Sha256)
		.toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals);
	auto fields = QJsonObject{
		{ "response_type", "code" },
		{ "redirect_uri", attempt->redirect },
		{ "resource", kResource },
		{ "ext_agent_host_id", Local::Host() },
		{ "state", attempt->state },
		{ "nonce", attempt->nonce },
		{ "scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct" },
		{ "code_challenge", QString::fromLatin1(challenge) },
		{ "code_challenge_method", "S256" },
	};
	if (attempt->client.isEmpty()) {
		fields["client_id"] = kDynamic;
		fields["agent_name_hint"] = "HQGram";
	} else {
		fields["client_id"] = attempt->client;
		if (attempt->returning && SignedIn() && !SubscriptionEnabled()) {
			fields["prompt"] = "consent";
		}
	}
	auto url = Local::AuthUrl("/api/accounts/authorize");
	url.setQuery(QString::fromLatin1(Form(fields)), QUrl::StrictMode);
	Local::Changed();
	if (Current().attempt != attempt) {
		return;
	}
	// The browser may go through a VPN while the app does not,
	// so the way is tried before the person signs in.
	const auto reply = Request("/.well-known/jwks.json", {}, [=](int status, QJsonObject data) {
		if (Current().attempt != attempt) {
			return;
		} else if (status == 403) {
			Finish(AnswerError(status, data));
		} else if (!Local::Open(url)) {
			Finish(LoginError());
		}
	});
	QObject::connect(attempt, &QObject::destroyed, reply, &QNetworkReply::abort);
}

void CancelSignIn() {
	Finish();
}

void WithToken(QObject *context, TokenDone done) {
	auto &a = Current();
	if (!Enabled()) {
		done({}, LoginError());
		return;
	}
	if (a.dirty) {
		Flush();
		if (a.dirty) {
			done({}, SaveError());
			return;
		}
	}
	if (!ProviderId().isEmpty()) {
		const auto record = SettingsRecord();
		done(record["local"].toBool() ? QByteArray() : record["key"].toString().toUtf8(), {});
		return;
	}
	if (a.record["expires"].toInteger() > QDateTime::currentSecsSinceEpoch() + kRefreshMargin) {
		done(a.record["access_token"].toString().toUtf8(), {});
		return;
	}
	a.waiting.push_back({ context, std::move(done) });
	if (!a.refresh) {
		if (a.record["refresh_token"].toString().isEmpty()) {
			CompleteRefresh(400, { { "error", "invalid_refresh_token" } });
			return;
		}
		a.refresh = Request(kToken, {
			{ "grant_type", "refresh_token" },
			{ "client_id", a.record["client_id"] },
			{ "refresh_token", a.record["refresh_token"] },
			{ "resource", kResource },
		}, CompleteRefresh);
	}
}

rpl::producer<> ProviderChanges() {
	return ProviderUpdates.events();
}

Provider ActiveProvider() {
	return ProviderInfo(ProviderId(), SettingsRecord());
}

std::vector<Provider> Providers() {
	auto result = std::vector<Provider>();
	const auto records = ProviderRecords();
	for (auto i = records.begin(); i != records.end(); ++i) {
		const auto record = i.value().toObject();
		if (ProviderConnected(record)) {
			result.push_back(ProviderInfo(i.key(), record));
		}
	}
	return result;
}

bool ConnectProvider(Provider provider, QByteArray key) {
	if (provider.id.isEmpty() || provider.id != provider.id.trimmed()
		|| provider.name.trimmed().isEmpty() || !provider.base.isValid()
		|| provider.base.host().isEmpty() || (!provider.local && key.isEmpty())
		|| std::any_of(key.begin(), key.end(), [](char ch) {
			return static_cast<unsigned char>(ch) < 32 || ch == 127;
		}) || SigningIn()) {
		return false;
	}
	auto providers = ProviderRecords();
	auto data = providers[provider.id].toObject();
	if (!data.isEmpty() && (QUrl(data["base"].toString()) != provider.base
		|| data["local"].toBool() != provider.local)) {
		return false;
	}
	data["name"] = provider.name.trimmed();
	data["base"] = provider.base.toString(QUrl::FullyEncoded);
	data["local"] = provider.local;
	data["connected"] = true;
	data["tools"] = provider.tools;
	data["images"] = provider.images;
	data["files"] = provider.files;
	data["allow_data_collection"] = provider.allowDataCollection;
	if (provider.local) {
		data.remove("key");
	} else {
		data["key"] = QString::fromUtf8(key);
	}
	ResetCurrentConversation(data);
	providers[provider.id] = data;
	auto record = Current().record;
	record["providers"] = providers;
	record["active_provider"] = provider.id;
	if (record.contains("digests")) {
		record["digests"] = PausedDigests(record);
	}
	if (!SaveRecord(std::move(record))) {
		return false;
	}
	Stop();
	ProviderUpdates.fire({});
	Local::Changed();
	return true;
}

bool SelectProvider(QString id) {
	if (id == ProviderId()) {
		return true;
	} else if ((!id.isEmpty() && !ProviderConnected(ProviderRecords()[id].toObject()))
		|| SigningIn()) {
		return false;
	}
	auto record = Current().record;
	if (id.isEmpty()) {
		record.remove("active_provider");
		ResetCurrentConversation(record);
	} else {
		auto providers = record["providers"].toObject();
		auto data = providers[id].toObject();
		ResetCurrentConversation(data);
		providers[id] = data;
		record["providers"] = providers;
		record["active_provider"] = id;
	}
	if (!SaveRecord(std::move(record))) {
		return false;
	}
	Stop();
	ProviderUpdates.fire({});
	Local::Changed();
	return true;
}

bool RemoveProvider(QString id, bool eraseConversations) {
	if (id.isEmpty()) {
		return false;
	}
	auto record = Current().record;
	auto providers = record["providers"].toObject();
	const auto previous = providers[id].toObject();
	if (previous.isEmpty()) {
		return false;
	} else if (eraseConversations) {
		providers.remove(id);
	} else {
		auto dialogs = previous["dialogs"].toObject();
		for (auto i = dialogs.begin(); i != dialogs.end(); ++i) {
			auto data = i.value().toObject();
			data.remove("current");
			data.remove("automatic");
			data.remove("public_channels");
			data.remove("news");
			data.remove("news_closed");
			data.remove("all_chats");
			auto conversations = data["conversations"].toArray();
			for (auto j = 0; j != conversations.size(); ++j) {
				auto conversation = conversations[j].toObject();
				conversation.remove("granted");
				conversation.remove("global_allowed");
				conversation.remove("preview_granted");
				conversation.remove("attachments");
				conversations[j] = conversation;
			}
			data["conversations"] = conversations;
			i.value() = data;
		}
		providers[id] = QJsonObject{
			{ "name", previous["name"] }, { "base", previous["base"] },
			{ "local", previous["local"] }, { "dialogs", dialogs },
		};
	}
	if (providers.empty()) {
		record.remove("providers");
	} else {
		record["providers"] = providers;
	}
	const auto active = ProviderId() == id;
	if (active) {
		record.remove("active_provider");
		ResetCurrentConversation(record);
	}
	if (!SaveRecord(std::move(record))) {
		return false;
	}
	if (active) {
		Stop();
		ProviderUpdates.fire({});
	}
	Local::Changed();
	return true;
}

void SetCapabilities(bool tools, bool images, bool files, int context) {
	if (!Enabled() || ModelSlug().isEmpty()) {
		return;
	}
	auto capabilities = SettingsRecord()["capabilities"].toObject();
	const auto value = QJsonObject{
		{ "tools", tools }, { "images", images }, { "files", files },
		{ "context", std::max(context, 0) },
	};
	if (capabilities[ModelSlug()] == value) {
		return;
	}
	capabilities[ModelSlug()] = value;
	PutSetting("capabilities", capabilities);
	Flush();
	Local::Changed();
}

void SetDataCollection(bool enabled) {
	if (Enabled() && !ProviderId().isEmpty()
		&& SettingsRecord()["allow_data_collection"].toBool() != enabled) {
		PutSetting("allow_data_collection", enabled);
		Flush();
		Local::Changed();
	}
}

QString ModelSlug() {
	return SettingsRecord()["model"].toString();
}

namespace {

void MigrateEffort(const QString &model) {
	auto record = SettingsRecord();
	if (!model.isEmpty() && record.contains("effort")) {
		const auto previous = record.take("effort").toString();
		auto levels = record["efforts"].toObject();
		if (previous == "low" || previous == "high") {
			levels[model] = previous;
			record["efforts"] = levels;
		}
		PutSettings(std::move(record));
		Flush();
	}
}

} // namespace

void SetModel(QString slug) {
	if (Enabled() && slug != ModelSlug()) {
		MigrateEffort(ModelSlug().isEmpty() ? slug : ModelSlug());
		PutSetting("model", slug);
		auto recent = SettingsRecord()["recent"].toArray();
		for (auto i = recent.size(); i > 0; --i) {
			if (recent[i - 1] == slug) {
				recent.removeAt(i - 1);
			}
		}
		recent.prepend(slug);
		while (recent.size() > 10) {
			recent.removeLast();
		}
		PutSetting("recent", recent);
		FlushLater();
		Local::Changed();
	}
}

QString Effort() {
	const auto model = ModelSlug();
	MigrateEffort(model);
	return SettingsRecord()["efforts"].toObject()[model].toString();
}

void SetEffort(QString effort) {
	if (Enabled() && !ModelSlug().isEmpty() && effort != Effort()
		&& effort != "ultra" && effort != "persistent") {
		auto levels = SettingsRecord()["efforts"].toObject();
		if (effort.isEmpty()) {
			levels.remove(ModelSlug());
		} else {
			levels[ModelSlug()] = effort;
		}
		PutSetting("efforts", levels);
		Flush();
		Local::Changed();
	}
}

const char *PlaceKey(Place place) {
	return (place == Place::Side) ? "side_button"
		: (place == Place::Header) ? "header_button" : "button";
}

bool Shown(Place place) {
	return Enabled() && SettingsRecord()[PlaceKey(place)].toBool(true);
}

void SetShown(Place place, bool shown) {
	if (Enabled()) {
		PutSetting(PlaceKey(place), shown);
		Flush();
		Local::Changed();
	}
}

bool ButtonEnabled() {
	return Shown(Place::Field);
}

void SetButtonEnabled(bool enabled) {
	SetShown(Place::Field, enabled);
}

bool Permitted(quint64 selfId, quint64 peerId) {
	return SettingsRecord()["permissions"].toArray().contains(Permission(selfId, peerId));
}

void Permit(quint64 selfId, quint64 peerId) {
	if (Enabled() && !Permitted(selfId, peerId)) {
		auto permissions = SettingsRecord()["permissions"].toArray();
		permissions.append(Permission(selfId, peerId));
		PutSetting("permissions", permissions);
		Flush();
	}
}

QJsonArray DigestData(quint64 selfId) {
	return Current().record.value("digests").toObject().value(QString::number(selfId)).toArray();
}

bool SaveDigestData(quint64 selfId, QJsonArray digests) {
	if (!Enabled() || SigningIn() || digests.size() > 10) {
		return false;
	}
	auto record = Current().record;
	auto data = record.value("digests").toObject();
	if (digests.isEmpty()) {
		data.remove(QString::number(selfId));
	} else {
		data[QString::number(selfId)] = digests;
	}
	if (data.isEmpty()) {
		record.remove("digests");
	} else {
		record["digests"] = data;
	}
	if (!SaveRecord(std::move(record))) {
		return false;
	}
	Local::Changed();
	return true;
}

QJsonObject ChatData(quint64 selfId) {
	return SettingsRecord()["dialogs"].toObject().value(QString::number(selfId)).toObject();
}

bool SaveChatData(quint64 selfId, QJsonObject data) {
	if (Enabled()) {
		auto dialogs = SettingsRecord()["dialogs"].toObject();
		const auto key = QString::number(selfId);
		const auto enabling = data.value("all_chats").toBool()
			&& !dialogs.value(key).toObject().value("all_chats").toBool();
		dialogs[key] = data;
		PutSetting("dialogs", dialogs);
		Flush();
		if (Current().dirty && enabling) {
			data.remove("all_chats");
			dialogs[key] = data;
			PutSetting("dialogs", dialogs);
		}
		return !Current().dirty;
	}
	return false;
}

void SaveChatDataLater(quint64 selfId, QJsonObject data, std::function<void()> failed) {
	if (!Enabled()) return;
	auto dialogs = SettingsRecord()["dialogs"].toObject();
	dialogs[QString::number(selfId)] = std::move(data);
	PutSetting("dialogs", dialogs);
	FlushLater(std::move(failed));
}

bool ChatIntroduced(quint64 selfId) {
	return SettingsRecord()["introduced"].toArray().contains(QString::number(selfId));
}

void AcceptChat(quint64 selfId) {
	if (Enabled() && !ChatIntroduced(selfId)) {
		auto introduced = SettingsRecord()["introduced"].toArray();
		introduced.append(QString::number(selfId));
		PutSetting("introduced", introduced);
		Flush();
	}
}

std::vector<quint64> Permissions(quint64 selfId) {
	const auto prefix = QString::number(selfId) + '/';
	auto result = std::vector<quint64>();
	for (const auto &value : SettingsRecord()["permissions"].toArray()) {
		const auto key = value.toString();
		if (key.startsWith(prefix)) {
			result.push_back(key.mid(prefix.size()).toULongLong());
		}
	}
	return result;
}

bool Revoke(quint64 selfId, quint64 peerId) {
	auto permissions = SettingsRecord()["permissions"].toArray();
	const auto key = Permission(selfId, peerId);
	for (auto i = permissions.size(); i > 0; --i) {
		if (permissions.at(i - 1).toString() == key) {
			permissions.removeAt(i - 1);
		}
	}
	PutSetting("permissions", permissions);
	Flush();
	return !Current().dirty;
}

static void ClearAllChatsAccess(quint64 selfId = 0) {
	auto dialogs = SettingsRecord().value("dialogs").toObject();
	for (auto i = dialogs.begin(); i != dialogs.end(); ++i) {
		if (!selfId || i.key() == QString::number(selfId)) {
			auto data = i.value().toObject();
			data.remove("all_chats");
			data.remove("public_channels");
			data.remove("news");
			data.remove("news_closed");
			i.value() = data;
		}
	}
	PutSetting("dialogs", dialogs);
}

bool RevokeAll(quint64 selfId) {
	ClearAllChatsAccess(selfId);
	auto permissions = QJsonArray();
	const auto prefix = QString::number(selfId) + '/';
	for (const auto &value : SettingsRecord()["permissions"].toArray()) {
		if (!value.toString().startsWith(prefix)) {
			permissions.append(value);
		}
	}
	PutSetting("permissions", permissions);
	Flush();
	Resets.fire_copy(selfId);
	Local::Changed();
	return !Current().dirty;
}

void ResetPermissions() {
	ClearAllChatsAccess();
	PutSetting("permissions", QJsonValue());
	Flush();
	Resets.fire(0);
	Local::Changed();
}

rpl::producer<quint64> PermissionResets() {
	return Resets.events();
}

static void FinishSignOut(bool clearAccount, std::function<void(QString)> done) {
	CancelSignIn();
	Stop();
	const auto remaining = clearAccount
		? QJsonObject()
		: WithoutSubscription(Current().record);
	const auto saved = Local::Save(remaining);
	if (!saved && !clearAccount) {
		done(Translate("Could not remove your sign-in. Please sign out again.",
			"Не удалось удалить данные входа. Повторите выход."));
		return;
	}
	const auto record = std::exchange(Current().record, remaining);
	Current().dirty = !saved;
	if (!saved) {
		QTimer::singleShot(5000, &Current(), [] {
			if (Current().dirty && Current().record.isEmpty()) Flush();
		});
	}
	Current().retryClient.clear();
	if (ProviderId().isEmpty()) {
		ProviderUpdates.fire({});
	}
	Local::Changed();
	const auto token = record["refresh_token"].toString();
	if (token.isEmpty()) {
		done({});
		return;
	}
	const auto client = record["client_id"];
	const auto unconfirmed = Translate(
		"Signed out locally. Disconnect HQGram in ChatGPT settings to finish.",
		"Вы вышли на этом устройстве. Завершите отключение HQGram в настройках ChatGPT.");
	Request("/.well-known/openid-configuration", {}, [=](int status, QJsonObject data) {
		const auto endpoint = QUrl(data["revocation_endpoint"].toString());
		if (status != 200 || endpoint != Local::AuthUrl(endpoint.path())
			|| endpoint.path().isEmpty()) {
			done(unconfirmed);
			return;
		}
		Request(endpoint.path(), {
			{ "client_id", client },
			{ "token", token },
			{ "token_type_hint", "refresh_token" },
		}, [=](int status, QJsonObject) {
			done(status == 200 ? QString() : unconfirmed);
		});
	});
}

void SignOut(std::function<void(QString)> done) {
	FinishSignOut(false, std::move(done));
}

void ClearAccount() {
	FinishSignOut(true, [](QString) {});
}

} // namespace HqAi
