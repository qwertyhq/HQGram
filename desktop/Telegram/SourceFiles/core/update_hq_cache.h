#pragma once

#include "core/update_hq_verify.h"
#ifdef HQGRAM_PORTABLE_LINUX
#include "core/update_hq_deb.h"
#endif // HQGRAM_PORTABLE_LINUX

#include <QtCore/QCryptographicHash>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QFileInfo>
#include <QtCore/QRegularExpression>
#include <QtCore/QSaveFile>

namespace Core {
namespace HQCacheDetails {

inline const QRegularExpression &InstallerPattern() {
	static const auto result = QRegularExpression(QString::fromLatin1(
		"\\AHQGram-[0-9]+[.][0-9]+[.][0-9]+-([0-9]+)-"
		"(macos-arm64[.]dmg|windows-x64-setup[.]exe|linux-x64[.]tar[.]xz"
		"|linux-amd64[.]deb)\\z"));
	return result;
}

inline QString EnvelopePath(const QString &dir) {
	return QDir(dir).filePath(QString::fromLatin1("manifest.json"));
}

inline std::optional<QString> Directory(const QString &dir, bool create) {
	if (dir.isEmpty()) {
		return std::nullopt;
	}
	// Only the folder itself is checked: a profile reached through a link,
	// a short name or another letter case is an ordinary profile.
	const auto absolute = QDir(dir).absolutePath();
	if (QFileInfo(absolute).isSymLink()
		|| (create && !QDir().mkpath(absolute))) {
		return std::nullopt;
	}
	return QFileInfo(absolute).isDir()
		? std::optional(absolute)
		: std::nullopt;
}

inline bool PlainFile(const QString &path) {
	const auto info = QFileInfo(path);
	return info.isFile() && !info.isSymLink();
}

inline HQAsset PlatformAsset(const HQManifest &manifest) {
#ifdef Q_OS_MACOS
	return manifest.macos;
#elif defined Q_OS_WIN
	return manifest.windows;
#elif defined HQGRAM_PORTABLE_LINUX
	return HQLinuxUpdate::IsPackage() ? manifest.linuxDeb : manifest.linuxAsset;
#else
	return manifest.linuxAsset;
#endif // Q_OS_MACOS
}

inline void ClearInstallers(const QString &dir, const QString &keep) {
	const auto directory = QDir(dir);
	for (const auto &name : directory.entryList(QDir::Files | QDir::NoSymLinks)) {
		if (name != keep && InstallerPattern().match(name).hasMatch()) {
			QFile::remove(directory.filePath(name));
		}
	}
}

inline void RetryCleanup(const QString &dir, int current) {
	const auto path = Directory(dir, false);
	if (!path) {
		return;
	}
	const auto directory = QDir(*path);
	for (const auto &name : directory.entryList(QDir::Files | QDir::NoSymLinks)) {
		const auto match = InstallerPattern().match(name);
		auto ok = false;
		const auto build = match.captured(1).toInt(&ok);
		if (ok && build <= current) {
			QFile::remove(directory.filePath(name));
		}
	}
}

} // namespace HQCacheDetails

[[nodiscard]] inline bool CheckHQCacheFile(QString dir, const HQAsset &asset) {
	const auto directory = HQCacheDetails::Directory(dir, false);
	if (!directory
		|| asset.size <= 0
		|| !HQCacheDetails::InstallerPattern().match(asset.name).hasMatch()) {
		return false;
	}
	const auto path = QDir(*directory).filePath(asset.name);
	if (!HQCacheDetails::PlainFile(path)) {
		return false;
	}
	auto file = QFile(path);
	auto hash = QCryptographicHash(QCryptographicHash::Sha256);
	return file.open(QIODevice::ReadOnly)
		&& file.size() == asset.size
		&& hash.addData(&file)
		&& file.error() == QFileDevice::NoError
		&& file.pos() == asset.size
		&& VerifyHQFile(asset, file.size(), hash.result())
		&& HQCacheDetails::PlainFile(path);
}

[[nodiscard]] inline std::optional<HQManifest> ReadHQCache(
		QString dir,
		int current) {
	const auto directory = HQCacheDetails::Directory(dir, false);
	if (!directory) {
		return std::nullopt;
	}
	auto manifest = std::optional<HQManifest>();
	const auto path = HQCacheDetails::EnvelopePath(*directory);
	if (HQCacheDetails::PlainFile(path)) {
		auto file = QFile(path);
		if (file.open(QIODevice::ReadOnly) && file.size() <= 64 * 1024) {
			manifest = VerifyHQManifest(file.read(64 * 1024 + 1), current);
		}
	}
	auto keep = QString();
	if (manifest && manifest->build > current) {
		const auto asset = HQCacheDetails::PlatformAsset(*manifest);
		if (CheckHQCacheFile(*directory, asset)) {
			keep = asset.name;
		}
	}
	HQCacheDetails::ClearInstallers(*directory, keep);
	return keep.isEmpty() ? std::nullopt : manifest;
}

[[nodiscard]] inline bool WriteHQCache(QString dir, QByteArray envelope) {
	if (!VerifyHQManifest(envelope, 0)) {
		return false;
	}
	const auto directory = HQCacheDetails::Directory(dir, true);
	if (!directory) {
		return false;
	}
	const auto path = HQCacheDetails::EnvelopePath(*directory);
	const auto info = QFileInfo(path);
	if (info.isSymLink() || (info.exists() && !HQCacheDetails::PlainFile(path))) {
		return false;
	}
	auto file = QSaveFile(path);
	return file.open(QIODevice::WriteOnly)
		&& file.write(envelope) == envelope.size()
		&& file.commit();
}

} // namespace Core
