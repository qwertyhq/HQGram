#pragma once

#include "ayu/ai/hq_ai_messages.h"

#include <QtCore/QString>
#include <QtCore/QStringList>

#include <algorithm>
#include <array>
#include <numeric>
#include <optional>
#include <vector>

namespace HqAi {

enum class MissedKind { People, Groups, Channels, Bots };

inline MissedKind MissedGroup(bool user, bool bot, bool broadcast) {
	return bot ? MissedKind::Bots : user ? MissedKind::People
		: broadcast ? MissedKind::Channels : MissedKind::Groups;
}

// How many chats there are of each kind.
using MissedCounts = std::array<int, 4>;

// No kind means all the chats.
struct MissedTab {
	std::optional<MissedKind> kind;
	int count = 0;

	friend inline bool operator==(
		const MissedTab &,
		const MissedTab &) = default;
};

[[nodiscard]] inline int MissedChats(
		const MissedCounts &counts,
		std::optional<MissedKind> kind) {
	return kind
		? counts[int(*kind)]
		: std::accumulate(counts.begin(), counts.end(), 0);
}

[[nodiscard]] inline std::vector<MissedTab> MissedTabs(
		const MissedCounts &counts) {
	auto result = std::vector<MissedTab>();
	if (const auto all = MissedChats(counts, std::nullopt)) {
		result.push_back({ .count = all });
	}
	for (auto i = 0; i != int(counts.size()); ++i) {
		if (counts[i]) {
			result.push_back({ MissedKind(i), counts[i] });
		}
	}
	return result;
}

// Only a number: the names stay with the person.
[[nodiscard]] inline QString MissedForbidden(int count, bool russian) {
	return !count
		? QString()
		: (russian
			? QStringLiteral("Не показаны из-за запрета копирования: %1")
			: QStringLiteral("Not shown because copying is forbidden: %1")
		).arg(count);
}

struct MissedUnread {
	int topics = 0;
	int messages = 0;
	bool counting = false;

	friend inline bool operator==(
		const MissedUnread &,
		const MissedUnread &) = default;
};

[[nodiscard]] inline QString MissedCount(
		int count,
		bool russian,
		const char16_t *one,
		const char16_t *few,
		const char16_t *many,
		const char16_t *single,
		const char16_t *plural) {
	const auto last = count % 10;
	const auto teens = (count % 100 >= 11 && count % 100 <= 14);
	return QString::number(count) + QString::fromUtf16(!russian
		? (count == 1 ? single : plural)
		: (!teens && last == 1) ? one
		: (!teens && last >= 2 && last <= 4) ? few
		: many);
}

// The second line of a chat: a group with topics tells how many of them wait.
[[nodiscard]] inline QString MissedStatus(
		const MissedUnread &unread,
		bool russian) {
	if (unread.counting && !unread.messages) {
		return russian
			? QStringLiteral("Считаю сообщения…")
			: QStringLiteral("Counting messages…");
	} else if (!unread.messages) {
		return russian
			? QStringLiteral("Есть новые сообщения")
			: QStringLiteral("There are new messages");
	}
	const auto messages = MessageCount(unread.messages, russian);
	return !unread.topics
		? messages
		: (MissedCount(unread.topics, russian,
			u" тема", u" темы", u" тем", u" topic", u" topics")
			+ QString::fromUtf16(u" · ")
			+ messages);
}

[[nodiscard]] inline QString MissedTotal(
		int chats,
		int messages,
		bool russian) {
	if (!chats) {
		return russian
			? QStringLiteral("В группах с темами читаются все темы.")
			: QStringLiteral("All topics are read in groups with topics.");
	}
	auto result = (russian
		? QStringLiteral("Выбрано: ")
		: QStringLiteral("Selected: "))
		+ MissedCount(chats, russian,
			u" чат", u" чата", u" чатов", u" chat", u" chats");
	if (messages) {
		result += QString::fromUtf16(u" · ") + MessageCount(messages, russian);
	}
	return result;
}

// The same rule as in the search of the native lists: every word of the
// query starts some word of the name.
template <typename Names>
[[nodiscard]] bool MissedMatches(const QStringList &query, const Names &names) {
	return std::all_of(query.begin(), query.end(), [&](const QString &word) {
		return std::any_of(names.begin(), names.end(), [&](const QString &name) {
			return name.startsWith(word);
		});
	});
}

} // namespace HqAi
