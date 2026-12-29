#pragma once

#include "data/data_msg_id.h"

#include <vector>

class History;
class HistoryItem;
namespace Window { class SessionController; }

namespace HqAi {

struct Command;

[[nodiscard]] bool HasMessageActions(not_null<HistoryItem*> item);
void ShowMessageMenu(
	not_null<Window::SessionController*> controller,
	not_null<HistoryItem*> item);
void ShowScam(
	not_null<Window::SessionController*> controller,
	not_null<HistoryItem*> item,
	MsgId rootId = 0);
void ShowCommand(
	not_null<Window::SessionController*> controller,
	not_null<History*> history,
	MsgId rootId,
	Command command,
	FullMsgId target = {});
void ShowMissed(not_null<Window::SessionController*> controller);
void ShowAttachments(not_null<Window::SessionController*> controller);
void ShowEffort(not_null<Window::SessionController*> controller);
void ShowPermissions(not_null<Window::SessionController*> controller);
void ShowExplain(
	not_null<Window::SessionController*> controller,
	not_null<HistoryItem*> item);
void ShowTasks(
	not_null<Window::SessionController*> controller,
	not_null<History*> history,
	MsgId rootId);
void ShowQuestion(
	not_null<Window::SessionController*> controller,
	not_null<History*> history,
	MsgId rootId);
void ShowSummary(
	not_null<Window::SessionController*> controller,
	not_null<History*> history,
	MsgId rootId);
void ShowReply(
	not_null<Window::SessionController*> controller,
	not_null<History*> history,
	MsgId rootId,
	FullMsgId target = {},
	Fn<void(QString)> insertReply = {},
	Fn<bool()> hasDraft = {});

} // namespace HqAi
