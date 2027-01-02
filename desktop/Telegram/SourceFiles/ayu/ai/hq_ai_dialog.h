#pragma once

#include "ayu/ai/hq_ai_action.h"
#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_file_types.h"
#include "ayu/ai/hq_ai_tools.h"
#include "rpl/producer.h"
#include "rpl/variable.h"

#include <QtCore/QDateTime>
#include <QtCore/QObject>
#include <QtCore/QStringList>
#include <QtCore/QSet>

#include <memory>
#include <vector>

class History;
namespace Main { class Session; }

namespace HqAi {

struct DialogEntry {
	QString text;
	QDateTime time;
	bool mine = false;
	QStringList timeline;
	int seconds = 0;
	std::vector<FileAttachment> files;
	std::vector<History*> attached;
};

// Sent while the assistant works, waits for the end of the current step.
struct DialogQueued {
	DialogEntry entry;
	std::vector<History*> chats;
};

inline constexpr auto kDialogQueueLimit = 10;

struct DialogStep {
	int entry = 0;
	History *history = nullptr;
	QString title;
	QString from;
	QString to;
	int count = 0;
};

struct DialogRead {
	History *history = nullptr;
	QString query;
	QString from;
	QString to;
	int limit = 0;
	int before = 0;
	bool global = false;
	bool unreadOnly = false;
	bool mineOnly = false;
	bool preview = false;
	bool scheduled = false;
	int sortCount = -1;
	bool news = false;
	// The private channels met in News, one question for all of them.
	std::vector<History*> newsPrivate;
	int newsPublic = 0;
	std::shared_ptr<rpl::variable<bool>> selected;

	friend bool operator==(const DialogRead&, const DialogRead&) = default;
};

struct DialogConversation {
	QString id;
	QString title;
	QDateTime time;
};

class Dialog final : public QObject {
public:
	explicit Dialog(Main::Session *session);
	~Dialog();

	[[nodiscard]] const std::vector<DialogEntry> &entries() const;
	[[nodiscard]] const std::vector<DialogQueued> &queued() const;
	[[nodiscard]] const std::vector<DialogStep> &steps() const;
	[[nodiscard]] const std::vector<DialogRead> &pendingReads() const;
	[[nodiscard]] const std::vector<History*> &attachments() const;
	[[nodiscard]] const ToolLabels &labels() const;
	[[nodiscard]] std::vector<DialogConversation> conversations() const;
	[[nodiscard]] QString conversationId() const;
	[[nodiscard]] QString progress() const;
	[[nodiscard]] const Failure &failure() const;
	[[nodiscard]] bool busy() const;
	[[nodiscard]] bool answering(int index) const;
	[[nodiscard]] bool editable() const;
	[[nodiscard]] bool recap() const;
	[[nodiscard]] bool failed() const;
	[[nodiscard]] bool canContinue() const;
	[[nodiscard]] bool unanswered() const;
	[[nodiscard]] rpl::producer<> changed() const;
	[[nodiscard]] rpl::producer<> answerFinished() const;

	[[nodiscard]] QSet<QString> allowedUrls() const;
	[[nodiscard]] QString edit(int index);
	void regenerate(int index);
	[[nodiscard]] const std::vector<ActionCard> &cards() const;
	[[nodiscard]] bool waitingForActions() const;
	[[nodiscard]] bool automatic(QString change) const;
	void revokeAutomatic(QString change);
	void decide(QString id, bool accept, QString text, QDateTime at,
		std::vector<History*> chosen, bool remember);
	void arrange(QString id, QJsonArray folders);
	void undo(QString id);
	[[nodiscard]] const std::vector<FileAttachment> &pendingFiles() const;
	[[nodiscard]] std::vector<FileAttachment> activeFiles() const;
	void addFile(FileAttachment file);
	void removeFile(QString id);
	// False if the message was not taken, the text stays with the owner.
	bool send(QString text);
	void removeQueued(int index);
	// The text of the messages that had no time to go, for the input field.
	[[nodiscard]] QString takeUnsent();
	void keepUnsent(const QString &text);
	void stop();
	void retry();
	void continueRun();
	// The chosen chats stay readable until the end of the conversation,
	// null is the search in all chats. Remember makes it permanent.
	[[nodiscard]] bool publicChannels() const;
	void setPublicChannels(bool enabled);
	[[nodiscard]] bool newsAllowed() const;
	void setNewsAllowed(bool enabled);
	// Private channels of News: yes, no or not decided.
	[[nodiscard]] std::optional<bool> newsPrivate() const;
	void setNewsPrivate(std::optional<bool> value);
	[[nodiscard]] bool newsPrivateDecided() const;
	void approveNews(bool accept, bool withPrivate, bool remember);
	[[nodiscard]] bool allChats() const;
	void setAllChats(bool enabled);
	void approveSort(bool accept, bool inside);
	void approve(const std::vector<History*> &chosen,
		bool remember = false, bool alwaysPublic = false);
	void attach(History *history);
	[[nodiscard]] bool canDetach(History *history) const;
	void detach(History *history);
	void beginMissed(QString key);
	void updateMissed(const QString &key, QString text);
	bool finishMissed(const QString &key);
	bool saveDigest(QString id, QString title, QString text, const ToolLabels &labels);
	void newConversation();
	void selectConversation(QString id);
	void removeConversation(QString id);
	void clearConversations();

private:
	class Impl;
	struct State;
	[[nodiscard]] QSet<QString> activeConversations() const;
	void switchConversation(const QJsonObject &conversation);

	std::unique_ptr<State> _state;
	std::unique_ptr<Impl> _impl;

};

[[nodiscard]] Dialog *AssistantDialog(Main::Session *session);

} // namespace HqAi
