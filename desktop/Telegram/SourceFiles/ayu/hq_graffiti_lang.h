#pragma once

#include "ayu/hq_lang.h"

namespace Ayu {

enum class GraffitiPhrase {
	Title,
	Clear,
	Continue,
	Sticker,
	Picture,
	Failed,
};

[[nodiscard]] inline QString GraffitiText(GraffitiPhrase phrase) {
	const auto ru = UseRussian();
	switch (phrase) {
	case GraffitiPhrase::Title:
		return ru ? u"Граффити"_q : u"Graffiti"_q;
	case GraffitiPhrase::Clear:
		return ru ? u"Очистить"_q : u"Clear"_q;
	case GraffitiPhrase::Continue:
		return ru ? u"Продолжить"_q : u"Continue"_q;
	case GraffitiPhrase::Sticker:
		return ru ? u"Стикером"_q : u"As sticker"_q;
	case GraffitiPhrase::Picture:
		return ru ? u"Картинкой"_q : u"As picture"_q;
	case GraffitiPhrase::Failed:
		return ru ? u"Не удалось сохранить граффити"_q
			: u"Could not save graffiti"_q;
	}
	Unexpected("Unknown graffiti phrase");
}

} // namespace Ayu
