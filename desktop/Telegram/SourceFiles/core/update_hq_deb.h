#pragma once

#include <QtCore/QStringList>

#include <optional>

namespace Core::HQLinuxUpdate {

enum class PackageResult {
	Installed = 0,
	AlreadyInstalled = 10,
	Invalid = 11,
	Busy = 12,
	Failed = 13,
	Cancelled = 126,
	NoAgent = 127,
};

[[nodiscard]] bool IsPackage();
[[nodiscard]] PackageResult InstallPackage(const QString &directory);
[[nodiscard]] std::optional<int> RunPackageInstaller(
	int argc,
	char **argv,
	int current);
void SchedulePackageRestart(const QString &workdir, const QStringList &flags);
void RestartPackageIfRequested();

} // namespace Core::HQLinuxUpdate
