#include "ayu/hq_story_privacy.h"

#include <cassert>
#include <vector>

int main() {
	auto firstAccount = Ayu::StoryPrivacy();
	assert(firstAccount.canRead(10, false));
	assert(firstAccount.canView(10, 4, false));
	firstAccount.remember(10, 4);
	assert(!firstAccount.canRead(10, false));
	assert(!firstAccount.canView(10, 4, false));
	assert(firstAccount.canView(10, 5, false));
	assert(firstAccount.canRead(11, false));
	assert(!firstAccount.canRead(11, true));
	assert(!firstAccount.canView(11, 5, true));
	firstAccount.remember(10, 4);
	assert(firstAccount.hidden().at(10).size() == 1);
	const auto restored = Ayu::StoryPrivacy(firstAccount.hidden());
	assert(!restored.canRead(10, false));
	assert(!restored.canView(10, 4, false));
	assert(restored.canView(10, 5, false));
	const auto secondAccount = Ayu::StoryPrivacy();
	assert(secondAccount.canRead(10, false));
	assert(secondAccount.canView(10, 4, false));
	firstAccount.remember(10, 0);
	firstAccount.remember(0, 5);
	assert(firstAccount.hidden().size() == 1);
	assert(firstAccount.hidden().at(10).size() == 1);
	const auto pendingBeforeHide = std::vector<int>{ 3, 4, 5 };
	auto allowedAfterDisabling = std::vector<int>();
	for (const auto id : pendingBeforeHide) {
		if (firstAccount.canView(10, id, false)) {
			allowedAfterDisabling.push_back(id);
		}
	}
	assert((allowedAfterDisabling == std::vector<int>{ 3, 5 }));
	assert(!firstAccount.canRead(10, false));
	for (auto id = 1; id != 100; ++id) {
		if (id % 3 == 0) {
			firstAccount.remember(12, id);
		}
	}
	for (auto id = 1; id != 100; ++id) {
		assert(firstAccount.canView(12, id, false) == (id % 3 != 0));
	}
	assert(!firstAccount.canRead(12, false));
}
