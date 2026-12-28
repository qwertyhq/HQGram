#pragma once

#include "ayu/hq_lang.h"

namespace AyuGhost {

enum class Phrase {
	Here,
	Default,
	Enabled,
	Disabled,
	Separate,
	StatusOn,
	StatusOff,
	StatusPartial,
	Read,
	Typing,
	Stories,
	Chats,
	Add,
	Network,
	Remove,
	Close,
	Cancel,
};

[[nodiscard]] inline QString Text(Phrase phrase) {
	const auto ru = Ayu::UseRussian();
	switch (phrase) {
	case Phrase::Here:
		return ru ? u"Режим призрака здесь"_q : u"Ghost mode in this chat"_q;
	case Phrase::Default:
		return ru ? u"По умолчанию"_q : u"Default"_q;
	case Phrase::Enabled:
		return ru ? u"Включён здесь"_q : u"Enabled here"_q;
	case Phrase::Disabled:
		return ru ? u"Выключен здесь"_q : u"Disabled here"_q;
	case Phrase::Separate:
		return ru ? u"Настроено отдельно"_q : u"Configured separately"_q;
	case Phrase::StatusOn:
		return ru ? u"Включён"_q : u"On"_q;
	case Phrase::StatusOff:
		return ru ? u"Выключен"_q : u"Off"_q;
	case Phrase::StatusPartial:
		return ru ? u"Частично"_q : u"Partly"_q;
	case Phrase::Read:
		return ru ? u"Скрывать прочтение и прослушивание"_q : u"Hide read and played receipts"_q;
	case Phrase::Typing:
		return ru ? u"Скрывать набор и запись"_q : u"Hide typing and recording"_q;
	case Phrase::Stories:
		return ru ? u"Скрывать просмотр историй"_q : u"Hide story views"_q;
	case Phrase::Chats:
		return ru ? u"Отдельные чаты"_q : u"Individual chats"_q;
	case Phrase::Add:
		return ru ? u"Добавить чат"_q : u"Add chat"_q;
	case Phrase::Network:
		return ru
			? u"Сеть и онлайн-статус настраиваются только для всего аккаунта. Правило чата важнее общего режима, даже когда он выключен."_q
			: u"Network and online status apply to the whole account. Chat rules override the general mode, including when it is off."_q;
	case Phrase::Close:
		return ru ? u"Закрыть"_q : u"Close"_q;
	case Phrase::Cancel:
		return ru ? u"Отмена"_q : u"Cancel"_q;
	case Phrase::Remove:
		return ru ? u"Удалить правило"_q : u"Remove rule"_q;
	}
	Unexpected("Ghost phrase.");
}

} // namespace AyuGhost
