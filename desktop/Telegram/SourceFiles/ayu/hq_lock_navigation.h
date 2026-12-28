#pragma once

class PeerData;

namespace Window {
class SectionMemento;
class SessionController;
} // namespace Window

namespace AyuLock {

[[nodiscard]] bool CheckNavigation(
	not_null<Window::SessionController*> controller,
	PeerData *peer,
	Fn<void()> retry);
[[nodiscard]] bool CheckNavigation(
	not_null<Window::SessionController*> controller,
	const std::shared_ptr<Window::SectionMemento> &memento,
	Fn<void()> retry);

} // namespace AyuLock
