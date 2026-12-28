#pragma once

#include "ayu/hq_lang.h"
#include "rpl/rpl.h"

namespace Ayu {

enum class FilterPhrase {
	Hide,
	ShowAgain,
	Hidden,
	Empty,
	About,
};

[[nodiscard]] inline QString FilterText(FilterPhrase phrase) {
	const auto russian = Ayu::UseRussian();
	switch (phrase) {
	case FilterPhrase::Hide:
		return russian ? u"Скрыть у себя"_q : u"Hide for me"_q;
	case FilterPhrase::ShowAgain:
		return russian ? u"Показывать снова"_q : u"Show again"_q;
	case FilterPhrase::Hidden:
		return russian ? u"Скрытые у себя"_q : u"Hidden for me"_q;
	case FilterPhrase::Empty:
		return russian ? u"Никто не скрыт"_q : u"No hidden senders"_q;
	case FilterPhrase::About:
		return russian
			? u"Сообщения этих отправителей скрыты только у вас. Участники чата по-прежнему их видят."_q
			: u"Messages from these senders are hidden for you. Other chat members can still see them."_q;
	}
	Unexpected("Unknown filter phrase");
}

[[nodiscard]] inline rpl::producer<QString> FilterTextValue(
		FilterPhrase phrase) {
	return rpl::single(rpl::empty_value()) | rpl::then(
		Lang::GetInstance().updated()
	) | rpl::map([=] {
		return FilterText(phrase);
	});
}

} // namespace Ayu
