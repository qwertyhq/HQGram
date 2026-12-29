#pragma once

class History;
namespace Main { class Session; }
namespace Window { class SessionController; }

namespace HqAi {

void ShowChat(
	not_null<Window::SessionController*> controller,
	History *attach = nullptr);

// The assistant is open in the window that the person is using now.
[[nodiscard]] bool ChatInFocus(not_null<Main::Session*> session);

} // namespace HqAi
