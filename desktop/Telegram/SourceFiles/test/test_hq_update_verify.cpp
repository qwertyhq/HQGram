#include "core/update_hq_verify.h"

#include <QtCore/QCryptographicHash>
#include <QtCore/QFile>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>

#include <openssl/evp.h>
#include <openssl/pem.h>

#include <iostream>
#include <memory>

namespace {

using namespace Core;
using namespace Qt::StringLiterals;

int Failed = 0;
int Total = 0;

void Check(bool condition, const char *name) {
	++Total;
	if (!condition) {
		++Failed;
		std::cerr << "FAILED " << name << '\n';
	}
}

QByteArray Read(const QString &path) {
	auto file = QFile(path);
	return file.open(QIODevice::ReadOnly) ? file.readAll() : QByteArray();
}

QByteArray Sign(const QByteArray &payload, const QByteArray &privateKey) {
	const auto bio = std::unique_ptr<BIO, decltype(&BIO_free)>(
		BIO_new_mem_buf(privateKey.constData(), int(privateKey.size())),
		&BIO_free);
	const auto key = std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)>(
		PEM_read_bio_PrivateKey(bio.get(), nullptr, nullptr, nullptr),
		&EVP_PKEY_free);
	const auto context = std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)>(
		EVP_MD_CTX_new(),
		&EVP_MD_CTX_free);
	if (!key || !context
		|| EVP_DigestSignInit(
			context.get(), nullptr, EVP_sha256(), nullptr, key.get()) != 1) {
		return {};
	}
	auto length = size_t(0);
	if (EVP_DigestSign(
			context.get(), nullptr, &length,
			reinterpret_cast<const uchar*>(payload.constData()),
			size_t(payload.size())) != 1) {
		return {};
	}
	auto signature = QByteArray(int(length), Qt::Uninitialized);
	if (EVP_DigestSign(
			context.get(), reinterpret_cast<uchar*>(signature.data()), &length,
			reinterpret_cast<const uchar*>(payload.constData()),
			size_t(payload.size())) != 1) {
		return {};
	}
	signature.resize(int(length));
	return signature;
}

QJsonObject Asset(const QString &name) {
	return QJsonObject{
		{ "name", name },
		{ "size", 7 },
		{ "sha256", QString::fromLatin1(QCryptographicHash::hash(
			"package", QCryptographicHash::Sha256).toHex()) },
	};
}

QJsonObject Payload(int build = 7540201, const QString &version = u"7.5.4"_s) {
	const auto prefix = u"HQGram-"_s + version + u"-"_s + QString::number(build);
	return QJsonObject{
		{ "build", build },
		{ "tag", u"desktop-7.5.4-7540201"_s },
		{ "macos", Asset(prefix + u"-macos-arm64.dmg"_s) },
		{ "windows", Asset(prefix + u"-windows-x64-setup.exe"_s) },
	};
}

QByteArray Envelope(const QByteArray &payload, const QByteArray &key) {
	return QJsonDocument(QJsonObject{
		{ "payload", QString::fromLatin1(payload.toBase64()) },
		{ "signature", QString::fromLatin1(Sign(payload, key).toBase64()) },
	}).toJson(QJsonDocument::Compact);
}

QByteArray Envelope(const QJsonObject &payload, const QByteArray &key) {
	return Envelope(QJsonDocument(payload).toJson(QJsonDocument::Compact), key);
}

} // namespace

