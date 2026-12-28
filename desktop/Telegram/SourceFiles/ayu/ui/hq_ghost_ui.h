#pragma once

class PeerData;

namespace Window {
class SessionController;
} // namespace Window

namespace AyuGhost {

void ShowChatSettings(
	not_null<Window::SessionController*> controller,
	not_null<PeerData*> peer);
void ShowChats(not_null<Window::SessionController*> controller);

} // namespace AyuGhost
