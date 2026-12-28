#pragma once

namespace Core {

[[nodiscard]] bool HQCanInstall();
#ifdef Q_OS_WIN
void HQPrepareWindows(const QString &path, Fn<void(bool)> done);
void HQCancelWindows();
#elif defined Q_OS_MAC
[[nodiscard]] bool HQLaunchInstaller(const QString &path);
[[nodiscard]] bool HQAnotherInstance();
void HQConfirmInstall();
void HQPrepareMac(const QString &path, int build, Fn<void(bool)> done);
void HQCancelPrepared();
#endif // Q_OS_WIN || Q_OS_MAC

} // namespace Core
