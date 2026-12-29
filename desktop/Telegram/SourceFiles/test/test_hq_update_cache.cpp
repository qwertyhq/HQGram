#include "core/update_hq_cache.h"

#include <QtCore/QCryptographicHash>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QFileInfo>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QTemporaryDir>

#include <openssl/evp.h>
#include <openssl/pem.h>

#include <iostream>
#include <memory>

namespace {

using namespace Core;
using namespace Qt::StringLiterals;

auto Failed = 0;
auto Total = 0;

void Check(bool condition, const char *description) {
	++Total;
	if (!condition) {
		++Failed;
		std::cerr << "FAILED " << description << '\n';
	}
}

QByteArray Read(const QString &path) {
	auto file = QFile(path);
	return file.open(QIODevice::ReadOnly) ? file.readAll() : QByteArray();
}

bool Write(const QString &path, const QByteArray &data) {
	auto file = QFile(path);
	return file.open(QIODevice::WriteOnly) && file.write(data) == data.size();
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
		context.get(),
		nullptr,
		&length,
		reinterpret_cast<const uchar*>(payload.constData()),
		size_t(payload.size())) != 1) {
		return {};
	}
	auto signature = QByteArray(int(length), Qt::Uninitialized);
	if (EVP_DigestSign(
		context.get(),
		reinterpret_cast<uchar*>(signature.data()),
		&length,
		reinterpret_cast<const uchar*>(payload.constData()),
		size_t(payload.size())) != 1) {
		return {};
	}
	signature.resize(int(length));
	return signature;
}

HQAsset Asset(int build, bool macos, const QByteArray &data) {
	return HQAsset{
		u"HQGram-7.5.4-"_s + QString::number(build) + (macos
			? u"-macos-arm64.dmg"_s
			: u"-windows-x64-setup.exe"_s),
		data.size(),
		QCryptographicHash::hash(data, QCryptographicHash::Sha256),
	};
}

HQAsset LinuxAsset(int build, const QByteArray &data) {
	auto result = Asset(build, false, data);
	result.name.replace(u"windows-x64-setup.exe"_s, u"linux-x64.tar.xz"_s);
	return result;
}

QJsonObject JsonAsset(const HQAsset &asset) {
	return QJsonObject{
		{ "name", asset.name },
		{ "size", asset.size },
		{ "sha256", QString::fromLatin1(asset.sha256.toHex()) },
	};
}

QByteArray Envelope(int build, const QByteArray &data, const QByteArray &key) {
	const auto payload = QJsonDocument(QJsonObject{
		{ "build", build },
		{ "tag", u"desktop-"_s + QString::number(build) },
		{ "macos", JsonAsset(Asset(build, true, data)) },
		{ "windows", JsonAsset(Asset(build, false, data)) },
		{ "linux", JsonAsset(LinuxAsset(build, data)) },
	}).toJson(QJsonDocument::Compact);
	return QJsonDocument(QJsonObject{
		{ "payload", QString::fromLatin1(payload.toBase64()) },
		{ "signature", QString::fromLatin1(Sign(payload, key).toBase64()) },
	}).toJson(QJsonDocument::Compact);
}

HQAsset PlatformAsset(int build, const QByteArray &data) {
#ifdef Q_OS_MACOS
	return Asset(build, true, data);
#elif defined Q_OS_WIN
	return Asset(build, false, data);
#else
	return LinuxAsset(build, data);
#endif // Q_OS_MACOS
}

} // namespace

