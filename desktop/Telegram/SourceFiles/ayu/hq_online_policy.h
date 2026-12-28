#pragma once

#include <cstdint>

namespace Ayu::Online {

[[nodiscard]] constexpr bool Eligible(
		bool contact,
		bool personalChat,
		bool excluded,
		bool receivedStatus,
		std::int64_t onlineTill,
		std::int64_t now) {
	return (contact || personalChat)
		&& !excluded
		&& receivedStatus
		&& onlineTill > now;
}

} // namespace Ayu::Online
