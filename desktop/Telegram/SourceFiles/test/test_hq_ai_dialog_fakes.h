#pragma once

#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QObject>
#include <QtCore/QPointer>
#include <QtCore/QTimer>

#include <functional>
#include <map>
#include <memory>
#include <type_traits>
#include <utility>
#include <vector>

#include "base/basic_types.h"
#include "rpl/event_stream.h"

struct PeerId {
	quint64 value = 0;
	explicit PeerId(quint64 value = 0) : value(value) {}
};
struct MsgId {
	std::int64_t bare = 0;
	explicit MsgId(std::int64_t value = 0) : bare(value) {}
};
template <typename T> struct TestPointer {
	T *value = nullptr;
	T *get() const { return value; }
	T *operator->() const { return value; }
	operator T*() const { return value; }
};
struct PeerData {
	PeerId id;
	QString title;
};
class History;
class HistoryItem;
namespace Main { class Session; }
namespace Data {
struct MessageUpdate {
	enum Flag { Edited = 1, Destroyed = 2 };
	HistoryItem *item = nullptr;
};
struct PeerUpdate {
	enum Flag { Rights = 1, MessagesTTL = 2, FullInfo = 4, ChannelAmIn = 8 };
	PeerData *peer = nullptr;
};
struct Changes {
	rpl::event_stream<MessageUpdate> messages;
	rpl::event_stream<PeerUpdate> peers;
	rpl::producer<MessageUpdate> messageUpdates(int) { return messages.events(); }
	rpl::producer<PeerUpdate> peerUpdates(int) { return peers.events(); }
};
struct ChatFilters {
	rpl::event_stream<> updates;
	rpl::producer<> changed() const { return updates.events(); }
	bool loaded() const { return true; }
};
struct Session {
	ChatFilters filters;
	ChatFilters &chatsFilters() { return filters; }
	std::map<quint64, History*> histories;
	std::map<std::pair<quint64, std::int64_t>, HistoryItem*> messages;
	TestPointer<History> history(PeerId peer) { return { histories.at(peer.value) }; }
	HistoryItem *message(PeerData *peer, MsgId message) {
		const auto found = messages.find({peer->id.value, message.bare});
		return found == messages.end() ? nullptr : found->second;
	}
};
} // namespace Data

namespace Main {
class Session {
public:
	Session &account() { return *this; }
	Session &domain() { return *this; }
	rpl::event_stream<Session*> active;
	rpl::producer<Session*> activeSessionChanges() { return active.events(); }
	quint64 uniqueId() const { return 1; }
	Data::Session &data() { return storage; }
	Data::Changes &changes() { return updates; }
	rpl::lifetime &lifetime() { return life; }
private:
	Data::Session storage;
	Data::Changes updates;
	rpl::lifetime life;

};
} // namespace Main

namespace Window {
struct SessionController {
	Main::Session *owner;
	Main::Session &session() { return *owner; }
};
} // namespace Window

class History {
public:
	PeerData *peer = nullptr;
	Main::Session *parent = nullptr;
	bool allowed = true;
	Main::Session &session() { return *parent; }
	Data::Session &owner() { return parent->data(); }

};
class HistoryItem {
public:
	MsgId id;
	History *source = nullptr;
	bool allowed = true;
	TestPointer<History> history() { return { source }; }

};

namespace HqAi {
QString ModelSlug();
QJsonObject ChatData(quint64 selfId);
bool SaveChatData(quint64 selfId, QJsonObject data);
inline void SaveChatDataLater(quint64 selfId, QJsonObject data, std::function<void()> failed) {
	if (!SaveChatData(selfId, std::move(data)) && failed) failed();
}
bool Enabled();
bool SignedIn();
bool SigningIn();
bool Permitted(quint64 selfId, quint64 peerId);
void Permit(quint64 selfId, quint64 peerId);
rpl::producer<> Changes();
rpl::producer<> ProviderChanges();
rpl::producer<quint64> PermissionResets();
inline QString Text(const char *en, const char *) { return QString::fromUtf8(en); }
} // namespace HqAi
namespace Ayu {
inline bool UseRussian() { return false; }
}
namespace AyuLock {
rpl::producer<> Changes(Main::Session *session);
}
template <typename F> void InvokeQueued(QObject *owner, F function) {
	QTimer::singleShot(0, owner, std::move(function));
}
