#include "core/update_hq_verify.h"
#include "core/update_hq_key.h"

#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QRegularExpression>

#include <openssl/evp.h>
#include <openssl/pem.h>
#include <openssl/rsa.h>

#include <limits>
#include <memory>

namespace Core {
namespace {

constexpr auto kMaxEnvelopeSize = 64 * 1024;
constexpr auto kSha256Size = 32;

bool ValidHttps(const QUrl &url) {
	return url.isValid()
		&& url.scheme() == QLatin1StringView("https")
		&& (url.port() == -1 || url.port() == 443)
		&& !url.authority(QUrl::FullyEncoded).contains('@')
		&& !url.hasFragment();
}

bool SafeName(const QString &name) {
	static const auto pattern = QRegularExpression(
		QString::fromLatin1("\\A[A-Za-z0-9._-]{1,160}\\z"));
	return pattern.match(name).hasMatch()
		&& name != QLatin1StringView(".")
		&& name != QLatin1StringView("..");
}

std::optional<QByteArray> DecodeBase64(const QJsonValue &value) {
	if (!value.isString()) {
		return std::nullopt;
	}
	const auto text = value.toString().toLatin1();
	const auto decoded = QByteArray::fromBase64Encoding(
		text,
		QByteArray::AbortOnBase64DecodingErrors);
	if (!decoded || decoded.decoded.toBase64() != text) {
		return std::nullopt;
	}
	return decoded.decoded;
}

bool VerifySignature(const QByteArray &payload, const QByteArray &signature) {
	const auto bio = std::unique_ptr<BIO, decltype(&BIO_free)>(
		BIO_new_mem_buf(kHQPublicKey, sizeof(kHQPublicKey) - 1),
		&BIO_free);
	if (!bio) {
		return false;
	}
	const auto key = std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)>(
		PEM_read_bio_PUBKEY(bio.get(), nullptr, nullptr, nullptr),
		&EVP_PKEY_free);
	const auto context = std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)>(
		EVP_MD_CTX_new(),
		&EVP_MD_CTX_free);
	if (!key || !context
		|| EVP_PKEY_id(key.get()) != EVP_PKEY_RSA
		|| signature.size() != EVP_PKEY_size(key.get())) {
		return false;
	}
	auto keyContext = static_cast<EVP_PKEY_CTX*>(nullptr);
	return EVP_DigestVerifyInit(
			context.get(),
			&keyContext,
			EVP_sha256(),
			nullptr,
			key.get()) == 1
		&& EVP_PKEY_CTX_set_rsa_padding(
			keyContext,
			RSA_PKCS1_PADDING) == 1
		&& EVP_DigestVerify(
			context.get(),
			reinterpret_cast<const uchar*>(signature.constData()),
			size_t(signature.size()),
			reinterpret_cast<const uchar*>(payload.constData()),
			size_t(payload.size())) == 1;
}

std::optional<qint64> PositiveInteger(const QJsonValue &value) {
	if (!value.isDouble()) {
		return std::nullopt;
	}
	const auto number = value.toDouble();
	if (!(number > 0) || !(number <= 9007199254740991.)) {
		return std::nullopt;
	}
	const auto result = qint64(number);
	return (double(result) == number) ? std::optional(result) : std::nullopt;
}

std::optional<HQAsset> ReadAsset(
		const QJsonValue &value,
		int build,
		const QString &suffix,
		QString &version) {
	if (value.isUndefined()) {
		return HQAsset();
	} else if (!value.isObject()) {
		return std::nullopt;
	}
	const auto object = value.toObject();
	const auto name = object.value(QLatin1StringView("name")).toString();
	const auto size = PositiveInteger(object.value(QLatin1StringView("size")));
	const auto hash = object.value(QLatin1StringView("sha256")).toString();
	static const auto namePattern = QRegularExpression(QString::fromLatin1(
		"\\AHQGram-([0-9]+\\.[0-9]+\\.[0-9]+)-([0-9]+)-(.+)\\z"));
	static const auto hashPattern = QRegularExpression(QString::fromLatin1(
		"\\A[0-9a-fA-F]{64}\\z"));
	const auto match = namePattern.match(name);
	if (!size
		|| !SafeName(name)
		|| !match.hasMatch()
		|| match.captured(2) != QString::number(build)
		|| match.captured(3) != suffix
		|| !hashPattern.match(hash).hasMatch()) {
		return std::nullopt;
	}
	if (version.isEmpty()) {
		version = match.captured(1);
	} else if (version != match.captured(1)) {
		return std::nullopt;
	}
	return HQAsset{
		name,
		*size,
		QByteArray::fromHex(hash.toLatin1()),
	};
}

} // namespace

