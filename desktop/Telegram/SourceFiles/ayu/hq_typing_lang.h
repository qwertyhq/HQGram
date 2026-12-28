#pragma once

#include "ayu/hq_lang.h"
#include "ayu/hq_typing_policy.h"

namespace AyuTyping {

enum class Phrase {
	Title,
	Chats,
	Duration,
	Precedence,
	Limit,
	Unavailable,
	StopAll,
	Save,
	Close,
	Cancel,
	Empty,
};

[[nodiscard]] inline QString Text(Phrase phrase) {
	const auto ru = Ayu::UseRussian();
	switch (phrase) {
	case Phrase::Title:
		return ru ? u"Постоянное действие"_q : u"Continuous activity"_q;
	case Phrase::Chats:
		return ru ? u"Постоянные действия"_q : u"Continuous activities"_q;
	case Phrase::Duration:
		return ru ? u"Время"_q : u"Duration"_q;
	case Phrase::Precedence:
		return ru
			? u"Явный выбор важнее призрака в этом чате. Действие видно другим. Одновременно — до трёх чатов."_q
			: u"Your explicit choice overrides ghost mode in this chat. Others see this activity. Up to three chats at once."_q;
	case Phrase::Limit:
		return ru ? u"Сначала остановите действие в другом чате"_q : u"Stop an activity in another chat first"_q;
	case Phrase::Unavailable:
		return ru ? u"Действие недоступно в этом чате"_q : u"Activity is unavailable in this chat"_q;
	case Phrase::StopAll:
		return ru ? u"Остановить все"_q : u"Stop all"_q;
	case Phrase::Save:
		return ru ? u"Сохранить"_q : u"Save"_q;
	case Phrase::Close:
		return ru ? u"Закрыть"_q : u"Close"_q;
	case Phrase::Cancel:
		return ru ? u"Отмена"_q : u"Cancel"_q;
	case Phrase::Empty:
		return ru ? u"Активных действий нет"_q : u"No active activities"_q;
	}
	Unexpected("Typing phrase.");
}

[[nodiscard]] inline QString Label(Action action) {
	const auto ru = Ayu::UseRussian();
	switch (action) {
	case Action::Off:
		return ru ? u"Выключено"_q : u"Off"_q;
	case Action::Typing:
		return ru ? u"Печатает…"_q : u"Typing…"_q;
	case Action::Voice:
		return ru ? u"Записывает голосовое"_q : u"Recording voice"_q;
	case Action::Round:
		return ru ? u"Записывает кружок"_q : u"Recording video message"_q;
	case Action::Sticker:
		return ru ? u"Выбирает стикер"_q : u"Choosing sticker"_q;
	}
	Unexpected("Typing action.");
}

[[nodiscard]] inline QString Label(Duration duration) {
	const auto ru = Ayu::UseRussian();
	switch (duration) {
	case Duration::QuarterHour:
		return ru ? u"15 минут"_q : u"15 minutes"_q;
	case Duration::Hour:
		return ru ? u"1 час"_q : u"1 hour"_q;
	case Duration::UntilOff:
		return ru ? u"До выключения"_q : u"Until turned off"_q;
	}
	Unexpected("Typing duration.");
}

} // namespace AyuTyping
