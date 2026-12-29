#pragma once

#include <string_view>

namespace HqAi {

[[nodiscard]] inline bool ValidMessageChange(
		std::string_view change,
		int count,
		bool emoji,
		bool notify) {
	return count >= 1 && count <= 20
		&& (change == "react" || change == "unreact" || change == "pin"
			|| change == "unpin" || change == "save")
		&& (emoji == (change == "react"))
		&& (!notify || change == "pin");
}

[[nodiscard]] inline bool EditMessageAllowed(bool own, bool allowed, int length) {
	return own && allowed && length >= 1 && length <= 4096;
}

[[nodiscard]] inline bool KnownMessageNumber(double value, int count) {
	return value >= 1 && value <= count && value == int(value);
}

[[nodiscard]] inline bool MessageActionAllowed(
		bool available,
		bool regular,
		bool permitted,
		bool protectedContent) {
	return available && regular && permitted && !protectedContent;
}

[[nodiscard]] inline bool DeleteForEveryone(
		bool requested,
		bool allowed,
		bool channel) {
	return channel || (requested && allowed);
}

} // namespace HqAi
