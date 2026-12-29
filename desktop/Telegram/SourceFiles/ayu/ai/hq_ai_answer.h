#pragma once

#include "ayu/ai/hq_ai_messages.h"

namespace HqAi {

enum class Action {
	Summary,
	Tasks,
	Question,
	Reply,
	Explain,
	Scam,
	Command,
};

[[nodiscard]] QString Title(Action action);
[[nodiscard]] QString Instructions(Action action, bool photo);
[[nodiscard]] QStringList ReplyOptions(const QString &text);

struct PreparedAnswer {
	QString text;

	// Places in the selection for the numbers that the text shows.
	std::vector<int> references;
};

[[nodiscard]] PreparedAnswer PrepareAnswer(
	const QString &answer,
	const MessageSelection &selection);

} // namespace HqAi
