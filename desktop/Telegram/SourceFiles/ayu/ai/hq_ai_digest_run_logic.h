#pragma once

#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QRegularExpression>
#include <QtCore/QSet>
#include <QtCore/QStringList>

#include <algorithm>
#include <vector>

namespace HqAi {

inline constexpr auto kDigestChatLimit = 500;
inline constexpr auto kDigestMessageLimit = 1000;

// More parts in one request make the answers shallow.
inline constexpr auto kDigestPartLimit = 40;

// The place for the number that every part gets right before the request.
inline constexpr auto kDigestPartNumber = 12;

// With more channels than this an unimportant one gets a single line.
inline constexpr auto kDigestChannelLimit = 30;

[[nodiscard]] inline qint64 DigestLastSecond(const QJsonObject &config, qint64 now) {
	const auto attempt = qint64(config["attempt"].toDouble());
	return !config["_once"].toBool() && attempt > 0 ? attempt - 1 : now;
}

[[nodiscard]] inline qint64 DigestSince(qint64 last, qint64 now) {
	return last > 0 ? std::min(last, now) : now - 86400;
}

[[nodiscard]] inline bool DigestSourceAllowed(
		bool allowed, bool member, bool future, bool approved) {
	return allowed && member && (future || approved);
}

struct DigestCandidate {
	QString id;
	qint64 time = 0;
	bool waiting = false;
	bool permitted = false;
};

struct DigestChoice {
	QStringList chats;
	int noNew = 0;
	int omitted = 0;
};

[[nodiscard]] inline DigestChoice SelectDigestChats(
		std::vector<DigestCandidate> candidates,
		qint64 since) {
	std::stable_sort(candidates.begin(), candidates.end(), [](const auto &a, const auto &b) {
		return a.waiting != b.waiting ? a.waiting : a.time > b.time;
	});
	auto result = DigestChoice();
	auto seen = QSet<QString>();
	for (const auto &candidate : candidates) {
		if (!candidate.permitted || candidate.id.isEmpty() || seen.contains(candidate.id)) {
			continue;
		}
		seen.insert(candidate.id);
		if (candidate.time <= since) {
			++result.noNew;
		} else if (result.chats.size() < kDigestChatLimit) {
			result.chats.push_back(candidate.id);
		} else {
			++result.omitted;
		}
	}
	return result;
}

[[nodiscard]] inline qsizetype DigestJsonSize(const QJsonArray &value) {
	return QString::fromUtf8(QJsonDocument(value).toJson(QJsonDocument::Compact)).size();
}

struct DigestPacked {
	std::vector<QJsonArray> batches;
	int omittedMessages = 0;
	int omittedChats = 0;
};

[[nodiscard]] inline DigestPacked PackDigestChats(QJsonArray chats, qsizetype maximum) {
	auto result = DigestPacked();
	auto batch = QJsonArray();
	auto batchSize = qsizetype(2);
	const auto append = [&](const QJsonObject &chat, qsizetype size) {
		if (!batch.empty() && (batch.size() >= kDigestPartLimit
			|| batchSize + size - 1 > maximum)) {
			result.batches.push_back(std::move(batch));
			batch = {};
			batchSize = 2;
		}
		batchSize += size - (batch.empty() ? 2 : 1);
		batch.append(chat);
	};
	for (const auto &value : chats) {
		auto chat = value.toObject();
		const auto messages = chat["messages"].toArray();
		chat["messages"] = QJsonArray();
		const auto baseSize = DigestJsonSize({chat});
		auto size = baseSize;
		auto part = QJsonArray();
		auto included = false;
		for (const auto &message : messages) {
			const auto addition = DigestJsonSize({message}) - 1;
			if (baseSize + addition - 1 > maximum) {
				++result.omittedMessages;
				continue;
			}
			if (!part.empty() && size + addition > maximum) {
				chat["messages"] = part;
				append(chat, size);
				part = {};
				size = baseSize;
			}
			size += addition - (part.empty() ? 1 : 0);
			part.append(message);
			included = true;
		}
		if (!part.empty()) {
			chat["messages"] = part;
			append(chat, size);
		}
		if (!included) ++result.omittedChats;
	}
	if (!batch.empty()) result.batches.push_back(std::move(batch));
	return result;
}

[[nodiscard]] inline std::vector<QJsonArray> SplitDigestBatch(const QJsonArray &batch) {
	auto count = qsizetype(0);
	for (const auto &value : batch) count += value.toObject()["messages"].toArray().size();
	if (count <= 1) return {};
	auto halves = std::vector<QJsonArray>(2);
	auto remaining = count / 2;
	for (const auto &value : batch) {
		const auto chat = value.toObject();
		auto first = QJsonArray();
		auto second = QJsonArray();
		for (const auto &message : chat["messages"].toArray()) {
			if (remaining > 0) {
				first.append(message);
				--remaining;
			} else {
				second.append(message);
			}
		}
		for (auto half = 0; half != 2; ++half) {
			const auto &messages = half ? second : first;
			if (messages.empty()) continue;
			auto part = chat;
			part["messages"] = messages;
			halves[half].append(part);
		}
	}
	return halves;
}

// Every part is answered on its own, one chat may have many of them.
[[nodiscard]] inline QJsonArray NumberDigestParts(const QJsonArray &sources) {
	auto result = QJsonArray();
	for (const auto &value : sources) {
		auto row = value.toObject();
		row["part"] = int(result.size()) + 1;
		result.append(row);
	}
	return result;
}

struct DigestText {
	QString text;
	bool cited = false;
};

struct DigestPart {
	QString topic;
	QString text;
	bool important = false;
};

struct DigestChannel {
	QString link;
	QString notice;
	std::vector<DigestPart> parts;