std::optional<HQManifest> VerifyHQManifest(
		const QByteArray &envelope,
		int current) {
	if (envelope.isEmpty() || envelope.size() > kMaxEnvelopeSize) {
		return std::nullopt;
	}
	const auto outer = QJsonDocument::fromJson(envelope);
	if (!outer.isObject()) {
		return std::nullopt;
	}
	const auto object = outer.object();
	const auto payload = DecodeBase64(object.value(QLatin1StringView("payload")));
	const auto signature = DecodeBase64(
		object.value(QLatin1StringView("signature")));
	if (!payload || !signature || !VerifySignature(*payload, *signature)) {
		return std::nullopt;
	}
	const auto inner = QJsonDocument::fromJson(*payload);
	if (!inner.isObject()) {
		return std::nullopt;
	}
	const auto fields = inner.object();
	const auto build = PositiveInteger(fields.value(QLatin1StringView("build")));
	const auto tag = fields.value(QLatin1StringView("tag")).toString();
	if (!build
		|| *build > std::numeric_limits<int>::max()
		|| *build < current
		|| !SafeName(tag)) {
		return std::nullopt;
	}
	auto version = QString();
	const auto macos = ReadAsset(
		fields.value(QLatin1StringView("macos")),
		int(*build),
		QString::fromLatin1("macos-arm64.dmg"),
		version);
	const auto windows = ReadAsset(
		fields.value(QLatin1StringView("windows")),
		int(*build),
		QString::fromLatin1("windows-x64-setup.exe"),
		version);
	const auto linuxAsset = ReadAsset(
		fields.value(QLatin1StringView("linux")),
		int(*build),
		QString::fromLatin1("linux-x64.tar.xz"),
		version);
	const auto linuxDeb = ReadAsset(
		fields.value(QLatin1StringView("linux_deb")),
		int(*build),
		QString::fromLatin1("linux-amd64.deb"),
		version);
	if (!macos || !windows || !linuxAsset || !linuxDeb
		|| (macos->name.isEmpty()
			&& windows->name.isEmpty()
			&& linuxAsset->name.isEmpty()
			&& linuxDeb->name.isEmpty())) {
		return std::nullopt;
	}
	return HQManifest{
		int(*build), tag, *macos, *windows, *linuxAsset, *linuxDeb,
	};
}

bool VerifyHQFile(
		const HQAsset &asset,
		qint64 size,
		const QByteArray &rawDigest) {
	return asset.size > 0
		&& asset.size == size
		&& rawDigest.size() == kSha256Size
		&& asset.sha256.size() == kSha256Size
		&& asset.sha256 == rawDigest;
}

bool ValidHQSource(const QUrl &url) {
	if (!ValidHttps(url)
		|| url.host() != QLatin1StringView("github.com")
		|| url.hasQuery()) {
		return false;
	}
	const auto prefix = QLatin1StringView(
		"/qwertyhq/HQGram/releases/latest/download/");
	const auto path = url.path(QUrl::FullyEncoded);
	return path.startsWith(prefix) && SafeName(path.mid(prefix.size()));
}

bool ValidHQRedirect(
		const QUrl &target,
		int previousRedirects,
		const QString &name) {
	if (!ValidHttps(target) || !SafeName(name)) {
		return false;
	} else if (previousRedirects == 1) {
		return target.host()
			== QLatin1StringView("release-assets.githubusercontent.com")
			&& target.path().startsWith('/');
	} else if (previousRedirects != 0
		|| target.host() != QLatin1StringView("github.com")
		|| target.hasQuery()) {
		return false;
	}
	const auto prefix = QLatin1StringView(
		"/qwertyhq/HQGram/releases/download/");
	const auto path = target.path(QUrl::FullyEncoded);
	if (!path.startsWith(prefix)) {
		return false;
	}
	const auto parts = path.mid(prefix.size()).split('/');
	return parts.size() == 2 && SafeName(parts[0]) && parts[1] == name;
}

} // namespace Core
