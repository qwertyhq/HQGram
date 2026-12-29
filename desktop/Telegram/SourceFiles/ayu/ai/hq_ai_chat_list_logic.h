#pragma once

namespace HqAi {

inline constexpr auto kMaxChats = 5000;
inline constexpr auto kListTimeout = 60000;
inline constexpr auto kListIdleTimeout = 15000;

enum class ListStep { More, Complete, Partial };

struct ListProgress {
	int count = 0;
	long long lastGrowth = 0;

	void observe(int current, long long elapsed, long long delay) {
		if (current > count || delay > 0) {
			lastGrowth = elapsed;
		}
		count = current;
	}

	[[nodiscard]] long long idle(long long elapsed) const {
		return elapsed - lastGrowth;
	}
};

[[nodiscard]] inline ListStep NextListStep(
		int count,
		bool mainLoaded,
		bool archiveLoaded,
		long long elapsed,
		long long delay,
		long long idle = 0) {
	if (mainLoaded && archiveLoaded && count <= kMaxChats) {
		return ListStep::Complete;
	}
	return count >= kMaxChats || elapsed >= kListTimeout
		|| delay > kListTimeout - elapsed || idle >= kListIdleTimeout
		? ListStep::Partial : ListStep::More;
}

} // namespace HqAi
