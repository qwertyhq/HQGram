#pragma once

namespace Window {
class SessionController;
} // namespace Window

class PeerData;

namespace Ayu::Archive {

void ShowSearch(
	not_null<Window::SessionController*> controller,
	PeerData *peer = nullptr);

} // namespace Ayu::Archive
