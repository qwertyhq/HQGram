#pragma once

#include "ayu/ai/hq_ai_messages.h"

#include <QtCore/QDateTime>
#include <QtCore/QStringList>

#include <map>

namespace HqAi {

// Titles and names go without contacts, messages as they were written.
[[nodiscard]] QString ToolText(QString text);
[[nodiscard]] QString ToolMessageText(QString text);
[[nodiscard]] QString ToolPreviewText(QString text);
[[nodiscard]] bool PublicChannel(History *history);
[[nodiscard]] std::vector<History*> FolderChats(Main::Session *session, int folderId);
[[nodiscard]] bool ScheduledAllowed(HistoryItem *item);
[[nodiscard]] std::vector<int> ScheduledNumbers(const QJsonObject &arguments);
[[nodiscard]] std::function<void()> ReadScheduled(
	Main::Session *session,
	History *history,
	bool russian,
	std::function<void(MessageSelection)> done);

struct ToolArguments {
	QString error;
	QString query;
	QString chat;
	QString folder;
	QString lookingFor;
	QStringList kinds;
	QStringList chats;
	QDateTime from;
	QDateTime to;
	int limit = 0;
	int before = 0;
	int skip = 0;
	bool unreadOnly = false;
	bool mineOnly = false;
	bool lookInside = false;
	QString feed;
	History *beforeChannel = nullptr;
	std::int64_t beforePost = 0;
	bool publicOnly = false;
	bool overview = false;
};

[[nodiscard]] ToolArguments ParseToolArguments(
	const QString &name,
	const QJsonObject &arguments);

[[nodiscard]] std::vector<History*> SortCandidates(
	Main::Session *session,
	const ToolArguments &arguments);
[[nodiscard]] QJsonObject SortMetadata(Main::Session *session, History *history);

struct ToolLabels {
	std::vector<History*> chats;
	std::vector<std::pair<History*, std::int64_t>> messages;
	std::map<int, std::pair<History*, std::int64_t>> scheduled;

	[[nodiscard]] QString chatLabel(History *history);
	[[nodiscard]] History *history(const QString &label) const;
	[[nodiscard]] int messageNumber(History *history, std::int64_t id);
	[[nodiscard]] std::int64_t message(History *history, int number) const;
	[[nodiscard]] int scheduledNumber(History *history, std::int64_t id);
	[[nodiscard]] std::pair<History*, std::int64_t> scheduledMessage(int number) const;
};

struct ToolResult {
	QString output;
	MessageSelection selection;
	std::vector<History*> chats;
};

[[nodiscard]] bool PublicNewsChannel(History *history);
[[nodiscard]] bool UnjoinedChannel(History *history);
[[nodiscard]] ToolResult NewsResult(Main::Session *session, ToolLabels &labels,
	MessageSelection selection, int maximum, const std::function<bool(History*)> &permit);

class ToolReader final {
public:
	explicit ToolReader(Main::Session *session, bool russian);
	~ToolReader();
	void execute(
		QString name,
		QJsonObject arguments,
		ToolLabels &labels,
		std::function<void(ToolResult)> done);
	void cancel();

	// The longest list of chats or previews in one result, in characters.
	void setOverviewLimit(int limit);

private:
	class Impl;
	std::unique_ptr<Impl> _impl;

};

} // namespace HqAi
