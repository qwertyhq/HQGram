#pragma once

#include "rpl/producer.h"

namespace Main {
class Session;
} // namespace Main

namespace Window {
class SessionController;
} // namespace Window

namespace Ayu::Online {

[[nodiscard]] bool Enabled(not_null<Main::Session*> session);
void SetEnabled(not_null<Main::Session*> session, bool enabled);
[[nodiscard]] rpl::producer<bool> EnabledValue(
	not_null<Main::Session*> session);
[[nodiscard]] rpl::producer<int> CountValue(
	not_null<Main::Session*> session);
void ShowList(not_null<Window::SessionController*> controller);

} // namespace Ayu::Online
