#include "ayu/ai/hq_ai_missed_logic.h"

#include <cassert>
#include <set>

int main() {
	using namespace HqAi;
	assert(MissedGroup(true, false, false) == MissedKind::People);
	assert(MissedGroup(true, true, false) == MissedKind::Bots);
	assert(MissedGroup(false, false, true) == MissedKind::Channels);
	assert(MissedGroup(false, false, false) == MissedKind::Groups);

	const auto status = [](int topics, int messages, bool russian = true) {
		return MissedStatus({ .topics = topics, .messages = messages }, russian);
	};
	assert(status(0, 24) == QStringLiteral("24 сообщения"));
	assert(status(8, 1461) == QStringLiteral("8 тем · 1461 сообщение"));
	assert(status(1, 5) == QStringLiteral("1 тема · 5 сообщений"));
	assert(status(22, 11) == QStringLiteral("22 темы · 11 сообщений"));
	assert(status(112, 2) == QStringLiteral("112 тем · 2 сообщения"));
	assert(status(1, 1, false) == QStringLiteral("1 topic · 1 message"));
	assert(status(3, 2, false) == QStringLiteral("3 topics · 2 messages"));
	assert(status(0, 0) == QStringLiteral("Есть новые сообщения"));
	assert(MissedStatus({ .counting = true }, true)
		== QStringLiteral("Считаю сообщения…"));
	assert(MissedStatus({ .topics = 2, .messages = 7, .counting = true }, true)
		== QStringLiteral("2 темы · 7 сообщений"));

	assert(MissedTotal(0, 0, true)
		== QStringLiteral("В группах с темами читаются все темы."));
	assert(MissedTotal(120, 20000, true) == QStringLiteral(
		"Выбрано: 120 чатов · 20000 сообщений"));
	assert(MissedTotal(1, 0, true) == QStringLiteral(
		"Выбрано: 1 чат"));
	assert(MissedTotal(2, 1, false) == QStringLiteral(
		"Selected: 2 chats · 1 message"));

	using Kind = MissedKind;
	const auto counts = MissedCounts{ 3, 0, 12, 1 };
	assert(MissedTabs(counts) == (std::vector<MissedTab>{
		{ std::nullopt, 16 },
		{ Kind::People, 3 },
		{ Kind::Channels, 12 },
		{ Kind::Bots, 1 },
	}));
	assert(MissedTabs({}).empty());
	assert(MissedTabs({ 0, 0, 5, 0 }).size() == 2);
	assert(MissedChats(counts, Kind::Groups) == 0);
	// The number belongs to the open tab: people and bots have none.
	const auto closed = MissedCounts{ 0, 2, 7, 0 };
	assert(MissedForbidden(MissedChats(closed, std::nullopt), true)
		== QStringLiteral("Не показаны из-за запрета копирования: 9"));
	assert(MissedForbidden(MissedChats(closed, Kind::Channels), false)
		== QStringLiteral("Not shown because copying is forbidden: 7"));
	assert(MissedForbidden(MissedChats(closed, Kind::People), true).isEmpty());

	const auto names = std::set<QString>{
		QStringLiteral("рабочая"),
		QStringLiteral("группа"),
	};
	assert(MissedMatches({}, names));
	assert(MissedMatches({ QStringLiteral("раб") }, names));
	assert(MissedMatches(
		{ QStringLiteral("гру"), QStringLiteral("рабочая") },
		names));
	assert(!MissedMatches({ QStringLiteral("бочая") }, names));
	assert(!MissedMatches(
		{ QStringLiteral("раб"), QStringLiteral("чат") },
		names));
}
