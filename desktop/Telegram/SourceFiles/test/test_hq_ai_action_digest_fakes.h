#pragma once

#include "ayu/ai/hq_ai_action.h"
#include "ayu/ai/hq_ai_tools.h"

#include <map>
#include <set>

inline QString operator""_q(const char16_t *value, std::size_t count) {
	return QString::fromUtf16(value, int(count));
}

struct PeerId {
	quint64 value = 0;
	explicit PeerId(quint64 value = 0) : value(value) {}
};
struct ChannelData {
	bool member = true;
	bool amIn() const { return member; }
};
struct PeerData {
	PeerId id;
	QString title;
	ChannelData *channel = nullptr;
	ChannelData *asChannel() const { return channel; }
	QString name() const { return title; }
};
namespace Dialogs {
struct Row {
	History *value = nullptr;
	const Row &key() const { return *this; }
	History *history() const { return value; }
};
struct MainList {
	std::vector<Row*> rows;
	const std::vector<Row*> *indexed() const { return &rows; }
};
} // namespace Dialogs
namespace Data {
struct ChatFilter {
	int number = 0;
	QString title;
	std::set<History*> chats;
	int id() const { return number; }
	struct Title { QString text; };
	Title titleText() const { return {title}; }
	bool contains(History *history) const { return chats.contains(history); }
	const std::set<History*> &always() const { return chats; }
};
struct ChatFilters {
	std::vector<ChatFilter> values;
	Dialogs::MainList rows;
	bool ready = true;
	bool loaded() const { return ready; }
	void load() {}
	const std::vector<ChatFilter> &list() const { return values; }
	Dialogs::MainList *chatsList(int) { return &rows; }
};
struct Session {
	ChatFilters filters;
	std::map<quint64, History*> histories;
	ChatFilters &chatsFilters() { return filters; }
	History *historyLoaded(PeerId id) const {
		const auto found = histories.find(id.value);
		return found == histories.end() ? nullptr : found->second;
	}
};
} // namespace Data
namespace Main {
class Session {
public:
	Data::Session storage;
	quint64 uniqueId() const { return 1; }
	Data::Session &data() { return storage; }

};
} // namespace Main
class History {
public:
	PeerData *peer = nullptr;
	Main::Session *owner = nullptr;
	bool allowed = true;
	bool listed = true;
	bool inChatList() const { return listed; }
	Main::Session &session() { return *owner; }

};
namespace Ayu {
inline bool UseRussian() { return false; }
} // namespace Ayu
namespace HqAi {
enum class DigestFolderStatus { Loading, Ready, Missing };
DigestFolderStatus CheckDigestFolder(Main::Session *session,
	const QJsonObject &config, QString *renamed = nullptr);
QJsonArray DigestData(quint64 selfId);
bool SaveDigestData(quint64 selfId, QJsonArray digests);
bool Enabled();
QString Text(const char *english, const char *russian);
QString PrepareDigest(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitDigest(Main::Session *session, ActionCard card, ActionDone done);
QJsonArray DigestState(Main::Session *session);
void RunOnce(Main::Session *session, QJsonObject config);
void StartDigest(Main::Session *session, QString id);
} // namespace HqAi
