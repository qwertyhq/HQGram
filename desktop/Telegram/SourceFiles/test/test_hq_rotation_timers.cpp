#include "ayu/hq_rotation_data.h"
#include "ayu/hq_rotation_time.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QJsonDocument>

#include <cassert>

using namespace AyuRotation;

QDateTime At(const char *text, const QTimeZone &zone) {
	const auto wall = QDateTime::fromString(QString::fromLatin1(text), Qt::ISODate);
	return QDateTime(wall.date(), wall.time(), zone);
}

int main(int argc, char **argv) {
	const auto app = QCoreApplication(argc, argv);
	const auto warsaw = QTimeZone("Europe/Warsaw");
	assert(warsaw.isValid());
	assert(CalendarTime(QDate(2026, 3, 29), QTime(2, 30), warsaw, false).time() == QTime(3, 30));
	const auto autumnStart = CalendarTime(QDate(2026, 10, 25), QTime(2, 30), warsaw, false);
	const auto autumnEnd = CalendarTime(QDate(2026, 10, 25), QTime(2, 30), warsaw, true);
	assert(autumnStart.secsTo(autumnEnd) == 3600);
	auto entries = std::vector<Timing>{ { 10800, Slot{ 23 * 60, 8 * 60, 0x7f } } };
	assert(EvaluateSchedule(entries, At("2026-03-28T22:59:00", warsaw), warsaw).index == -1);
	auto due = EvaluateSchedule(entries, At("2026-03-28T23:00:00", warsaw), warsaw);
	assert(due.index == 0);
	assert(due.next == At("2026-03-29T08:00:00", warsaw).toSecsSinceEpoch());
	assert(due.next - At("2026-03-28T23:00:00", warsaw).toSecsSinceEpoch() == 8 * 3600);
	due = EvaluateSchedule(entries, At("2026-10-24T23:00:00", warsaw), warsaw);
	assert(due.index == 0);
	assert(due.next - At("2026-10-24T23:00:00", warsaw).toSecsSinceEpoch() == 10 * 3600);
	assert(EvaluateSchedule(entries, At("2026-03-30T00:01:00", warsaw), warsaw).index == 0);
	assert(EvaluateSchedule(entries, At("2026-03-30T08:00:00", warsaw), warsaw).index == -1);
	assert(EvaluateSchedule({}, At("2026-03-30T08:00:00", warsaw), warsaw).next == 0);
	entries = { { 1800, Slot{ 9 * 60, 9 * 60 + 30, 1 } } };
	due = EvaluateSchedule(entries, At("2026-03-30T09:00:00", warsaw), warsaw);
	assert(due.index == 0);
	assert(due.next == At("2026-03-30T09:30:00", warsaw).toSecsSinceEpoch());
	assert(EvaluateSchedule(entries, At("2026-03-31T09:01:00", warsaw), warsaw).index == -1);
	const auto instant = At("2026-03-30T09:01:00", warsaw);
	assert(EvaluateSchedule(entries, instant, QTimeZone("UTC")).index == -1);
	assert(EvaluateSchedule(entries, instant.addSecs(-120), warsaw).index == -1);
	entries.push_back({ 1800, Slot{ 9 * 60, 10 * 60, 1 } });
	assert(Overlaps(entries[0], entries[1]));
	due = EvaluateSchedule(entries, instant, warsaw);
	assert(due.index == 0);
	assert(EvaluateSchedule(entries, At("2026-03-30T09:30:00", warsaw), warsaw).index == 1);
	std::swap(entries[0], entries[1]);
	assert(EvaluateSchedule(entries, instant, warsaw).next == At("2026-03-30T10:00:00", warsaw).toSecsSinceEpoch());
	entries = { { 1800, Slot{ 9 * 60, 9 * 60, 1 } }, { 1800, std::nullopt } };
	assert(EvaluateSchedule(entries, At("2026-03-31T08:59:00", warsaw), warsaw).index == 0);
	assert(EvaluateSchedule(entries, At("2026-03-31T09:00:00", warsaw), warsaw).index == -1);
	assert(ValidTiming(entries[0]));
	assert(!ValidTiming({ 1799, std::nullopt }));
	assert(!ValidTiming({ 1800, Slot{ 0, 29, 1 } }));
	assert(!ValidTiming({ 1800, Slot{ 0, 30, 0 } }));
	entries = { { 1800, Slot{ 0, 0, 0x7f } } };
	const auto whole = EvaluateSchedule(entries, instant, warsaw);
	assert(whole.index == 0 && !whole.next);
	const auto spring = At("2026-03-28T15:00:00", warsaw);
	assert(NextDailyCheck(spring) - spring.toSecsSinceEpoch() == 23 * 3600);
	const auto autumn = At("2026-10-24T15:00:00", warsaw);
	assert(NextDailyCheck(autumn) - autumn.toSecsSinceEpoch() == 25 * 3600);
	const auto old = QJsonDocument::fromJson(R"({
		"bios":["one","two"],"emoji":["123","456"],"interval":21600,
		"random":true,"enabled":true,"effectiveInterval":"43200",
		"next":"100000","floodUntil":"99999","lastApplied":"90000",
		"ownBio":true,"ownEmoji":true,"originalBio":"ordinary",
		"expectedBio":"one","pendingBio":"two","bioIndex":0,
		"originalEmoji":{"document":"999","collectible":"42","until":0},
		"expectedEmoji":{"document":"123","collectible":"0","until":0},
		"pendingEmoji":{"document":"456","collectible":"0","until":0},"emojiIndex":0
	})").object();
	const auto migrated = DecodeConfig(old);
	assert(migrated.bios.size() == 2 && migrated.bios[1].value == QStringLiteral("two"));
	assert(migrated.emoji.size() == 2 && migrated.emoji[1].value == 456);
	assert(migrated.bios[0].timing.duration == 21600);
	assert(migrated.emoji[1].timing.duration == 21600);
	assert(migrated.bio.enabled && migrated.status.enabled && migrated.bio.random);
	assert(migrated.bio.mode == Mode::Circle);
	const auto state = DecodeTimer(old, QStringLiteral("bioTimer"), 21600);
	assert(state.interval == 43200 && state.next == 100000);
	assert(state.lastApplied == 90000 && state.blockedUntil == 99999);
	assert(state.multiplier == 2);
	const auto saved = EncodeConfig(migrated, old);
	assert(saved.value(QStringLiteral("pendingBio")) == old.value(QStringLiteral("pendingBio")));
	assert(saved.value(QStringLiteral("originalEmoji")) == old.value(QStringLiteral("originalEmoji")));
	assert(DecodeConfig(saved) == migrated);
	auto independent = migrated;
	independent.bio.mode = Mode::Calendar;
	independent.status.mode = Mode::Circle;
	independent.bio.enabled = false;
	independent.bios[0].timing.duration = 1800;
	independent.emoji[0].timing.duration = 43200;
	assert(DecodeConfig(EncodeConfig(independent)) == independent);
	auto newTimer = TimerState();
	newTimer.interval = 43200;
	newTimer.multiplier = 2;
	const auto timerObject = QJsonObject{ { QStringLiteral("bioTimer"), EncodeTimer(newTimer) } };
	assert(DecodeTimer(timerObject, QStringLiteral("bioTimer"), 1800).multiplier == 2);
	const auto hugeOld = QJsonObject{
		{ QStringLiteral("effectiveInterval"), QStringLiteral("999999999999999999") },
	};
	assert(DecodeTimer(hugeOld, QStringLiteral("bioTimer"), 1800).multiplier == 1024);
	auto timer = TimerState();
	timer.interval = 7 * 86400;
	assert(TimerState::RetryDelay(Mode::Circle, false) == 900);
	assert(TimerState::RetryDelay(Mode::Circle, true) == 60);
	assert(TimerState::RetryDelay(Mode::Calendar, false) == 60);
	assert(TimerState::Temporary(-1) && TimerState::Temporary(500));
	assert(!TimerState::Temporary(400) && !TimerState::Temporary(0));
	const auto was = std::vector<int>{ 5, 6, 7 };
	assert(KeptIndex(was, 1, { 5, 6, 7, 8 }) == 1);
	assert(KeptIndex(was, 1, { 6, 5, 7 }) == 0);
	assert(KeptIndex(was, 1, { 5, 7 }) == -1);
	assert(KeptIndex(was, -1, was) == -1 && KeptIndex(was, 3, was) == -1);
	timer.retrying = true;
	const auto retry = QJsonObject{ { QStringLiteral("bioTimer"), EncodeTimer(timer) } };
	assert(DecodeTimer(retry, QStringLiteral("bioTimer"), 1800).retrying);
	assert(!state.retrying);
	timer.lastApplied = 100;
	assert(timer.earliestWrite(101) == 160);
	assert(timer.earliestWrite(10000, 1000, 11000) == 10050);
	assert(timer.earliestWrite(10000, 1000, 61000) == 10000);
	timer.blockedUntil = 500;
	assert(timer.earliestWrite(101) == 500);
	timer.next = 700;
	timer.lastObserved = 110;
	timer.adjustClock(10);
	assert(timer.lastApplied == 1 && timer.blockedUntil == 400 && timer.next == 600);
	assert(timer.earliestWrite(11) == 400);
	auto otherTimer = TimerState();
	otherTimer.completed(100);
	const auto independentNext = otherTimer.next;
	timer.flood(100, 99999);
	assert(otherTimer.next == independentNext && otherTimer.multiplier == 1);
	auto flood = TimerState();
	const auto beforeWait = At("2026-03-30T09:59:00", warsaw);
	flood.blockedUntil = beforeWait.toSecsSinceEpoch() + 120;
	const auto calendar = std::vector<Timing>{
		{ 1800, Slot{ 9 * 60, 10 * 60, 1 } },
		{ 1800, Slot{ 10 * 60, 11 * 60, 1 } },
	};
	assert(EvaluateSchedule(calendar, beforeWait, warsaw).index == 0);
	assert(EvaluateSchedule(calendar, QDateTime::fromSecsSinceEpoch(flood.blockedUntil), warsaw).index == 1);
	assert(flood.multiplier == 1 && flood.interval == 10800);
	auto ownership = Ownership<QString>(QStringLiteral("ordinary"));
	assert(ownership.observe(QStringLiteral("edited"), true));
	assert(ownership.original == QStringLiteral("edited"));
	ownership.expected = QStringLiteral("scheduled");
	assert(!ownership.observe(QStringLiteral("manual"), false));
	ownership.prepare(QStringLiteral("pending"));
	assert(ownership.observe(QStringLiteral("pending"), false));
	assert(!ownership.observe(QStringLiteral("manual"), true));
}
