#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QString>
#include <QtCore/QStringList>

#include <optional>

namespace Core::HQLinuxUpdate {

struct Prepared {
	QString root;
	QString target;
};

[[nodiscard]] QString ExecutablePath();
[[nodiscard]] bool RegisterInstance(const QString &target);
[[nodiscard]] bool CanInstall(const QString &target);
[[nodiscard]] bool AnotherInstance(const QString &target);
[[nodiscard]] Prepared Prepare(
	const QString &archive,
	const QString &target,
	const QByteArray &envelope,
	int current);
[[nodiscard]] bool Launch(
	const Prepared &prepared,
	const QString &workdir,
	const QStringList &flags);
[[nodiscard]] bool Commit(const Prepared &prepared);
void Cancel(const Prepared &prepared);
void ConfirmStarted();
[[nodiscard]] std::optional<int> RunHelper(int argc, char **argv, int current);

} // namespace Core::HQLinuxUpdate
