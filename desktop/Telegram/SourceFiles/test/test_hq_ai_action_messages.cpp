#include "ayu/ai/hq_ai_action_messages_logic.h"

#include <cassert>

int main() {
	using namespace HqAi;
	assert(ValidMessageChange("react", 20, true, false));
	assert(ValidMessageChange("pin", 1, false, true));
	assert(ValidMessageChange("unpin", 1, false, false));
	assert(ValidMessageChange("save", 1, false, false));
	assert(ValidMessageChange("unreact", 1, false, false));
	assert(!ValidMessageChange("react", 21, true, false));
	assert(!ValidMessageChange("react", 0, true, false));
	assert(!ValidMessageChange("gift", 1, false, false));
	assert(!ValidMessageChange("react", 1, false, false));
	assert(!ValidMessageChange("unreact", 1, true, false));
	assert(!ValidMessageChange("unpin", 1, false, true));
	assert(EditMessageAllowed(true, true, 4096));
	assert(!EditMessageAllowed(false, true, 10));
	assert(!EditMessageAllowed(true, false, 10));
	assert(!EditMessageAllowed(true, true, 0));
	assert(!EditMessageAllowed(true, true, 4097));
	assert(KnownMessageNumber(1, 3));
	assert(KnownMessageNumber(3, 3));
	assert(!KnownMessageNumber(0, 3));
	assert(!KnownMessageNumber(4, 3));
	assert(!KnownMessageNumber(1.5, 3));
	assert(!KnownMessageNumber(-1, 3));
	assert(MessageActionAllowed(true, true, true, false));
	assert(!MessageActionAllowed(false, true, true, false));
	assert(!MessageActionAllowed(true, false, true, false));
	assert(!MessageActionAllowed(true, true, false, false));
	assert(!MessageActionAllowed(true, true, true, true));
	assert(DeleteForEveryone(true, true, false));
	assert(!DeleteForEveryone(true, false, false));
	assert(!DeleteForEveryone(false, true, false));
	assert(DeleteForEveryone(false, false, true));
}
