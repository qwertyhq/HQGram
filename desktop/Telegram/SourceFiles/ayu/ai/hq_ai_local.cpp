#include "ayu/ai/hq_ai_local.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_background.h"
#include "ayu/ai/hq_ai_text.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "main/main_domain.h"
#include "rpl/event_stream.h"
#include "storage/storage_domain.h"

#include <QtCore/QCryptographicHash>
#include <QtCore/QJsonDocument>
#include <QtCore/QUuid>
#include <QtGui/QDesktopServices>
#include <QtNetwork/QNetworkProxy>

namespace HqAi {
namespace {

constexpr auto kHost = "hq-ai/host";
constexpr auto kClient = "hq-ai/client";
constexpr auto kSubject = "hq-ai/subject";
constexpr auto kIntro = "hq-ai/intro";

rpl::event_stream<> Updates;

QByteArray Digest(const QString &subject) {
	return QCryptographicHash::hash(
		subject.toUtf8(),
		QCryptographicHash::Sha256);
}

} // namespace

rpl::producer<> Changes() {
	return Updates.events();
}

namespace Local {

void Changed() {
	Updates.fire({});
}

QJsonObject Read() {
	return QJsonDocument::fromJson(
		Core::App().domain().local().readAssistant()).object();
}

auto WriteTask(QJsonObject record) {
	return [write = Core::App().domain().local().assistantWriter(),
			record = std::move(record)] {
		return write(record.isEmpty()
			? QByteArray()
			: QJsonDocument(record).toJson(QJsonDocument::Compact));
	};
}

bool Save(const QJsonObject &record) {
	auto result = false;
	QMetaObject::invokeMethod(Background::worker(), WriteTask(record),
		Qt::BlockingQueuedConnection, &result);
	return result;
}

void SaveLater(QJsonObject record, std::function<void(bool)> done) {
	InBackground(QCoreApplication::instance(),
		WriteTask(std::move(record)), std::move(done));
}

QString Host() {
	auto &settings = Core::App().settings();
	auto host = settings.readPref<QByteArray>(kHost);
	if (host.isEmpty()) {
		host = "urn:uuid:" + QUuid::createUuid().toByteArray(QUuid::WithoutBraces);
		settings.writePref<QByteArray>(kHost, host);
		Core::App().saveSettings();
	}
	return QString::fromLatin1(host);
}

QString Client() {
	return QString::fromUtf8(Core::App().settings().readPref<QByteArray>(kClient));
}

bool Matches(const QString &subject) {
	return Core::App().settings().readPref<QByteArray>(kSubject) == Digest(subject);
}

bool Registered(const QJsonObject &record, bool enabled) {
	auto &settings = Core::App().settings();
	settings.writePref<QByteArray>(kClient, record["client_id"].toString().toUtf8());
	settings.writePref<QByteArray>(kSubject, Digest(record["sub"].toString()));
	const auto first = enabled && !settings.readPref<bool>(kIntro);
	if (first) {
		settings.writePref<bool>(kIntro, true);
	}
	Core::App().saveSettings();
	return first;
}

void Configure(QNetworkAccessManager &manager) {
	const auto &settings = Core::App().settings().proxy();
	auto network = QNetworkProxy(QNetworkProxy::DefaultProxy);
	if (settings.isEnabled()) {
		const auto proxy = settings.selected();
		if (proxy.type == MTP::ProxyData::Type::Socks5
			|| proxy.type == MTP::ProxyData::Type::Http) {
			network = ToNetworkProxy(ToDirectIpProxy(proxy));
		}
	}
	manager.setProxy(network);
}

QUrl AuthUrl(const QString &path) {
	return QUrl(u"https://auth.openai.com"_q + path);
}

bool Open(const QUrl &url) {
	return QDesktopServices::openUrl(url);
}

QString Translate(const char *en, const char *ru) {
	return Text(en, ru);
}

} // namespace Local
} // namespace HqAi
