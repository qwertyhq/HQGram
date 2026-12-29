#pragma once

#include <algorithm>
#include <array>
#include <cstdint>
#include <limits>
#include <optional>
#include <utility>
#include <vector>

namespace AyuRotation {

inline constexpr auto kIntervals = std::array{
	1800, 3600, 10800, 21600, 43200, 86400,
};

[[nodiscard]] inline bool ValidInterval(int seconds) {
	return seconds >= 1800 && seconds <= 7 * 86400 && !(seconds % 60);
}

enum class Mode {
	Circle,
	Calendar,
};

struct Slot {
	int start = 0;
	int end = 0;
	int days = 0x7f;

	friend bool operator==(const Slot &, const Slot &) = default;
};

struct Timing {
	int duration = 10800;
	std::optional<Slot> slot;

	friend bool operator==(const Timing &, const Timing &) = default;
};

[[nodiscard]] inline bool ValidTiming(const Timing &timing) {
	if (!ValidInterval(timing.duration)) {
		return false;
	} else if (!timing.slot) {
		return true;
	}
	const auto &slot = *timing.slot;
	const auto length = (slot.end - slot.start + 1440) % 1440;
	return slot.start >= 0 && slot.start < 1440
		&& slot.end >= 0 && slot.end < 1440
		&& slot.days > 0 && slot.days <= 0x7f
		&& (!length || length >= 30);
}

[[nodiscard]] inline bool Overlaps(const Timing &a, const Timing &b) {
	if (!a.slot || !b.slot) {
		return false;
	}
	for (auto day = 0; day != 7; ++day) {
		if (!(a.slot->days & (1 << day))) {
			continue;
		}
		const auto start = day * 1440 + a.slot->start;
		const auto end = start + (a.slot->end > a.slot->start
			? a.slot->end - a.slot->start
			: a.slot->end - a.slot->start + 1440);
		for (auto other = -1; other <= 7; ++other) {
			if (!(b.slot->days & (1 << ((other + 7) % 7)))) {
				continue;
			}
			const auto otherStart = other * 1440 + b.slot->start;
			const auto otherEnd = otherStart + (b.slot->end > b.slot->start
				? b.slot->end - b.slot->start
				: b.slot->end - b.slot->start + 1440);
			if (start < otherEnd && otherStart < end) {
				return true;
			}
		}
	}
	return false;
}

[[nodiscard]] inline int NextIndex(
		int count,
		int previous,
		bool random,
		std::uint64_t entropy) {
	if (count <= 0) {
		return -1;
	} else if (!random || count == 1) {
		return (previous < 0 || previous >= count)
			? 0
			: (previous + 1) % count;
	} else if (previous < 0 || previous >= count) {
		return int(entropy % count);
	}
	const auto result = int(entropy % (count - 1));
	return result + (result >= previous);
}

// The entry that is showing keeps its place when only others were edited.
template <typename Item>
[[nodiscard]] int KeptIndex(
		const std::vector<Item> &was,
		int index,
		const std::vector<Item> &now) {
	if (index < 0 || index >= int(was.size())) {
		return -1;
	} else if (index < int(now.size()) && now[index] == was[index]) {
		return index;
	}
	const auto i = std::find(now.begin(), now.end(), was[index]);
	return (i == now.end()) ? -1 : int(i - now.begin());
}

struct Schedule {
	std::int64_t interval = 10800;
	std::int64_t next = 0;

	[[nodiscard]] bool due(std::int64_t now) const {
		return now >= next;
	}

	void restarted(std::int64_t lastApplied, std::int64_t blockedUntil) {
		next = std::max(blockedUntil, lastApplied ? lastApplied + interval : 0);
	}

	void completed(std::int64_t now) {
		next = now + interval;
	}

	void flood(std::int64_t now, std::int64_t wait) {
		interval = std::min(
			interval,
			std::numeric_limits<std::int64_t>::max() / 4) * 2;
		next = now + std::max(interval, wait);
	}
};

struct TimerState : Schedule {
	std::int64_t lastApplied = 0;
	std::int64_t blockedUntil = 0;
	std::int64_t multiplier = 1;
	std::int64_t lastObserved = 0;
	bool retrying = false;
	bool daily = false;

	[[nodiscard]] static bool Temporary(int code) {
		return code < 0 || code >= 500;
	}

	[[nodiscard]] static std::int64_t RetryDelay(Mode mode, bool restoring) {
		return (restoring || mode == Mode::Calendar) ? 60 : 900;
	}

	void adjustClock(std::int64_t now) {
		if (lastObserved > now) {
			const auto shift = now - lastObserved;
			lastApplied = lastApplied ? std::max<std::int64_t>(1, lastApplied + shift) : 0;
			blockedUntil = blockedUntil ? std::max(now, blockedUntil + shift) : 0;
			next = std::max(now, next + shift);
		}
		lastObserved = now;
	}

	[[nodiscard]] std::int64_t earliestWrite(
			std::int64_t now,
			std::int64_t monotonicLast = 0,
			std::int64_t monotonicNow = 0) const {
		const auto remaining = monotonicLast
			? std::max<std::int64_t>(0, monotonicLast + 60000 - monotonicNow)
			: 0;
		return std::max({
			now + (remaining + 999) / 1000,
			blockedUntil,
			lastApplied ? lastApplied + 60 : 0,
		});
	}
};

template <typename Value>
struct Ownership {
	Value original;
	Value expected;
	std::optional<Value> pending;

	Ownership() = default;
	explicit Ownership(Value value)
	: original(value)
	, expected(std::move(value)) {
	}

	[[nodiscard]] bool accepts(const Value &actual) const {
		return actual == expected || (pending && actual == *pending);
	}

	[[nodiscard]] bool observe(Value actual, bool ordinary) {
		if (accepts(actual)) {
			return true;
		} else if (!ordinary || pending) {
			return false;
		}
		original = actual;
		expected = std::move(actual);
		return true;
	}

	void prepare(Value value) {
		pending = std::move(value);
	}

	void commit() {
		if (pending) {
			expected = std::move(*pending);
			pending.reset();
		}
	}

	void reconcile(Value value) {
		expected = std::move(value);
		pending.reset();
	}
};

} // namespace AyuRotation
