#include "ayu/ai/hq_ai_reminder.h"

#include <cassert>
#include <iostream>

int main() {
	const auto now = QDateTime(QDate(2026, 12, 29), QTime(13, 0));
	const auto fallback = QDateTime(QDate(2026, 12, 30), QTime(9, 0));
	using namespace HqAi;
	assert(TaskText(QStringLiteral("• Buy [1] {{2026-12-31T15:00}}"))
		== QStringLiteral("• Buy [1]"));
	assert(TaskText(QStringLiteral("• Buy {{2026-12")) == QStringLiteral("• Buy"));
	assert(TaskText(QStringLiteral("• Buy {{garbage}}\n• Book [2]"))
		== QStringLiteral("• Buy\n• Book [2]"));
	const auto exact = ReminderItems(QStringLiteral("Tasks\n• Book [1, 2]. {{2026-12-31T15:00}}\nNot a bullet"), now);
	assert(exact.size() == 1);
	assert(exact.front().text == QStringLiteral("Book."));
	assert(exact.front().time == QDateTime(QDate(2026, 12, 31), QTime(15, 0)));
	for (const auto &mark : {"{{2026-12-28T15:00}}", "{{bad}}", "{{2026-02-30T15:00}}",
		"{{2026-12-31T15:00}}{{2027-01-01T10:00}}", "{{2026-12-31T15:00}} words", ""}) {
		const auto items = ReminderItems(QStringLiteral("- Book [1][2] ") + QString::fromLatin1(mark), now);
		assert(items.size() == 1);
		assert(items.front().time == fallback);
		assert(!items.front().text.contains(QStringLiteral("[1]")));
		assert(!items.front().text.contains(QStringLiteral("{{")));
	}
	assert(ReminderItems(QStringLiteral("Heading\nPlain prose\n• [2] {{bad}}"), now).empty());
	auto claimed = ReminderClaim();
	assert(claimed.take());
	assert(!claimed.take());
	std::cout << "AI reminder tests passed\n";
}
