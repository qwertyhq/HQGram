#include "ayu/ai/hq_ai_button.h"

#include <cassert>
#include <iostream>

int main() {
	auto state = HqAi::ButtonState{
		.enabled = true,
		.allowed = true,
		.empty = true,
		.composeVisible = true,
		.enoughWidth = true,
	};
	assert(HqAi::ButtonVisible(state));
	for (auto index = 0; index != 7; ++index) {
		auto blocked = state;
		switch (index) {
		case 0: blocked.enabled = false; break;
		case 1: blocked.allowed = false; break;
		case 2: blocked.empty = false; break;
		case 3: blocked.composeVisible = false; break;
		case 4: blocked.recording = true; break;
		case 5: blocked.editing = true; break;
		case 6: blocked.enoughWidth = false; break;
		}
		assert(!HqAi::ButtonVisible(blocked));
	}
	std::cout << "AI button policy tests passed\n";
}
