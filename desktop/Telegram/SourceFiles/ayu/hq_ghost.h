#pragma once

#include "ayu/hq_ghost_policy.h"
#include "rpl/producer.h"

class PeerData;

namespace Main {
class Session;
} // namespace Main

namespace AyuGhost {

[[nodiscard]] ChatRules Get(not_null<PeerData*> peer);
[[nodiscard]] const Rules &List(not_null<Main::Session*> session);
void Set(not_null<PeerData*> peer, ChatRules rules);
void Migrate(not_null<PeerData*> from, not_null<PeerData*> to);
[[nodiscard]] bool hideRead(not_null<PeerData*> peer);
[[nodiscard]] bool ReadAfterAction(not_null<PeerData*> peer);
[[nodiscard]] bool hideTyping(not_null<PeerData*> peer);
[[nodiscard]] bool hideStories(not_null<PeerData*> peer);
[[nodiscard]] rpl::producer<> Changes(not_null<Main::Session*> session);

// What really applies to the chat: its own rules over the general mode.
[[nodiscard]] Status CurrentStatus(not_null<PeerData*> peer);
[[nodiscard]] rpl::producer<Status> StatusValue(not_null<PeerData*> peer);

} // namespace AyuGhost
