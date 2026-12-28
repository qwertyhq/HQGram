#include "ayu/hq_online_policy.h"

#include <cassert>

int main() {
	using Ayu::Online::Eligible;
	constexpr auto now = std::int64_t(1900000000);
	assert(Eligible(true, false, false, true, now + 30, now));
	assert(Eligible(false, true, false, true, now + 30, now));
	assert(Eligible(true, true, false, true, now + 30, now));
	assert(!Eligible(false, false, false, true, now + 30, now));
	assert(!Eligible(true, true, true, true, now + 30, now));
	assert(!Eligible(true, true, false, false, now + 30, now));
	assert(!Eligible(true, true, false, true, now, now));
	assert(!Eligible(true, true, false, true, now - 1, now));
	assert(!Eligible(true, true, false, true, 0, now));
	assert(!Eligible(true, true, false, false, 0, now));
}