int main(int argc, char **argv) {
	if (argc != 3) {
		return 2;
	}
	const auto key = Read(QString::fromLocal8Bit(argv[1]));
	const auto foreignKey = Read(QString::fromLocal8Bit(argv[2]));
	auto temporary = QTemporaryDir();
	Check(temporary.isValid(), "temporary directory");
	const auto root = QFileInfo(temporary.path()).canonicalFilePath();
	const auto cache = root + u"/cache"_s;
	constexpr auto current = 7540300;
	constexpr auto build = current + 1;
	const auto package = QByteArray("signed test package one");
	const auto asset = PlatformAsset(build, package);
	const auto valid = Envelope(build, package, key);
	Check(bool(VerifyHQManifest(valid, current)), "real signed manifest");
	Check(!ReadHQCache(cache, current), "empty cache");
	Check(WriteHQCache(cache, valid), "write signed envelope");
	const auto manifestPath = cache + u"/manifest.json"_s;
	Check(Read(manifestPath) == valid, "signed envelope persisted verbatim");
	Check(!ReadHQCache(cache, current), "manifest without installer is not ready");
	const auto path = QDir(cache).filePath(asset.name);
	auto deb = LinuxAsset(build, package);
	deb.name.replace(u"linux-x64.tar.xz"_s, u"linux-amd64.deb"_s);
	const auto debPath = QDir(cache).filePath(deb.name);
	Check(Write(debPath, package) && CheckHQCacheFile(cache, deb),
		"Debian package verified");
	HQCacheDetails::RetryCleanup(cache, current);
	Check(QFileInfo::exists(debPath), "newer Debian package retained");
	HQCacheDetails::RetryCleanup(cache, build);
	Check(!QFileInfo::exists(debPath), "installed Debian package removed");
	Check(Write(path, package), "write package");
	Check(CheckHQCacheFile(cache, asset), "verified cached installer");
	const auto stale = QDir(cache).filePath(PlatformAsset(current, package).name);
	const auto unrelated = cache + u"/keep.txt"_s;
	Check(Write(stale, package) && Write(unrelated, "keep"), "cleanup fixtures");
	const auto otherName = asset.name == Asset(build, true, package).name
		? Asset(build, false, package).name
		: Asset(build, true, package).name;
	const auto other = QDir(cache).filePath(otherName);
	const auto partial = path + u".part"_s;
	Check(Write(other, package) && Write(partial, "incomplete"), "other platform and partial fixtures");
	auto manifest = ReadHQCache(cache, current);
	Check(manifest && manifest->build == build, "restart restores ready installer");
	Check(QFileInfo::exists(path), "ready installer retained");
	Check(!QFileInfo::exists(stale), "old installer removed");
	Check(!QFileInfo::exists(other), "other platform installer removed");
	Check(Read(partial) == "incomplete", "active partial download left alone");
	Check(Read(unrelated) == "keep", "unrelated file retained");
	Check(Write(stale, package), "installer unlocked after startup");
	HQCacheDetails::RetryCleanup(cache, current);
	Check(!QFileInfo::exists(stale), "cleanup retries installed build");
	Check(Read(path) == package, "retry keeps newer installer");
	Check(Read(partial) == "incomplete" && Read(unrelated) == "keep",
		"retry ignores unrelated files");
	manifest = ReadHQCache(cache, current);
	Check(manifest && manifest->build == build, "later retains ready installer");
	Check(!WriteHQCache(cache, Envelope(build + 1, package, foreignKey)), "foreign cache signature rejected");
	Check(!WriteHQCache(cache, "broken"), "invalid cache update rejected");
	Check(Read(manifestPath) == valid, "failed cache write preserves previous envelope");
	Check(bool(ReadHQCache(cache, current)), "previous ready installer remains usable");
	Check(Write(path, QByteArray(package.size(), 'x')), "same size corruption fixture");
	Check(!CheckHQCacheFile(cache, asset), "hash mismatch rejected");
	Check(!ReadHQCache(cache, current), "corrupt installer unavailable after restart");
	Check(!QFileInfo::exists(path), "corrupt installer removed");
	Check(Write(path, package.left(5)), "short installer fixture");
	Check(!ReadHQCache(cache, current) && !QFileInfo::exists(path), "truncated installer removed");
	Check(Write(path, package), "restore package");
	Check(!ReadHQCache(cache, build), "installed build is not offered again");
	Check(!QFileInfo::exists(path), "installed release installer removed");
	Check(Write(path, package), "rollback fixture");
	Check(!ReadHQCache(cache, build + 1), "older signed release rejected");
	Check(!QFileInfo::exists(path), "older release installer removed");
	Check(WriteHQCache(cache, valid) && Write(path, package), "release change fixture");
	const auto nextPackage = QByteArray("signed test package two");
	const auto nextAsset = PlatformAsset(build + 1, nextPackage);
	const auto nextPath = QDir(cache).filePath(nextAsset.name);
	Check(Write(nextPath, nextPackage), "download later release");
	Check(WriteHQCache(cache, Envelope(build + 1, nextPackage, key)), "replace signed envelope atomically");
	manifest = ReadHQCache(cache, current);
	Check(manifest && manifest->build == build + 1, "new release restored");
	Check(!QFileInfo::exists(path) && QFileInfo::exists(nextPath), "only verified latest installer retained");
	Check(Write(manifestPath, valid.left(valid.size() / 2)), "interrupted envelope fixture");
	Check(!ReadHQCache(cache, current), "interrupted envelope rejected");
	Check(!QFileInfo::exists(nextPath), "installer without signed metadata removed");
	Check(Write(manifestPath, Envelope(build, package, foreignKey)) && Write(path, package), "foreign saved envelope fixture");
	Check(!ReadHQCache(cache, current), "saved foreign signature rejected");
	Check(!QFileInfo::exists(path), "installer with foreign metadata removed");
	Check(Write(manifestPath, QByteArray(65537, 'x')) && Write(path, package), "oversized envelope fixture");
	Check(!ReadHQCache(cache, current) && !QFileInfo::exists(path), "oversized metadata rejected and installer removed");
	Check(WriteHQCache(cache, valid), "restore signed envelope");
	const auto outside = root + u"/outside"_s;
	Check(Write(outside, package), "outside file fixture");
	Check(QFile::link(outside, path), "installer symlink fixture");
	Check(!CheckHQCacheFile(cache, asset), "installer symlink rejected");
	Check(!ReadHQCache(cache, current), "symlink installer not restored");
	Check(Read(outside) == package, "outside symlink target unchanged");
	Check(QFileInfo(path).isSymLink(), "cleanup leaves symlinks alone");
	Check(QFile::remove(path), "remove test symlink");
	auto unsafe = asset;
	unsafe.name = u"../outside"_s;
	Check(!CheckHQCacheFile(cache, unsafe), "parent path traversal rejected");
	unsafe.name = outside;
	Check(!CheckHQCacheFile(cache, unsafe), "absolute asset path rejected");
	unsafe.name = asset.name + QLatin1Char('\n');
	Check(!CheckHQCacheFile(cache, unsafe), "trailing newline asset rejected");
	const auto outsideEnvelope = root + u"/outside-manifest"_s;
	Check(Write(outsideEnvelope, valid), "outside envelope fixture");
	Check(QFile::remove(manifestPath) && QFile::link(outsideEnvelope, manifestPath), "envelope symlink fixture");
	Check(!WriteHQCache(cache, valid), "write refuses envelope symlink");
	Check(Write(path, package), "envelope symlink package fixture");
	Check(!ReadHQCache(cache, current), "read refuses envelope symlink");
	Check(Read(outsideEnvelope) == valid, "external envelope remains unchanged");
	const auto linked = root + u"/linked"_s;
	Check(QFile::link(cache, linked), "cache directory symlink fixture");
	Check(!WriteHQCache(linked, valid), "write refuses directory symlink");
	Check(!ReadHQCache(linked, current), "read refuses directory symlink");
	Check(!CheckHQCacheFile(linked, asset), "check refuses directory symlink");
	// The whole profile may live behind a link, a junction or a short name.
	const auto nested = linked + u"/nested"_s;
	Check(WriteHQCache(nested, valid), "write works in a linked profile");
	Check(Write(nested + u"/"_s + asset.name, package), "linked profile package fixture");
	Check(CheckHQCacheFile(nested, asset), "check works in a linked profile");
	Check(ReadHQCache(nested, current).has_value(), "ready update found in a linked profile");
	Check(QDir(cache + u"/nested"_s).removeRecursively(), "remove linked profile fixture");
	const auto blocked = root + u"/blocked"_s;
	Check(QDir().mkpath(blocked + u"/manifest.json"_s), "non-file cache destination fixture");
	Check(!WriteHQCache(blocked, valid), "non-file cache destination rejected");
	Check(QFileInfo(blocked + u"/manifest.json"_s).isDir(), "failed atomic write leaves destination unchanged");
	std::cout << (Total - Failed) << '/' << Total << " cache checks passed\n";
	return Failed ? 1 : 0;
}
