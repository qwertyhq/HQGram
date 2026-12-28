#pragma once

#include "rpl/producer.h"

namespace Ayu {

[[nodiscard]] bool NewsShown();
void SetNewsShown(bool shown);
[[nodiscard]] rpl::producer<bool> NewsShownValue();

} // namespace Ayu
