#include "ayu/hq_lock_storage.h"

#include <cassert>

int main() {
	using namespace AyuLock;
	auto original = Policy();
	original.delay = Delay::FiveMinutes;
	original.locked = { 7, 42, 0x2000000000001ULL };
	original.open(42, 0);
	const auto bytes = Encode(original, 5000000001ULL);
	auto restored = Policy();
	Decode(restored, bytes, 5000000001ULL);
	assert(!restored.failed);
	assert(restored.delay == original.delay);
	assert(restored.locked == original.locked);
	assert(restored.closed(42, 0));
	auto other = Policy();
	Decode(other, bytes, 5000000002ULL);
	assert(other.failed && other.closed(1, 0));
	auto empty = Policy();
	Decode(empty, QByteArray(), 7);
	assert(!empty.failed && !empty.closed(7, 0));
	for (auto i = 1; i < bytes.size(); ++i) {
		auto broken = Policy();
		Decode(broken, bytes.left(i), 5000000001ULL);
		assert(broken.failed && broken.closed(123, 0));
	}
}