int main(int argc, char **argv) {
	if (argc != 3) {
		return 2;
	}
	const auto key = Read(QString::fromLocal8Bit(argv[1]));
	const auto foreignKey = Read(QString::fromLocal8Bit(argv[2]));
	const auto valid = Envelope(Payload(), key);
	const auto manifest = VerifyHQManifest(valid, 7540200);
	Check(bool(manifest), "signed newer release");
	Check(bool(VerifyHQManifest(valid, 7540201)), "current release for manual check");
	Check(!VerifyHQManifest(valid, 7540202), "rollback rejected");
	Check(bool(VerifyHQManifest(Envelope(Payload(7550200, u"7.5.5"_s), key),
		7540200)), "next Telegram version accepted");
	Check(!VerifyHQManifest(Envelope(Payload(), foreignKey), 7540200),
		"foreign signature rejected");
	auto changed = QJsonDocument::fromJson(valid).object();
	changed["payload"] = QString::fromLatin1(
		QJsonDocument(Payload(7540202)).toJson(QJsonDocument::Compact).toBase64());
	Check(!VerifyHQManifest(QJsonDocument(changed).toJson(), 7540200),
		"payload substitution rejected");
	changed = QJsonDocument::fromJson(valid).object();
	changed["signature"] = u"invalid!"_s;
	Check(!VerifyHQManifest(QJsonDocument(changed).toJson(), 7540200),
		"invalid base64 rejected");
	Check(!VerifyHQManifest("{}", 7540200), "missing signature rejected");
	Check(!VerifyHQManifest(valid.left(valid.size() / 2), 7540200),
		"interrupted manifest rejected");
	Check(!VerifyHQManifest(Envelope("not json", key), 7540200),
		"signed malformed payload rejected");
	Check(!VerifyHQManifest(QByteArray(65537, ' '), 7540200),
		"oversized manifest rejected");

	for (const auto name : {
		u"../HQGram-7.5.4-7540201-macos-arm64.dmg"_s,
		u"HQGram-7.5.4-7540200-macos-arm64.dmg"_s,
		u"HQGram-7540201.apk"_s,
		u"https://example.com/app.dmg"_s,
	}) {
		auto payload = Payload();
		payload["macos"] = Asset(name);
		Check(!VerifyHQManifest(Envelope(payload, key), 7540200),
			"unsafe or inconsistent asset name rejected");
	}
	auto payload = Payload();
	auto asset = payload["macos"].toObject();
	asset["sha256"] = u"bad hash"_s;
	payload["macos"] = asset;
	Check(!VerifyHQManifest(Envelope(payload, key), 7540200),
		"malformed hash rejected");
	payload = Payload();
	asset = payload["macos"].toObject();
	asset["size"] = 1.5;
	payload["macos"] = asset;
	Check(!VerifyHQManifest(Envelope(payload, key), 7540200),
		"fractional length rejected");
	payload = Payload();
	asset = payload["windows"].toObject();
	asset["name"] = u"HQGram-7.5.5-7540201-windows-x64-setup.exe"_s;
	payload["windows"] = asset;
	Check(!VerifyHQManifest(Envelope(payload, key), 7540200),
		"mixed Telegram versions rejected");
	if (manifest) {
		const auto digest = QCryptographicHash::hash(
			"package", QCryptographicHash::Sha256);
		Check(VerifyHQFile(manifest->macos, 7, digest), "complete package accepted");
		Check(!VerifyHQFile(manifest->macos, 6, digest), "interrupted download rejected");
		Check(!VerifyHQFile(manifest->macos, 8, digest), "extra byte rejected");
		Check(!VerifyHQFile(manifest->macos, 7, QCryptographicHash::hash(
			"changed", QCryptographicHash::Sha256)), "changed package rejected");
		Check(!VerifyHQFile(manifest->macos, 7, digest.toHex()), "raw digest required");
	}

	Check(ValidHQSource(QUrl(u"https://github.com/qwertyhq/HQGram/releases/latest/download/hqgram-desktop.json"_s)),
		"pinned manifest source accepted");
	Check(ValidHQSource(QUrl(u"https://github.com/qwertyhq/HQGram/releases/latest/download/HQGram-7.5.4-7540201-macos-arm64.dmg"_s)),
		"pinned asset source accepted");
	for (const auto url : {
		u"http://github.com/qwertyhq/HQGram/releases/latest/download/app.json"_s,
		u"https://github.com/other/HQGram/releases/latest/download/app.json"_s,
		u"https://github.com/qwertyhq/HQGram/releases/latest/download/../app.json"_s,
		u"https://github.com/qwertyhq/HQGram/releases/latest/download/%2e%2e/app.json"_s,
		u"https://user@github.com/qwertyhq/HQGram/releases/latest/download/app.json"_s,
		u"https://github.com:444/qwertyhq/HQGram/releases/latest/download/app.json"_s,
		u"https://github.com/qwertyhq/HQGram/releases/latest/download/app.json?url=evil"_s,
		u"https://github.com/qwertyhq/HQGram/releases/latest/download/app.json#fragment"_s,
		u"https://telegram.org/app.json"_s,
	}) {
		Check(!ValidHQSource(QUrl(url)), "unpinned source rejected");
	}
	const auto redirect = QUrl(u"https://release-assets.githubusercontent.com/github-production-release-asset/123/app?token=value"_s);
	Check(ValidHQRedirect(redirect, 1, u"app"_s), "GitHub asset redirect accepted");
	Check(!ValidHQRedirect(redirect, 2, u"app"_s), "extra redirect rejected");
	Check(!ValidHQRedirect(redirect, -1, u"app"_s), "invalid redirect count rejected");
	for (const auto url : {
		u"http://release-assets.githubusercontent.com/app"_s,
		u"https://release-assets.githubusercontent.com.evil.example/app"_s,
		u"https://github.com/qwertyhq/HQGram/releases/latest/download/app"_s,
		u"https://user@release-assets.githubusercontent.com/app"_s,
		u"https://release-assets.githubusercontent.com:444/app"_s,
		u"https://release-assets.githubusercontent.com/app#fragment"_s,
	}) {
		Check(!ValidHQRedirect(QUrl(url), 1, u"app"_s), "untrusted redirect rejected");
	}
	Check(ValidHQRedirect(QUrl(u"https://github.com/qwertyhq/HQGram/releases/download/desktop-7540201/app"_s), 0, u"app"_s),
		"GitHub latest redirect accepted");
	Check(ValidHQRedirect(QUrl(u"https://github.com/qwertyhq/HQGram/releases/download/_release/app"_s), 0, u"app"_s),
		"safe tag punctuation accepted");
	for (const auto url : {
		u"https://github.com/other/HQGram/releases/download/v1/app"_s,
		u"https://github.com/qwertyhq/HQGram/releases/download/v1/different"_s,
		u"https://github.com/qwertyhq/HQGram/releases/download/../app"_s,
		u"https://github.com/qwertyhq/HQGram/releases/download/./app"_s,
		u"http://github.com/qwertyhq/HQGram/releases/download/v1/app"_s,
		u"https://github.com:444/qwertyhq/HQGram/releases/download/v1/app"_s,
		u"https://user@github.com/qwertyhq/HQGram/releases/download/v1/app"_s,
	}) {
		Check(!ValidHQRedirect(QUrl(url), 0, u"app"_s),
			"untrusted release redirect rejected");
	}
	payload = Payload();
	payload.remove("windows");
	const auto macOnly = VerifyHQManifest(Envelope(payload, key), 7540200);
	Check(macOnly && macOnly->windows.name.isEmpty(), "macOS only release accepted");
	payload = Payload();
	payload["linux"] = Asset(u"HQGram-7.5.4-7540201-linux-x64.tar.xz"_s);
	const auto all = VerifyHQManifest(Envelope(payload, key), 7540200);
	Check(all && !all->linuxAsset.name.isEmpty() && all->linuxDeb.name.isEmpty(),
		"Linux archive without package accepted");
	payload["linux_deb"] = Asset(u"HQGram-7.5.4-7540201-linux-amd64.deb"_s);
	const auto deb = VerifyHQManifest(Envelope(payload, key), 7540200);
	Check(deb && !deb->linuxDeb.name.isEmpty(), "Debian package accepted");
	for (const auto name : {
		u"HQGram-7.5.4-7540201-linux-x64.deb"_s,
		u"HQGram-7.5.5-7540201-linux-amd64.deb"_s,
		u"HQGram-7.5.4-7540202-linux-amd64.deb"_s,
		u"../HQGram-7.5.4-7540201-linux-amd64.deb"_s,
	}) {
		payload["linux_deb"] = Asset(name);
		Check(!VerifyHQManifest(Envelope(payload, key), 7540200),
			"invalid Debian package rejected");
	}
	payload.remove("linux_deb");
	payload.remove("macos");
	payload.remove("windows");
	Check(bool(VerifyHQManifest(Envelope(payload, key), 7540200)),
		"Linux only release accepted");
	for (const auto name : {
		u"HQGram-7.5.4-7540201-linux-x64.zip"_s,
		u"HQGram-7.5.4-7540202-linux-x64.tar.xz"_s,
		u"../HQGram-7.5.4-7540201-linux-x64.tar.xz"_s,
	}) {
		payload["linux"] = Asset(name);
		Check(!VerifyHQManifest(Envelope(payload, key), 7540200),
			"invalid Linux archive name rejected");
	}
	payload = Payload();
	payload.remove("tag");
	Check(!VerifyHQManifest(Envelope(payload, key), 7540200), "missing release tag rejected");
	payload["tag"] = u"../other"_s;
	Check(!VerifyHQManifest(Envelope(payload, key), 7540200), "unsafe release tag rejected");
	std::cout << (Total - Failed) << '/' << Total << " checks passed\n";
	return Failed ? 1 : 0;
}
