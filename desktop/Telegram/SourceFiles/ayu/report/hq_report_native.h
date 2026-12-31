#pragma once

#include <QtCore/QString>

namespace HqReport {

void InstallHandler(const QString &path);
void RemoveHandler();
[[nodiscard]] QString ReadNativeCrash(const QString &path);
[[nodiscard]] QString MachineModel();
[[nodiscard]] QString MemoryInfo();
[[nodiscard]] bool DebuggerAttached();

} // namespace HqReport
