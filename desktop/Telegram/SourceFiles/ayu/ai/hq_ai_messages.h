#pragma once

#include <QtCore/QDateTime>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QString>

#include <algorithm>
#include <cstdint>
#include <functional>
#include <memory>
#include <utility>
#include <vector>

class QObject;
class History;
class HistoryItem;
namespace Main { class Session; }

namespace HqAi {

inline constexpr auto kChatLimit = 30;

[[nodiscard]] inline QString MessageCount(int count, bool russian) {
	const auto last = count % 10;
	const auto teens = (count % 100 >= 11 && count % 100 <= 14);
	return QString::number(count) + QString::fromUtf16(!russian
		? (count == 1 ? u" message" : u" messages")
		: (!teens && last == 1) ? u" сообщение"
		: (!teens && last >= 2 && last <= 4) ? u" сообщения"
		: u" сообщений");
}

[[nodiscard]] inline QString Consent(int count, int chats, bool russian,
		QString recipient = QString::fromLatin1("ChatGPT")) {
	auto result = russian ? QStringLiteral("Отправить ") : QStringLiteral("Send ");
	result += MessageCount(count, russian);
	if (chats) {
		result += russian ? QStringLiteral(" из ") : QStringLiteral(" from ");
		result += QString::number(chats);
		result += QString::fromUtf16(russian
			? (chats == 1 ? u" чата" : u" чатов")
			: (chats == 1 ? u" chat" : u" chats"));
	}
	return result + QString::fromUtf16(russian
		? u" в %1? Уйдут имена и текст."
		: u" to %1? Names and text will be shared.").arg(recipient);
}

inline void RememberQuestion(
		QJsonArray &previous,
		const QString &question,
		const QString &answer) {
	if (previous.size() == 3) {
		previous.removeFirst();
	}
	previous.append(QJsonObject{ { QStringLiteral("question"), question },
		{ QStringLiteral("answer"), answer } });
}

[[nodiscard]] inline QJsonArray AssistantInput(
		const QJsonObject &data,
		const QByteArray &photo) {
	const auto payload = QString::fromUtf8(
		QJsonDocument(data).toJson(QJsonDocument::Compact));
	auto content = QJsonValue(payload);
	if (!photo.isEmpty()) {
		content = QJsonArray{
			QJsonObject{
				{ QStringLiteral("type"), QStringLiteral("input_text") },
				{ QStringLiteral("text"), payload },
			},
			QJsonObject{
				{ QStringLiteral("type"), QStringLiteral("input_image") },
				{ QStringLiteral("image_url"), QStringLiteral("data:image/jpeg;base64,")
					+ QString::fromLatin1(photo.toBase64()) },
			},
		};
	}
	return QJsonArray{ QJsonObject{
		{ QStringLiteral("role"), QStringLiteral("user") },
		{ QStringLiteral("content"), content },
	} };
}

enum class MessageRange {
	Digest,
	Unread,
	Last100,
	Today,
	Week,
	Last30,
	Scam,
};

struct MessagePolicy {
	bool locked = false;
	bool lockUnavailable = false;
	bool authChat = false;
	bool peerCopyRestricted = false;
	bool messageCopyRestricted = false;
	bool archivedDeleted = false;
	bool oldRevision = false;
	bool disappearing = false;
	bool paidMedia = false;
	bool service = false;
	bool foreignChat = false;
};

[[nodiscard]] inline bool Allowed(const MessagePolicy &policy) {
	return !policy.locked
		&& !policy.lockUnavailable
		&& !policy.authChat
		&& !policy.peerCopyRestricted
		&& !policy.messageCopyRestricted
		&& !policy.archivedDeleted
		&& !policy.oldRevision
		&& !policy.disappearing
		&& !policy.paidMedia
		&& !policy.service
		&& !policy.foreignChat;
}

// Nothing but the ban on copying keeps the assistant away. A chat under
// a password does not get here: even a number would give it away.
[[nodiscard]] inline bool OnlyCopyForbidden(MessagePolicy policy) {
	return std::exchange(policy.peerCopyRestricted, false) && Allowed(policy);
}

struct Message {
	std::int64_t id = 0;
	QString author;
	QString time;
	QString text;
	int chat = 0;
	bool mine = false;
	QJsonArray links;
	std::vector<History*> channels;
	QString newsOrigin;

	void addLink(const QString &source, int offset, int length, const QString &url) {
		if (offset < 0 || length <= 0 || offset > source.size() - length
			|| url.isEmpty()) {
			return;
		}
		links.append(QJsonObject{
			{ QStringLiteral("text"), source.mid(offset, length) },
			{ QStringLiteral("url"), url },
		});
	}

