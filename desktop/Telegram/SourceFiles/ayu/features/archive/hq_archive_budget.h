#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QString>
#include <QtCore/QStringList>

namespace Ayu::Archive::Budget {

[[nodiscard]] QString FileName(quint64 mediaId, const QString &filename, bool photo);
[[nodiscard]] QString Path(const QString &root, const QString &name);
[[nodiscard]] QString Resolve(const QString &root, const QString &saved);
bool Prune(const QString &root, const QStringList &referenced);
[[nodiscard]] qint64 Size(const QString &root);
void Enforce(const QString &root, qint64 limit);
[[nodiscard]] bool Copy(
	const QString &source,
	const QString &target,
	const QByteArray &bytes = {},
	bool overwrite = false);

} // namespace Ayu::Archive::Budget
