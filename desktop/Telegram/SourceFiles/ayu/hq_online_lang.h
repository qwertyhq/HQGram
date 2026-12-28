#pragma once

#include "ayu/hq_lang.h"
#include "rpl/rpl.h"

namespace Ayu::Online {

enum class Phrase {
	Setting,
	Count,
	Empty,
	LocalOnly,
};

[[nodiscard]] inline QString Text(Phrase phrase) {
	const auto ru = UseRussian();
	switch (phrase) {
	case Phrase::Setting:
		return ru ? u"Сейчас в сети"_q : u"Online now"_q;
	case Phrase::Count:
		return ru ? u"Сейчас в сети · %1"_q : u"Online now · %1"_q;
	case Phrase::Empty:
		return ru ? u"Сейчас никого нет в сети"_q : u"Nobody is online now"_q;
	case Phrase::LocalOnly:
		return ru ? u"Контакты и личные чаты. Только полученные статусы."_q
			: u"Contacts and private chats. Only received statuses."_q;
	}
	Unexpected("Unknown online phrase");
}

[[nodiscard]] inline rpl::producer<QString> TextValue(Phrase phrase) {
	return rpl::single(rpl::empty_value()) | rpl::then(
		Lang::GetInstance().updated()
	) | rpl::map([=] { return Text(phrase); });
}

} // namespace Ayu::Online
