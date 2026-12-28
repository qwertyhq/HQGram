#pragma once

#include "ayu/hq_lang.h"

namespace Ayu::Voice {

enum class Phrase {
	Send,
	Converting,
	Downloading,
	Invalid,
	TooLong,
};

[[nodiscard]] inline QString Text(Phrase phrase) {
	const auto ru = UseRussian();
	switch (phrase) {
	case Phrase::Send:
		return ru ? u"Отправить как голосовое"_q : u"Send as voice message"_q;
	case Phrase::Converting:
		return ru ? u"Подготовка голосового…"_q : u"Preparing voice message…"_q;
	case Phrase::Downloading:
		return ru ? u"Загрузка аудио…"_q : u"Downloading audio…"_q;
	case Phrase::Invalid:
		return ru ? u"Не удалось обработать аудио."_q
			: u"Could not process this audio."_q;
	case Phrase::TooLong:
		return ru ? u"Аудио должно быть не длиннее часа."_q
			: u"Audio must be no longer than one hour."_q;
	}
	Unexpected("Unknown voice phrase");
}

} // namespace Ayu::Voice
