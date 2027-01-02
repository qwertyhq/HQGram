#pragma once

#include "base/basic_types.h"
#include <QtCore/QString>

namespace Window {
class SessionController;
} // namespace Window

namespace HqReport {

void Start();
void Watch();
void Finish();
#ifdef Q_OS_MACOS
void WatchDisplay(QObject *owner, Fn<void(bool)> changed);
#endif // Q_OS_MACOS
[[nodiscard]] bool Clear();
[[nodiscard]] QString Report(not_null<Window::SessionController*> controller);
[[nodiscard]] QString Title();
void Show(not_null<Window::SessionController*> controller);
void Notify(not_null<Window::SessionController*> controller);

} // namespace HqReport
