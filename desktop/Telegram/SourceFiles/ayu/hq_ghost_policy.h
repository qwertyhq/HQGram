#pragma once

#include <cstdint>
#include <map>

namespace AyuGhost {

enum class Rule {
	Default,
	Enabled,
	Disabled,
};

struct ChatRules {
	Rule read = Rule::Default;
	Rule typing = Rule::Default;
	Rule stories = Rule::Default;

	[[nodiscard]] bool empty() const {
		return read == Rule::Default
			&& typing == Rule::Default
			&& stories == Rule::Default;
	}

	friend bool operator==(const ChatRules &, const ChatRules &) = default;
};

enum class Status {
	Off,
	Partial,
	On,
};

using Rules = std::map<std::uint64_t, ChatRules>;
using AccountRules = std::map<std::uint64_t, Rules>;

[[nodiscard]] constexpr bool Hide(Rule rule, bool global) {
	return (rule == Rule::Enabled)
		|| (rule == Rule::Default && global);
}

[[nodiscard]] constexpr Status Summarize(
		bool read,
		bool typing,
		bool stories) {
	return (read && typing && stories)
		? Status::On
		: (read || typing || stories)
		? Status::Partial
		: Status::Off;
}

[[nodiscard]] constexpr bool SendContents(
		Rule rule,
		bool hideByDefault,
		bool mention,
		bool reaction,
		bool unreadMedia) {
	return !Hide(rule, hideByDefault)
		|| (rule == Rule::Default && (mention || reaction) && !unreadMedia);
}

[[nodiscard]] constexpr bool ReadAfterAction(
		Rule rule,
		bool hideByDefault,
		bool markOnAction) {
	return rule == Rule::Default && hideByDefault && markOnAction;
}

inline bool Migrate(Rules &rules, std::uint64_t from, std::uint64_t to) {
	const auto i = rules.find(from);
	if (i == rules.end() || from == to) {
		return false;
	}
	const auto old = i->second;
	auto &target = rules[to];
	if (target.read == Rule::Default) {
		target.read = old.read;
	}
	if (target.typing == Rule::Default) {
		target.typing = old.typing;
	}
	if (target.stories == Rule::Default) {
		target.stories = old.stories;
	}
	rules.erase(i);
	return true;
}

} // namespace AyuGhost
