#pragma once

#include "ayu/hq_lang.h"

namespace HqAi {

inline QString Text(const char *en, const char *ru) {
	return QString::fromUtf8(Ayu::UseRussian() ? ru : en);
}

} // namespace HqAi
