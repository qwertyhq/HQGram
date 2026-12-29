#pragma once

#include <string>
#include <string_view>
#include <vector>

namespace Platform {

[[nodiscard]] inline std::string DesktopEntryCommand(
		const std::vector<std::string> &arguments,
		bool urls) {
	auto result = std::string();
	for (const auto &argument : arguments) {
		if (!result.empty()) {
			result += ' ';
		}
		// xdg-mime does not find a program whose path is quoted,
		// so quote only the arguments that need it.
		const auto quote = argument.empty()
			|| (argument.find_first_of(" \t\n\"'\\><~|&;$*?#()`")
				!= std::string::npos);
		if (quote) {
			result += '"';
		}
		for (const auto ch : argument) {
			if (ch == '\\' || ch == '"' || ch == '$' || ch == '`') {
				result += '\\';
			}
			result += ch;
			if (ch == '%') {
				result += '%';
			}
		}
		if (quote) {
			result += '"';
		}
	}
	if (urls) {
		result += " %U";
	}
	return result;
}

[[nodiscard]] inline std::string RemoveDesktopAssociation(
		const std::string &text,
		const std::string &desktopId) {
	const auto trim = [](std::string_view value) {
		const auto first = value.find_first_not_of(" \t\r");
		return (first == std::string_view::npos)
			? std::string_view()
			: value.substr(first, value.find_last_not_of(" \t\r") - first + 1);
	};
	auto result = std::string();
	auto associations = false;
	for (auto start = size_t(0); start < text.size();) {
		const auto newline = text.find('\n', start);
		const auto end = (newline == std::string::npos) ? text.size() : newline + 1;
		const auto whole = std::string_view(text).substr(start, end - start);
		const auto contentEnd = whole.find_last_not_of("\r\n");
		const auto line = (contentEnd == std::string_view::npos)
			? std::string_view()
			: whole.substr(0, contentEnd + 1);
		const auto trimmed = trim(line);
		if (trimmed.starts_with('[')) {
			associations = false;
			for (const auto group : {
					"[Default Applications]",
					"[Added Associations]",
					"[Removed Associations]" }) {
				associations |= (trimmed == group);
			}
		}
		const auto equal = line.find('=');
		auto scheme = false;
		if (associations && equal != std::string_view::npos) {
			for (const auto type : {
					"x-scheme-handler/tg",
					"x-scheme-handler/tonsite",
					"x-scheme-handler/ton" }) {
				scheme |= (trim(line.substr(0, equal)) == type);
			}
		}
		auto removed = false;
		auto remaining = std::string();
		auto hasOther = false;
		if (scheme) {
			for (auto at = equal + 1; at < line.size();) {
				const auto separator = line.find(';', at);
				const auto last = (separator == std::string_view::npos)
					? line.size()
					: separator;
				const auto item = line.substr(at, last - at);
				if (trim(item) == desktopId) {
					removed = true;
				} else {
					hasOther |= !trim(item).empty();
					remaining += line.substr(at, last - at
						+ (separator != std::string_view::npos));
				}
				at = last + 1;
			}
		}
		if (!removed) {
			result += whole;
		} else if (hasOther) {
			result += line.substr(0, equal + 1);
			result += remaining;
			result += whole.substr(line.size());
		}
		start = end;
	}
	return result;
}

} // namespace Platform
