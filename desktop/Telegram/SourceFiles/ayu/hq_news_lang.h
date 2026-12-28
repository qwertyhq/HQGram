#pragma once

#include "ayu/hq_lang.h"

namespace Ayu {

[[nodiscard]] inline QString NewsText() {
	return UseRussian()
		? u"Показывать «Новости»"_q
		: u"Show News"_q;
}

} // namespace Ayu
