#pragma once

#include "lang/lang_instance.h"

namespace Ayu {

[[nodiscard]] inline bool UseRussian() {
	const auto &language = Lang::GetInstance();
	return language.id().startsWith(u"ru"_q)
		|| language.baseId().startsWith(u"ru"_q);
}

} // namespace Ayu
