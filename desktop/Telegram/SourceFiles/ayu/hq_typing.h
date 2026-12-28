#pragma once

#include "ayu/hq_typing_policy.h"
#include "rpl/producer.h"

#include <vector>

class PeerData;

namespace Main {
class Session;
} // namespace Main

namespace Window {
class SessionController;
} // namespace Window

namespace AyuTyping {

[[nodiscard]] bool Available(not_null<PeerData*> peer);
[[nodiscard]] bool Active(not_null<PeerData*> peer);
[[nodiscard]] Action Current(not_null<PeerData*> peer);
[[nodiscard]] std::vector<PeerData*> List();
[[nodiscard]] bool Set(
	not_null<PeerData*> peer,
	Action action,
	Duration duration = Duration::Hour);
void Stop(not_null<PeerData*> peer);
void StopSession(not_null<Main::Session*> session);
void StopAll();
[[nodiscard]] rpl::producer<> Changes();
[[nodiscard]] QString Indicator(not_null<PeerData*> peer);
void ShowChatSettings(
	not_null<Window::SessionController*> controller,
	not_null<PeerData*> peer);
void ShowChats(not_null<Window::SessionController*> controller);

} // namespace AyuTyping
