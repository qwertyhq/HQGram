#pragma once

#include "ayu/hq_lang.h"

namespace AyuLock {

enum class Phrase {
	Settings,
	Closed,
	Lock,
	Remove,
	Add,
	Delay,
	Immediate,
	FiveMinutes,
	Minimize,
	Local,
	Empty,
	Added,
	Removed,
	Close,
	Cancel,
	Disable,
	Failed,
};

[[nodiscard]] inline QString Text(Phrase phrase) {
	const auto ru = Ayu::UseRussian();
	switch (phrase) {
	case Phrase::Settings:
		return ru ? u"Закрытые чаты"_q : u"Locked chats"_q;
	case Phrase::Closed:
		return ru ? u"Чат закрыт"_q : u"Locked chat"_q;
	case Phrase::Lock:
		return ru ? u"Закрыть чат паролем"_q : u"Lock chat"_q;
	case Phrase::Remove:
		return ru ? u"Снять защиту чата"_q : u"Remove chat lock"_q;
	case Phrase::Add:
		return ru ? u"Добавить чат"_q : u"Add chat"_q;
	case Phrase::Delay:
		return ru ? u"Закрывать снова"_q : u"Lock again"_q;
	case Phrase::Immediate:
		return ru ? u"Сразу"_q : u"Immediately"_q;
	case Phrase::FiveMinutes:
		return ru ? u"Через 5 минут"_q : u"After 5 minutes"_q;
	case Phrase::Minimize:
		return ru ? u"При сворачивании"_q : u"When minimized"_q;
	case Phrase::Local:
		return ru
			? u"Чаты скрыты только в HQGram на этом компьютере. На других устройствах и в Telegram они видны."_q
			: u"Chats are hidden only in HQGram on this computer. They remain visible on other devices and in Telegram."_q;
	case Phrase::Empty:
		return ru ? u"Закрытых чатов пока нет"_q : u"No locked chats yet"_q;
	case Phrase::Added:
		return ru ? u"Чат защищён кодом"_q : u"Chat lock enabled"_q;
	case Phrase::Removed:
		return ru ? u"Защита чата снята"_q : u"Chat lock removed"_q;
	case Phrase::Close:
		return ru ? u"Закрыть"_q : u"Close"_q;
	case Phrase::Disable:
		return ru
			? u"Если выключить код-пароль приложения, защита всех закрытых чатов будет снята. Продолжить?"_q
			: u"Turning off the app passcode will unlock all locked chats. Continue?"_q;
	case Phrase::Failed:
		return ru
			? u"Не удалось прочитать список закрытых чатов, поэтому код нужен для каждого. Добавьте чат или выберите, когда закрывать снова, и список начнётся заново."_q
			: u"The list of locked chats could not be read, so every chat needs the passcode. Add a chat or choose when to lock again to start a new list."_q;
	case Phrase::Cancel:
		return ru ? u"Отмена"_q : u"Cancel"_q;
	}
	Unexpected("Chat lock phrase.");
}

} // namespace AyuLock
