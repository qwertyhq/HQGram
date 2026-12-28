#pragma once

#include "rpl/producer.h"

namespace Core {

void StartHQUpdates();
void CheckHQUpdate();
void ShowHQUpdate();
[[nodiscard]] rpl::producer<QString> HQUpdateButtonText();
[[nodiscard]] rpl::producer<QString> HQUpdateSettingsText();
[[nodiscard]] bool HQUpdatesEnabled();
void SetHQUpdatesEnabled(bool enabled);

} // namespace Core
