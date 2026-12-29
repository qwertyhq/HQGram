#pragma once

#include "ayu/hq_rotation_policy.h"

#include <QtCore/QDateTime>
#include <QtCore/QTimeZone>

namespace AyuRotation {

[[nodiscard]] inline qint64 NextDailyCheck(const QDateTime &now) {
	return now.addDays(1).toSecsSinceEpoch();
}

struct ScheduledValue {
	int index = -1;
	qint64 next = 0;
	int nextIndex = -1;
};

[[nodiscard]] inline QDateTime CalendarTime(
		QDate date,
		QTime time,
		const QTimeZone &zone,
		bool end) {
	const auto utc = QTimeZone("UTC");
	const auto wall = QDateTime(date, time, utc);
	const auto seconds = wall.toSecsSinceEpoch();
	auto exact = std::optional<qint64>();
	auto after = std::optional<std::pair<qint64, qint64>>();
	for (const auto day : { -2, 0, 2 }) {
		const auto candidate = seconds - zone.offsetFromUtc(wall.addDays(day));
		const auto local = QDateTime::fromSecsSinceEpoch(candidate, zone);
		const auto projected = QDateTime(local.date(), local.time(), utc).toSecsSinceEpoch();
		if (projected == seconds) {
			if (!exact || (end ? candidate > *exact : candidate < *exact)) {
				exact = candidate;
			}
		} else if (projected > seconds && (!after || projected < after->first)) {
			after = { projected, candidate };
		}
	}
	return exact ? QDateTime::fromSecsSinceEpoch(*exact, zone)
		: after ? QDateTime::fromSecsSinceEpoch(after->second, zone)
		: QDateTime();
}

[[nodiscard]] inline ScheduledValue EvaluateSchedule(
		const std::vector<Timing> &entries,
		QDateTime now,
		const QTimeZone &zone) {
	struct Interval {
		qint64 start = 0;
		qint64 end = 0;
		int index = -1;
	};
	auto intervals = std::vector<Interval>();
	auto boundaries = std::vector<qint64>();
	const auto date = now.toTimeZone(zone).date();
	const auto seconds = now.toSecsSinceEpoch();
	for (auto day = -1; day <= 8; ++day) {
		const auto current = date.addDays(day);
		for (auto i = 0; i != int(entries.size()); ++i) {
			if (!entries[i].slot || !ValidTiming(entries[i])) {
				continue;
			}
			const auto &slot = *entries[i].slot;
			if (!(slot.days & (1 << (current.dayOfWeek() - 1)))) {
				continue;
			}
			const auto from = CalendarTime(
				current,
				QTime(slot.start / 60, slot.start % 60),
				zone,
				false);
			const auto till = CalendarTime(
				current.addDays(slot.end <= slot.start ? 1 : 0),
				QTime(slot.end / 60, slot.end % 60),
				zone,
				true);
			if (!from.isValid() || !till.isValid() || till <= from) {
				continue;
			}
			intervals.push_back({ from.toSecsSinceEpoch(), till.toSecsSinceEpoch(), i });
			if (from.toSecsSinceEpoch() > seconds) {
				boundaries.push_back(from.toSecsSinceEpoch());
			}
			if (till.date() <= date.addDays(8) && till.toSecsSinceEpoch() > seconds) {
				boundaries.push_back(till.toSecsSinceEpoch());
			}
		}
	}
	const auto at = [&](qint64 value) {
		auto result = -1;
		for (const auto &interval : intervals) {
			if (interval.start <= value && value < interval.end
				&& (result < 0 || interval.index < result)) {
				result = interval.index;
			}
		}
		return result;
	};
	auto result = ScheduledValue{ at(seconds) };
	std::sort(boundaries.begin(), boundaries.end());
	for (const auto boundary : boundaries) {
		const auto next = at(boundary);
		if (next != result.index) {
			result.next = boundary;
			result.nextIndex = next;
			break;
		}
	}
	return result;
}

} // namespace AyuRotation
