#include "ayu/features/archive/hq_archive_rules.h"

#include <cassert>
#include <iostream>

int main() {
	using namespace Ayu::Archive;
	assert(SavesCategory(true, Rule::Default));
	assert(!SavesCategory(false, Rule::Default));
	assert(SavesCategory(false, Rule::Enabled));
	assert(!SavesCategory(true, Rule::Disabled));
	assert(ValidLimit(0));
	assert(ValidLimit(300));
	assert(ValidLimit(16 * 1024));
	assert(!ValidLimit(-1));
	assert(!ValidLimit(299));
	assert(!ValidLimit(16 * 1024 + 1));
	assert(EvictionBytes(21, 0) == 0);
	assert(EvictionBytes(21, 10) == 11);
	assert(EvictionBytes(9, 10) == 0);
	assert(EvictionBytes(10, 10) == 0);
	std::cout << "Archive policy tests passed\n";
}
