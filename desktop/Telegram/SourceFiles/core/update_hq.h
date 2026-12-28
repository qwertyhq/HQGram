#pragma once

namespace Core {

void StartHQUpdates();
void CheckHQUpdate();
[[nodiscard]] bool HQUpdatesEnabled();
void SetHQUpdatesEnabled(bool enabled);

} // namespace Core
