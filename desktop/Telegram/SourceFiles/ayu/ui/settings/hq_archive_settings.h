#pragma once

namespace Window {
class SessionController;
} // namespace Window

namespace Ayu::Archive {

void ShowSettings(not_null<Window::SessionController*> controller);
void ShowChatSettings(
	not_null<Window::SessionController*> controller,
	not_null<PeerData*> peer);

} // namespace Ayu::Archive
