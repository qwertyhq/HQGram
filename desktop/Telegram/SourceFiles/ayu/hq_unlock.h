#pragma once

#include "base/basic_types.h"
#include "rpl/producer.h"

namespace Window {
class SessionController;
} // namespace Window

namespace AyuLock {

void CancelVerification();
[[nodiscard]] rpl::producer<> Cancelled();
void Verify(
	not_null<Window::SessionController*> controller,
	Fn<void()> success,
	Fn<void()> cancel = nullptr);

} // namespace AyuLock
