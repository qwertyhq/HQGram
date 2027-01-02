#pragma once

#include "ayu/hq_lock_policy.h"
#include "data/data_peer_id.h"
#include "rpl/producer.h"

#include <set>

class PeerData;
class QWidget;
namespace Main { class Session; }

namespace AyuLock {

void ClearAll();
[[nodiscard]] bool AnyLocked();

// The chat needs the code right now.
[[nodiscard]] bool Closed(not_null<PeerData*> peer);

// The chat is protected, even if it is open at the moment. Notifications
// and News stay silent about such chats all the time.
[[nodiscard]] bool Locked(not_null<PeerData*> peer);

[[nodiscard]] bool Failed(not_null<Main::Session*> session);

// The chats that are closed now. If the list could not be read (see Failed)
// everything is closed and these are the opened exceptions.
[[nodiscard]] std::set<PeerId> ClosedIds(not_null<Main::Session*> session);
[[nodiscard]] std::set<PeerId> LockedIds(not_null<Main::Session*> session);
[[nodiscard]] Delay GetDelay(not_null<Main::Session*> session);
void SetDelay(not_null<Main::Session*> session, Delay delay);
void SetLocked(not_null<PeerData*> peer, bool locked);
void ForgetDeletedSecretChats(not_null<Main::Session*> session);
[[nodiscard]] rpl::producer<> Changes(not_null<Main::Session*> session);
[[nodiscard]] QString ClosedText();
void Open(not_null<PeerData*> peer);

// The chat went away from some window, closes it if no window shows it.
void Leave(not_null<PeerData*> peer);

// The window is minimised or hidden, nullptr means the whole application.
void Minimise(QWidget *window);
void SetApplicationHidden(bool hidden);

// The application or the computer is locked.
void CloseAll();
void Migrate(not_null<PeerData*> from, not_null<PeerData*> to);

} // namespace AyuLock
