#pragma once

#include "rpl/rpl.h"

#include <QtCore/QString>

namespace Window {
class SessionController;
} // namespace Window

namespace HqAi {

struct Failure;
[[nodiscard]] QString EffortTitle();
void ShowFailure(
	not_null<Window::SessionController*> controller,
	const Failure &error);
[[nodiscard]] rpl::producer<QString> SettingsTitle();
void ShowSettings(not_null<Window::SessionController*> controller);

} // namespace HqAi
