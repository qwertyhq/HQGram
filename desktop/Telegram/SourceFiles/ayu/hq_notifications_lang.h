#pragma once

#include "ayu/hq_lang.h"

namespace AyuLock {

[[nodiscard]] inline QString NotificationText() {
	return Ayu::UseRussian() ? u"Новое сообщение"_q : u"New message"_q;
}

} // namespace AyuLock
