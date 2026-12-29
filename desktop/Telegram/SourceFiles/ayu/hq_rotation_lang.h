#pragma once

#include "ayu/hq_lang.h"
#include "rpl/map.h"
#include "rpl/then.h"

namespace AyuRotation {

enum class Phrase {
	Title, Description, Bios, BioHint, Emoji, AddBio, AddEmoji, Premium,
	Duration, Other, Random, Enabled, Save, Disable, Close, Stopped, Active,
	Restoring, Manual, Updating, Refused, Failed, Invalid, Collectible, Replace, Cancel,
	Mode, Circle, Calendar, SetTime, Start, End, Weekdays, EveryDay,
	MoveUp, MoveDown, Delete, SlotEnabled, InvalidTime, InvalidDuration,
	HoursHint, MinutesHint, Current, CurrentOnly, Next, Waiting, Overlap, Limit,
};

[[nodiscard]] inline QString Text(Phrase phrase) {
	const auto ru = Ayu::UseRussian();
	switch (phrase) {
	case Phrase::Title:
		return ru ? u"Автосмена"_q : u"Auto-change"_q;
	case Phrase::Description:
		return ru ? u"Включите автосмену на одном устройстве, иначе устройства будут мешать друг другу. Расписание работает, пока HQGram запущен. При выключении вернётся обычное значение. Если вручную заменить активную запись, автосмена в этом разделе остановится."_q
			: u"Turn on auto-change on one device only, otherwise devices will keep replacing each other’s values. Schedules work while HQGram runs. Turning it off restores your ordinary value. A manual change while an entry is showing stops that section."_q;
	case Phrase::Bios:
		return ru ? u"О себе"_q : u"Bio"_q;
	case Phrase::BioHint:
		return ru ? u"Текст «О себе»"_q : u"Bio text"_q;
	case Phrase::Emoji:
		return ru ? u"Эмодзи-статус"_q : u"Emoji status"_q;
	case Phrase::AddBio:
		return ru ? u"Добавить текст"_q : u"Add text"_q;
	case Phrase::AddEmoji:
		return ru ? u"Добавить эмодзи"_q : u"Add emoji"_q;
	case Phrase::Premium:
		return ru ? u"Для эмодзи-статусов нужен Premium."_q
			: u"Emoji statuses require Premium."_q;
	case Phrase::Duration:
		return ru ? u"Показывать"_q : u"Show for"_q;
	case Phrase::Other:
		return ru ? u"Другое…"_q : u"Other…"_q;
	case Phrase::Random:
		return ru ? u"В случайном порядке"_q : u"Random order"_q;
	case Phrase::Enabled:
		return ru ? u"Включено"_q : u"Enabled"_q;
	case Phrase::Save:
		return ru ? u"Сохранить"_q : u"Save"_q;
	case Phrase::Disable:
		return ru ? u"Выключить и вернуть обычное"_q : u"Turn off and restore"_q;
	case Phrase::Close:
		return ru ? u"Закрыть"_q : u"Close"_q;
	case Phrase::Stopped:
		return ru ? u"Выключено"_q : u"Off"_q;
	case Phrase::Active:
		return ru ? u"Автосмена включена"_q : u"Auto-change is on"_q;
	case Phrase::Restoring:
		return ru ? u"Возвращаем обычное значение…"_q : u"Restoring your ordinary value…"_q;
	case Phrase::Manual:
		return ru ? u"Остановлено после ручной смены"_q : u"Stopped after a manual change"_q;
	case Phrase::Updating:
		return ru ? u"Обновляем…"_q : u"Updating…"_q;
	case Phrase::Refused:
		return ru ? u"Telegram не принял запись. Автосмена остановлена."_q
			: u"Telegram did not accept the entry. Auto-change is stopped."_q;
	case Phrase::Failed:
		return ru ? u"Не удалось изменить. Попробуем позже."_q
			: u"Could not update. Will try again later."_q;
	case Phrase::Invalid:
		return ru ? u"Проверьте записи. Каждый текст должен помещаться в «О себе»."_q
			: u"Check the entries. Each text must fit in your bio."_q;
	case Phrase::Collectible:
		return ru ? u"Заменить коллекционный эмодзи-статус? При выключении он вернётся, если ещё доступен."_q
			: u"Replace your collectible emoji status? Turning this off restores it if it is still available."_q;
	case Phrase::Replace:
		return ru ? u"Заменить"_q : u"Replace"_q;
	case Phrase::Cancel:
		return ru ? u"Отмена"_q : u"Cancel"_q;
	case Phrase::Mode:
		return ru ? u"Режим"_q : u"Mode"_q;
	case Phrase::Circle:
		return ru ? u"По кругу"_q : u"In a circle"_q;
	case Phrase::Calendar:
		return ru ? u"По расписанию"_q : u"On a schedule"_q;
	case Phrase::SetTime:
		return ru ? u"Задать время"_q : u"Set a time"_q;
	case Phrase::Start:
		return ru ? u"Начало"_q : u"Start"_q;
	case Phrase::End:
		return ru ? u"Конец"_q : u"End"_q;
	case Phrase::Weekdays:
		return ru ? u"Дни недели"_q : u"Weekdays"_q;
	case Phrase::EveryDay:
		return ru ? u"Каждый день"_q : u"Every day"_q;
	case Phrase::MoveUp:
		return ru ? u"Переместить выше"_q : u"Move up"_q;
	case Phrase::MoveDown:
		return ru ? u"Переместить ниже"_q : u"Move down"_q;
	case Phrase::Delete:
		return ru ? u"Удалить"_q : u"Delete"_q;
	case Phrase::SlotEnabled:
		return ru ? u"Задать время"_q : u"Set a time"_q;
	case Phrase::InvalidTime:
		return ru ? u"Выберите хотя бы один день. Запись должна длиться от 30 минут. Одинаковое время — целые сутки."_q
			: u"Choose at least one weekday. Entries last at least 30 minutes. Equal times mean a whole day."_q;
	case Phrase::InvalidDuration:
		return ru ? u"Введите от 30 минут до 168 часов. В поле минут — от 0 до 59."_q
			: u"Enter 30 minutes to 168 hours. Minutes must be from 0 to 59."_q;
	case Phrase::HoursHint:
		return ru ? u"Часы"_q : u"Hours"_q;
	case Phrase::MinutesHint:
		return ru ? u"Минуты"_q : u"Minutes"_q;
	case Phrase::Current:
		return ru ? u"Сейчас «%1», до %2"_q : u"Now “%1”, until %2"_q;
	case Phrase::CurrentOnly:
		return ru ? u"Сейчас «%1»"_q : u"Now “%1”"_q;
	case Phrase::Next:
		return ru ? u"Дальше «%1» в %2"_q : u"Next “%1” at %2"_q;
	case Phrase::Waiting:
		return ru ? u"Ждём до %1. Telegram попросил паузу."_q
			: u"Waiting until %1. Telegram requested a pause."_q;
	case Phrase::Overlap:
		return ru ? u"Пересекается с «%1», действует верхний"_q
			: u"Overlaps with “%1”, the entry above takes priority"_q;
	case Phrase::Limit:
		return ru ? u"В разделе может быть до 30 записей."_q : u"Each section can have up to 30 entries."_q;
	}
	Unexpected("Unknown rotation phrase.");
}

[[nodiscard]] inline rpl::producer<QString> TextValue(Phrase phrase) {
	return rpl::single(rpl::empty)
		| rpl::then(Lang::GetInstance().updated())
		| rpl::map([=] { return Text(phrase); });
}

} // namespace AyuRotation
