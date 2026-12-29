#pragma once

#include "ui/text/text_entity.h"

namespace Window { class SessionController; }

namespace HqAi {

void ShareAnswer(
	not_null<Window::SessionController*> controller,
	TextWithEntities text,
	bool saved);

} // namespace HqAi
