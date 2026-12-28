#pragma once

class PeerData;

namespace Ui {
class SettingsButton;
} // namespace Ui

namespace Window {
class SessionController;
} // namespace Window

namespace AyuGhost {

void ShowChatSettings(
	not_null<Window::SessionController*> controller,
	not_null<PeerData*> peer);
void ShowChats(not_null<Window::SessionController*> controller);

// Shows on the profile button whether the ghost mode works in the chat.
void SetupProfileButton(
	not_null<Ui::SettingsButton*> button,
	not_null<PeerData*> peer);

} // namespace AyuGhost
