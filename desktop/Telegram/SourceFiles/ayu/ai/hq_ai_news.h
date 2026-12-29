#pragma once

#include "ayu/ai/hq_ai_tools.h"

#include <algorithm>
#include <map>

namespace HqAi {

struct NewsCursor;

inline constexpr auto kNewsOverviewLimit = 200;

// A busy channel does not push out the others: the newest post of each channel first,
// then the second one of each. Expects the newest first.
[[nodiscard]] inline std::vector<Message> SpreadNews(std::vector<Message> messages, int limit) {
	auto order = std::vector<std::pair<int, int>>();
	auto rounds = std::map<History*, int>();
	order.reserve(messages.size());
	for (auto i = 0; i != int(messages.size()); ++i) {
		order.emplace_back(rounds[messages[i].channels.front()]++, i);
	}
	std::sort(order.begin(), order.end());
	auto result = std::vector<Message>();
	for (const auto &[round, index] : order) {
		if (int(result.size()) >= limit) {
			break;
		}
		result.push_back(std::move(messages[index]));
	}
	return result;
}

[[nodiscard]] bool NewsAvailable(Main::Session *session);
[[nodiscard]] int AddedNewsCount(Main::Session *session);
[[nodiscard]] std::function<void()> ReadNews(
	Main::Session *session,
	const ToolArguments &arguments,
	std::function<void(MessageSelection)> done,
	std::shared_ptr<NewsCursor> *cursor = nullptr);

} // namespace HqAi