	[[nodiscard]] qsizetype size() const {
		auto result = author.size() + time.size() + text.size();
		for (const auto &link : links) {
			const auto fields = link.toObject();
			result += fields.value(QStringLiteral("url")).toString().size()
				+ fields.value(QStringLiteral("text")).toString().size();
		}
		return result;
	}
};

struct MessageSelection {
	std::vector<Message> messages;
	bool droppedOlder = false;
	QString error;
	std::vector<History*> chats;
	std::vector<QString> topics;
	int omitted = 0;
	bool unavailable = false;
	bool overview = false; // Everything read from News, the choice comes later.
	QString since;

	[[nodiscard]] bool hasStyleExamples() const {
		auto count = 0;
		for (const auto &message : messages) {
			if (message.mine && ++count == 3) {
				return true;
			}
		}
		return false;
	}

	[[nodiscard]] bool matches(int number, int chat) const {
		return number > 0 && number <= int(messages.size())
			&& messages[number - 1].chat == chat;
	}

	[[nodiscard]] QJsonArray json() const {
		auto result = QJsonArray();
		auto number = 0;
		for (const auto &message : messages) {
			auto entry = QJsonObject{
				{ QString::fromLatin1("number"), ++number },
				{ QString::fromLatin1("name"), message.author },
				{ QString::fromLatin1("time"), message.time },
				{ QString::fromLatin1("text"), message.text },
			};
			if (!message.links.empty()) {
				entry.insert(QStringLiteral("links"), message.links);
			}
			if (message.chat) {
				entry.insert(QStringLiteral("chat"), message.chat);
			}
			result.push_back(entry);
		}
		return result;
	}
};

[[nodiscard]] inline MessageSelection SelectMessages(
		std::vector<Message> messages,
		int characters, int chats = 0) {
	if (chats < 0 || chats > kChatLimit) {
		return {};
	}
	const auto limit = chats ? 100 : 3000;
	const auto budget = chats ? characters / chats : characters;
	auto total = qsizetype(0);
	for (const auto &message : messages) {
		total += message.size();
	}
	auto first = messages.begin();
	while (first != messages.end()
		&& ((messages.end() - first > limit)
			|| (total > budget))) {
		total -= first->size();
		++first;
	}
	const auto dropped = (first != messages.begin());
	messages.erase(messages.begin(), first);
	return { std::move(messages), dropped, {} };
}

[[nodiscard]] QString ChatTitle(History *history, bool russian);
[[nodiscard]] MessageSelection Explanation(HistoryItem *item, bool russian);
[[nodiscard]] bool Allowed(History *history);
[[nodiscard]] bool OnlyCopyForbidden(History *history);
[[nodiscard]] bool Allowed(HistoryItem *item);
[[nodiscard]] bool HasUnread(History *history, std::int64_t rootId);
[[nodiscard]] bool StillAllowed(
	History *history,
	const MessageSelection &selection);

struct MessageReadOptions {
	QDateTime from;
	QDateTime to;
	std::int64_t before = 0;
	int limit = 200;
	bool unreadOnly = false;
	bool waitForFlood = false;
	std::int64_t rootId = 0;

	[[nodiscard]] int countLimit() const {
		return std::clamp(limit, 1, 3000);
	}
};

struct DigestTopic {
	std::int64_t rootId = 0;
	QString title;
	int unread = 0;
};

// Without unreadOnly only the topics with messages after since are listed.
[[nodiscard]] std::vector<DigestTopic> DigestTopics(
	History *history, bool unreadOnly, std::int64_t since);
void LoadDigestTopics(QObject *context, History *history, bool unreadOnly, std::int64_t since,
	std::function<void(std::vector<DigestTopic>)> done);

struct MessageSearchOptions {
	QString query;
	QDateTime from;
	QDateTime to;
	int limit = 50;
	bool mineOnly = false;
};

class MessageLoader final {
public:
	explicit MessageLoader(Main::Session *session);
	~MessageLoader();

	void load(
		History *history,
		std::int64_t rootId,
		MessageRange range,
		bool russian,
		std::function<void(MessageSelection)> done,
		std::int64_t target = 0);
	void read(
		History *history,
		MessageReadOptions options,
		bool russian,
		std::function<void(MessageSelection)> done);
	void search(
		History *history,
		MessageSearchOptions options,
		bool russian,
		std::function<void(MessageSelection)> done);
	void cancel();

private:
	class Impl;
	std::unique_ptr<Impl> _impl;

};

} // namespace HqAi
