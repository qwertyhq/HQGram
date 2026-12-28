#pragma once

#include "ayu/hq_lang.h"

namespace AyuLock {

[[nodiscard]] inline QString SkippedMessages(qint64 count) {
	return (Ayu::UseRussian()
		? u"Пропущено сообщений из закрытых чатов — %1"_q
		: u"Messages from locked chats skipped — %1"_q).arg(count);
}

[[nodiscard]] inline QString SkippedChatsText() {
	return (Ayu::UseRussian()
		? u"Пропущено закрытых чатов — %1"_q
		: u"Locked chats skipped — %1"_q);
}

[[nodiscard]] inline QString SkippedChats(qint64 count) {
	return SkippedChatsText().arg(count);
}

} // namespace AyuLock
