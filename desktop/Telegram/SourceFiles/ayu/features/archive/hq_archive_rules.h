#pragma once

#include <array>
#include <cstdint>

namespace Ayu::Archive {

enum class Category { Personal, Groups, Channels, Bots };
enum class Rule { Default = -1, Disabled = 0, Enabled = 1 };

inline constexpr auto kLimitsMiB = std::array{ 300, 1024, 2048, 5120, 16384, 0 };

[[nodiscard]] constexpr bool SavesCategory(bool category, Rule rule) {
	return (rule == Rule::Default) ? category : (rule == Rule::Enabled);
}

[[nodiscard]] constexpr bool ValidLimit(int limitMiB) {
	return !limitMiB || (limitMiB >= 300 && limitMiB <= 16384);
}

[[nodiscard]] constexpr std::uint64_t EvictionBytes(
		std::uint64_t total,
		std::uint64_t limit) {
	return (limit && total > limit) ? (total - limit) : 0;
}

} // namespace Ayu::Archive
