#pragma once

#include <functional>

class QObject;
namespace Main { class Session; }

namespace HqAi {

[[nodiscard]] bool ChatListComplete(Main::Session *session);
void LoadChatList(
	QObject *context,
	Main::Session *session,
	std::function<void(bool)> done);

} // namespace HqAi
