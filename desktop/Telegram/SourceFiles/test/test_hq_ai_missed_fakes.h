#pragma once

#include <QtCore/QDateTime>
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

inline QString operator""_q(const char16_t *value, size_t size) {
	return QString::fromUtf16(value, size);
}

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
	operator T *() const { return value; }
	T *operator->() const { return value; }
};
struct ChatData;
struct ChannelData;
struct PeerData {
	PeerId id;
	QString title;
	ChatData *chat = nullptr;
	ChannelData *channel = nullptr;
	ChatData *asChat() const { return chat; }
	ChannelData *asChannel() const { return channel; }
	bool isSelf() const { return false; }
};
struct ChatData : PeerData {
	bool member = true;
	bool amIn() const { return member; }
};
struct ChannelData : PeerData {
	bool member = true;
	bool broadcast = true;
	bool forbidden = false;
	bool isForbidden() const { return forbidden; }
	QString handle = u"public_news"_q;
	bool amIn() const { return member; }
	bool isBroadcast() const { return broadcast; }
	QString username() const { return handle; }
};
class History;
class HistoryItem;
struct HistoryMessageEdited { qint64 date = 0; };
template <typename T> using Fn = std::function<T>;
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
struct Filters {
	rpl::event_stream<> updates;
	rpl::producer<> changed() { return updates.events(); }
};
struct Session {
	Filters filters;
	Filters &chatsFilters() { return filters; }
	std::map<quint64, History*> histories;
	std::map<std::pair<quint64, std::int64_t>, HistoryItem*> messages;
	TestPointer<History> history(PeerId peer) { return { histories.at(peer.value) }; }
	History *historyLoaded(PeerId peer) const {
		const auto found = histories.find(peer.value);
		return found == histories.end() ? nullptr : found->second;
	}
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

class History {
public:
	PeerData *peer = nullptr;
	Main::Session *parent = nullptr;
	bool allowed = true;
	bool listed = true;
	bool inChatList() const { return listed; }
	int index = 0;
	HistoryItem *chatListMessage() { return nullptr; }
	qint64 chatListTimeId() const { return QDateTime::currentSecsSinceEpoch(); }
	int unreadCount() const { return 100; }
	Main::Session &session() { return *parent; }
	Data::Session &owner() { return parent->data(); }

};
class HistoryItem {
public:
	MsgId id;
	History *source = nullptr;
	bool allowed = true;
	QString text;
	template <typename T> T *Get() { return nullptr; }
	struct Original { QString text; };
	Original originalText() const { return {text}; }
	qint64 date() const { return QDateTime::currentSecsSinceEpoch(); }
	PeerData *author() { return source->peer; }
	bool media() const { return false; }
	TestPointer<History> history() { return { source }; }

};

namespace HqAi {
QString ModelSlug();
QJsonObject ChatData(quint64 selfId);
bool SaveChatData(quint64 selfId, QJsonObject data);
bool Enabled();
bool SignedIn();
bool SigningIn();
bool Permitted(quint64 selfId, quint64 peerId);
void Permit(quint64 selfId, quint64 peerId);
rpl::producer<> Changes();
rpl::producer<> ProviderChanges();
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

#include "ayu/ai/hq_ai_tools.h"
#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_provider.h"
namespace HqAi {
QObject *GenerateDigest(QObject *, QJsonArray, QString, std::function<void(QString)>,
	std::function<void(Failure)>, std::function<void()>, std::function<bool()>);
struct DigestIssue {
	QString text;
	QString error;
	int waiting = 0;
	ToolLabels labels;
	bool read = false;
};
bool Allowed(History *history);
bool Allowed(HistoryItem *item);
QString ChatTitle(History *history, bool russian);
rpl::producer<> DigestUpdates();
bool DigestActive(Main::Session *, const QJsonObject &);
bool DigestStopping(Main::Session *, const QJsonObject &);
void DigestProgressUpdate(Main::Session *, const QJsonObject &, QString text);
void RunDigest(Main::Session *, QJsonObject, std::function<void(DigestIssue)>);
inline constexpr auto kNewsOverviewLimit = 200;
inline std::vector<Message> SpreadNews(std::vector<Message> messages, int limit) {
 if (int(messages.size()) > limit) messages.resize(limit);
 return messages;
}
std::function<void()> ReadNews(Main::Session *, const ToolArguments &,
	std::function<void(MessageSelection)>);
}
