#pragma once

#include <algorithm>
#include <array>
#include <cstdint>
#include <limits>
#include <optional>
#include <utility>

namespace AyuRotation {

inline constexpr auto kIntervals = std::array{ 1800, 3600, 10800, 21600, 86400 };

[[nodiscard]] inline bool ValidInterval(int seconds) {
	return std::find(kIntervals.begin(), kIntervals.end(), seconds)
		!= kIntervals.end();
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
