#pragma once

#include "ayu/hq_lang.h"

namespace AyuLock {

enum class UnlockPhrase {
	Title,
	Enter,
	Setup,
	Create,
	System,
	Cancel,
	Open,
};

[[nodiscard]] inline QString UnlockText(UnlockPhrase phrase) {
	const auto ru = Ayu::UseRussian();
	switch (phrase) {
	case UnlockPhrase::Title:
		return ru ? u"Чат закрыт"_q : u"Chat closed"_q;
	case UnlockPhrase::Enter:
		return ru ? u"Введите код-пароль приложения."_q : u"Enter your app passcode."_q;
	case UnlockPhrase::Setup:
		return ru
			? u"Для закрытых чатов нужен код-пароль приложения. Установите его, и действие завершится автоматически."_q
			: u"Closed chats need an app passcode. Set one to complete this action automatically."_q;
	case UnlockPhrase::Create:
		return ru ? u"Установить код-пароль"_q : u"Set an app passcode"_q;
	case UnlockPhrase::System:
		return ru ? u"Подтвердить в системе"_q : u"Verify with the system"_q;
	case UnlockPhrase::Cancel:
		return ru ? u"Отмена"_q : u"Cancel"_q;
	case UnlockPhrase::Open:
		return ru ? u"Продолжить"_q : u"Continue"_q;
	}
	Unexpected("Closed chat unlock phrase.");
}

} // namespace AyuLock
