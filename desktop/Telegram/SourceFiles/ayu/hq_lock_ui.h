#pragma once

class PeerData;

namespace Window {
class SessionController;
} // namespace Window

namespace AyuLock {

void ShowSettings(not_null<Window::SessionController*> controller);
void Toggle(
	not_null<Window::SessionController*> controller,
	not_null<PeerData*> peer);
[[nodiscard]] QString ActionText(not_null<PeerData*> peer);
[[nodiscard]] QString SettingsText();
[[nodiscard]] QString ClosedText();

} // namespace AyuLock