	[[nodiscard]] bool important() const {
		return std::any_of(parts.begin(), parts.end(), [](const auto &part) {
			return part.important;
		});
	}
};

[[nodiscard]] inline QStringList DigestLines(const QString &text) {
	static const auto marker = QRegularExpression(
		QString::fromUtf8("^(?:[-*•]\\s+|[0-9]+[.)]\\s+)"));
	auto result = QStringList();
	for (const auto &part : text.split('\n')) {
		const auto line = part.trimmed().remove(marker).trimmed();
		if (!line.isEmpty()) {
			result.push_back(line);
		}
	}
	return result;
}

// Important parts first, then the newest. Every part gives a line before
// one of them gives its second.
[[nodiscard]] inline QStringList DigestChannelLines(
		const DigestChannel &channel,
		bool brief) {
	auto parts = std::vector<DigestPart>(
		channel.parts.rbegin(),
		channel.parts.rend());
	std::stable_partition(parts.begin(), parts.end(), [](const auto &part) {
		return part.important;
	});
	auto lines = std::vector<QStringList>();
	for (const auto &part : parts) {
		lines.push_back(DigestLines(part.text));
	}
	const auto limit = (brief && !channel.important()) ? 1 : 3;
	auto result = QStringList();
	for (auto i = 0; i != limit; ++i) {
		for (const auto &part : lines) {
			if (i < part.size() && result.size() < limit) {
				result.push_back(part[i]);
			}
		}
	}
	if (!channel.notice.isEmpty()) {
		result.push_back(channel.notice);
	}
	return result;
}

// One entry for each channel, its lines stay inside of the entry.
[[nodiscard]] inline QString DigestChannelsText(
		std::vector<DigestChannel> channels) {
	std::stable_partition(channels.begin(), channels.end(), [](const auto &one) {
		return one.important();
	});
	const auto brief = (int(channels.size()) > kDigestChannelLimit);
	auto result = QStringList();
	for (const auto &channel : channels) {
		result.push_back("- " + channel.link + QString::fromUtf8(" · ")
			+ DigestChannelLines(channel, brief).join("  \n  "));
	}
	return result.join('\n');
}

// References to messages and chats outside of the part are removed.
[[nodiscard]] inline DigestText CleanDigestText(
		const QString &text,
		const QSet<int> &numbers,
		const QSet<QString> &chats) {
	static const auto expression = QRegularExpression(
		"\\s*\\[([0-9]+(?:\\s*[,;]\\s*[0-9]+)*)\\]|\\{\\{(\\w*)\\}\\}");
	static const auto separator = QRegularExpression("[,;]");
	auto result = DigestText();
	auto from = qsizetype(0);
	auto matches = expression.globalMatch(text);
	while (matches.hasNext()) {
		const auto match = matches.next();
		result.text += QStringView(text).mid(from, match.capturedStart() - from);
		from = match.capturedEnd();
		if (match.hasCaptured(2)) {
			if (chats.contains(match.captured(2))) {
				result.text += match.captured();
			}
			continue;
		}
		for (const auto &part : match.captured(1).split(separator)) {
			const auto number = part.trimmed().toInt();
			if (numbers.contains(number)) {
				result.text += QString(" [%1]").arg(number);
				result.cited = true;
			}
		}
	}
	result.text += QStringView(text).mid(from);
	result.text = result.text.trimmed();
	return result;
}

[[nodiscard]] inline QJsonObject DigestReplyObject(const QString &text) {
	const auto from = text.indexOf('{');
	const auto till = text.lastIndexOf('}');
	return (from < 0 || till < from)
		? QJsonObject()
		: QJsonDocument::fromJson(
			text.mid(from, till - from + 1).toUtf8()).object();
}

// Good parts are kept even if the rest of the answer is spoiled. A part
// without references to messages is accepted only from the second attempt.
// Nobody waits for an answer in a channel.
[[nodiscard]] inline QJsonArray ParseDigestRows(
		const QString &text,
		const QJsonArray &sources,
		bool strict = true) {
	auto result = QJsonArray();
	auto seen = QSet<int>();
	for (const auto &value : DigestReplyObject(text)["parts"].toArray()) {
		const auto row = value.toObject();
		const auto part = row["part"].toInt();
		if (part < 1 || part > sources.size() || seen.contains(part)) {
			continue;
		}
		const auto source = sources[part - 1].toObject();
		const auto chats = QSet<QString>{ source["chat"].toString() };
		auto numbers = QSet<int>();
		for (const auto &message : source["messages"].toArray()) {
			numbers.insert(message.toObject()["number"].toInt());
		}
		const auto summary = CleanDigestText(
			row["summary"].toString(), numbers, chats);
		const auto waiting = source["channel"].toBool()
			? DigestText()
			: CleanDigestText(row["waiting"].toString(), numbers, chats);
		if (summary.text.isEmpty()
			|| summary.text.size() > 4000
			|| waiting.text.size() > 2000
			|| (strict && !summary.cited)
			|| (strict && !waiting.text.isEmpty() && !waiting.cited)) {
			continue;
		}
		seen.insert(part);
		result.append(QJsonObject{
			{ "part", part },
			{ "summary", summary.text },
			{ "waiting", waiting.text },
			{ "important", row["important"].toBool() },
		});
	}
	return result;
}

// The title is written by other people and stands next to the links.
[[nodiscard]] inline QString DigestTopicTitle(QString title) {
	static const auto special = QRegularExpression("[\\[\\]{}*_`#<>|~\\\\\\s]+");
	return title.replace(special, " ").trimmed();
}

} // namespace HqAi
