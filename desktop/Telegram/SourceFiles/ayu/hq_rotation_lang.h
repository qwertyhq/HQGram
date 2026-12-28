#pragma once

#include "ayu/hq_lang.h"
#include "rpl/map.h"
#include "rpl/then.h"

namespace AyuRotation {

enum class Phrase {
	Title,
	Description,
	Bios,
	BiosHint,
	Emoji,
	AddEmoji,
	RemoveLast,
	ClearEmoji,
	Premium,
	Interval,
	Minutes30,
	Hour,
	Hours3,
	Hours6,
	Day,
	Random,
	Enable,
	Disable,
	Close,
	Stopped,
	Active,
	Restoring,
	Manual,
	Failed,
	Invalid,
	Collectible,
	Replace,
	Cancel,
};

[[nodiscard]] inline QString Text(Phrase phrase) {
	const auto ru = Ayu::UseRussian();
	switch (phrase) {
	case Phrase::Title:
		return ru ? u"Автосмена"_q : u"Auto-change"_q;
	case Phrase::Description:
		return ru ? u"При выключении вернётся прежнее значение. Ручная смена здесь или на другом устройстве останавливает автосмену."_q
			: u"Turning this off restores the previous value. A manual change here or on another device stops auto-change."_q;
	case Phrase::Bios:
		return ru ? u"Тексты «О себе»"_q : u"Bio texts"_q;
	case Phrase::BiosHint:
		return ru ? u"Каждая строка — отдельный текст"_q : u"One text per line"_q;
	case Phrase::Emoji:
		return ru ? u"Эмодзи-статусы (%1)"_q : u"Emoji statuses (%1)"_q;
	case Phrase::AddEmoji:
		return ru ? u"Добавить эмодзи"_q : u"Add emoji"_q;
	case Phrase::RemoveLast:
		return ru ? u"Убрать последний"_q : u"Remove last"_q;
	case Phrase::ClearEmoji:
		return ru ? u"Очистить список эмодзи"_q : u"Clear emoji list"_q;
	case Phrase::Premium:
		return ru ? u"Для эмодзи-статусов нужен Premium."_q
			: u"Emoji statuses require Premium."_q;
	case Phrase::Interval:
		return ru ? u"Интервал"_q : u"Interval"_q;
	case Phrase::Minutes30:
		return ru ? u"30 минут"_q : u"30 minutes"_q;
	case Phrase::Hour:
		return ru ? u"1 час"_q : u"1 hour"_q;
	case Phrase::Hours3:
		return ru ? u"3 часа"_q : u"3 hours"_q;
	case Phrase::Hours6:
		return ru ? u"6 часов"_q : u"6 hours"_q;
	case Phrase::Day:
		return ru ? u"Сутки"_q : u"24 hours"_q;
	case Phrase::Random:
		return ru ? u"В случайном порядке"_q : u"Random order"_q;
	case Phrase::Enable:
		return ru ? u"Сохранить и включить"_q : u"Save and enable"_q;
	case Phrase::Disable:
		return ru ? u"Выключить и вернуть прежнее"_q : u"Turn off and restore"_q;
	case Phrase::Close:
		return ru ? u"Закрыть"_q : u"Close"_q;
	case Phrase::Stopped:
		return ru ? u"Выключено"_q : u"Off"_q;
	case Phrase::Active:
		return ru ? u"Автосмена включена"_q : u"Auto-change is on"_q;
	case Phrase::Restoring:
		return ru ? u"Возвращаем прежнее значение…"_q : u"Restoring the previous value…"_q;
	case Phrase::Manual:
		return ru ? u"Остановлено после ручной смены"_q : u"Stopped after a manual change"_q;
	case Phrase::Failed:
		return ru ? u"Не удалось изменить. Следующая попытка позже."_q
			: u"Could not update. Will try again later."_q;
	case Phrase::Invalid:
		return ru ? u"Добавьте текст или эмодзи. Тексты должны помещаться в «О себе»."_q
			: u"Add a text or emoji. Each text must fit in your bio."_q;
	case Phrase::Collectible:
		return ru ? u"Заменить коллекционный эмодзи-статус? При выключении он вернётся, если ещё доступен."_q
			: u"Replace your collectible emoji status? Turning this off restores it if it is still available."_q;
	case Phrase::Replace:
		return ru ? u"Заменить"_q : u"Replace"_q;
	case Phrase::Cancel:
		return ru ? u"Отмена"_q : u"Cancel"_q;
	}
	Unexpected("Unknown rotation phrase.");
}

[[nodiscard]] inline rpl::producer<QString> TextValue(Phrase phrase) {
	return rpl::single(rpl::empty)
		| rpl::then(Lang::GetInstance().updated())
		| rpl::map([=] { return Text(phrase); });
}

} // namespace AyuRotation
