#pragma once

#include "ayu/ai/hq_ai_tools.h"

namespace HqAi {

QObject *SortChats(
	QObject *parent,
	Main::Session *session,
	std::vector<History*> chats,
	QString lookingFor,
	bool inside,
	bool complete,
	ToolLabels &labels,
	std::function<void(int, int)> progress,
	std::function<void(ToolResult)> done);

} // namespace HqAi
