#pragma once

#include <cstdint>
#include <functional>

class History;
class HistoryItem;
namespace Ui { class InputField; }
namespace Window { class SessionController; }

namespace HqAi {

struct ButtonState {
	bool enabled = false;
	bool allowed = false;
	bool empty = false;
	bool composeVisible = false;
	bool recording = false;
	bool editing = false;
	bool enoughWidth = false;
};

[[nodiscard]] constexpr bool ButtonVisible(ButtonState state) {
	return state.enabled
		&& state.allowed
		&& state.empty
		&& state.composeVisible
		&& !state.recording
		&& !state.editing
		&& state.enoughWidth;
}

void RegisterCompose(
	Window::SessionController *controller,
	Ui::InputField *field,
	std::function<History*()> history,
	std::function<std::int64_t()> rootId,
	std::function<void(HistoryItem*)> reply);
void ShowMenu(
	Window::SessionController *controller,
	History *history,
	std::int64_t rootId);
void ShowReplyForChat(
	Window::SessionController *controller,
	History *history,
	std::int64_t rootId,
	HistoryItem *target = nullptr);

} // namespace HqAi
