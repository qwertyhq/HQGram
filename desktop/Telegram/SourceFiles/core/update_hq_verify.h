#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QString>
#include <QtCore/QUrl>

#include <optional>

namespace Core {

struct HQAsset {
	QString name;
	qint64 size = 0;
	QByteArray sha256;
};

struct HQManifest {
	int build = 0;
	QString tag;
	HQAsset macos;
	HQAsset windows;
	HQAsset linuxAsset;
	HQAsset linuxDeb;
};

[[nodiscard]] std::optional<HQManifest> VerifyHQManifest(
	const QByteArray &envelope,
	int current);
[[nodiscard]] bool VerifyHQFile(
	const HQAsset &asset,
	qint64 size,
	const QByteArray &rawDigest);
[[nodiscard]] bool ValidHQSource(const QUrl &url);
[[nodiscard]] bool ValidHQRedirect(
	const QUrl &target,
	int previousRedirects,
	const QString &name);

} // namespace Core
