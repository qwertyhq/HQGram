#include "ayu/features/archive/hq_archive_budget.h"

#include "ayu/features/archive/hq_archive_rules.h"

#include <QtCore/QDir>
#include <QtCore/QFileInfo>
#include <QtCore/QSaveFile>
#include <QtCore/QRegularExpression>
#include <QtCore/QSet>
#include <algorithm>
#include <map>

namespace Ayu::Archive::Budget {
namespace {

bool LinkedRoot(const QString &root) {
	const auto info = QFileInfo(root);
	return root.isEmpty() || info.isSymLink() || QFileInfo(info.path()).isSymLink();
}

QFileInfoList Files(const QString &root) {
	if (LinkedRoot(root)) {
		return {};
	}
	return QDir(root).entryInfoList(
		{ QString::fromLatin1("hq-*") },
		QDir::Files | QDir::NoSymLinks,
		QDir::Time | QDir::Reversed);
}

QString SavedName(const QString &path) {
	auto portable = path;
	portable.replace('\\', '/');
	return portable.section('/', -1);
}

qint64 Total(const QFileInfoList &files) {
	auto result = qint64(0);
	for (const auto &file : files) {
		result += file.size();
	}
	return result;
}

} // namespace

QString FileName(quint64 mediaId, const QString &filename, bool photo) {
	if (!mediaId) {
		return {};
	}
	auto result = QString::fromLatin1(photo ? "hq-p%1" : "hq-d%1").arg(mediaId);
	const auto suffix = photo ? QString::fromLatin1("jpg") : QFileInfo(filename).suffix().toLower();
	static const auto valid = QRegularExpression(QString::fromLatin1("\\A[a-z0-9]{1,16}\\z"));
	if (valid.match(suffix).hasMatch()) {
		result += '.' + suffix;
	}
	return result;
}

QString Path(const QString &root, const QString &name) {
	if (LinkedRoot(root)) {
		return {};
	}
	const auto target = QDir(root).absoluteFilePath(name);
	if (QFileInfo(target).exists()) {
		return target;
	}
	static auto roots = std::map<QString, std::map<QString, QString>>();
	const auto [i, added] = roots.try_emplace(root);
	auto &paths = i->second;
	if (added) {
		for (const auto &file : Files(root)) {
			paths.emplace(file.completeBaseName(), file.absoluteFilePath());
		}
	}
	const auto stem = name.section('.', 0, 0);
	if (const auto found = paths.find(stem)
		; found != paths.end() && QFileInfo(found->second).exists()) {
		return found->second;
	}
	paths[stem] = target;
	return target;
}

QString Resolve(const QString &root, const QString &saved) {
	const auto directory = QFileInfo(root).canonicalFilePath();
	const auto name = SavedName(saved);
	if (LinkedRoot(root) || directory.isEmpty() || !name.startsWith(QLatin1String("hq-"))) {
		return {};
	}
	const auto candidate = QFileInfo(QDir(directory).filePath(name));
	return candidate.isFile()
		&& !candidate.isSymLink()
		&& candidate.canonicalPath() == directory
		? candidate.canonicalFilePath()
		: QString();
}

bool Prune(const QString &root, const QStringList &referenced) {
	if (LinkedRoot(root) || (QDir(root).exists() && !QDir(root).isReadable())) {
		return false;
	}
	auto ok = true;
	auto keep = QSet<QString>();
	for (const auto &path : referenced) {
		keep.insert(SavedName(path));
	}
	for (const auto &file : Files(root)) {
		if (!keep.contains(file.fileName()) && !QFile::remove(file.absoluteFilePath())) {
			ok = false;
		}
	}
	return ok;
}

qint64 Size(const QString &root) {
	return Total(Files(root));
}

void Enforce(const QString &root, qint64 limit) {
	if (limit <= 0) {
		return;
	}
	const auto files = Files(root);
	auto remaining = EvictionBytes(Total(files), limit);
	for (const auto &file : files) {
		if (!remaining) {
			break;
		}
		if (QFile::remove(file.absoluteFilePath())) {
			remaining -= std::min(remaining, std::uint64_t(file.size()));
		}
	}
}

bool Copy(
		const QString &source,
		const QString &target,
		const QByteArray &bytes,
		bool overwrite) {
	const auto existing = QFileInfo(target);
	if (existing.isSymLink()) {
		return false;
	} else if (!overwrite && existing.exists()) {
		return existing.isFile();
	} else if (source.isEmpty() && bytes.isEmpty()) {
		return false;
	}
	auto input = QFile(source);
	auto output = QSaveFile(target);
	if ((bytes.isEmpty()
			&& (!input.open(QIODevice::ReadOnly) || input.size() <= 0))
		|| !output.open(QIODevice::WriteOnly)) {
		return false;
	}
	if (!bytes.isEmpty()) {
		return output.write(bytes) == bytes.size() && output.commit();
	}
	const auto expected = input.size();
	auto copied = qint64(0);
	auto buffer = QByteArray(64 * 1024, Qt::Uninitialized);
	while (!input.atEnd()) {
		const auto read = input.read(buffer.data(), buffer.size());
		if (read <= 0 || output.write(buffer.constData(), read) != read) {
			return false;
		}
		copied += read;
	}
	return copied == expected && output.commit();
}

} // namespace Ayu::Archive::Budget
