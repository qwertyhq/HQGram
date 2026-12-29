#include "ayu/hq_rotation_policy.h"

#include <cassert>
#include <string>

int main() {
	using namespace AyuRotation;
	assert(ValidInterval(1800));
	assert(ValidInterval(3600));
	assert(ValidInterval(10800));
	assert(ValidInterval(21600));
	assert(ValidInterval(86400));
	assert(!ValidInterval(1799));
	assert(ValidInterval(7200));
	assert(ValidInterval(7 * 86400));
	assert(!ValidInterval(7 * 86400 + 60));
	assert(!ValidInterval(-1));
	assert(NextIndex(0, -1, false, 0) == -1);
	assert(NextIndex(3, -1, false, 0) == 0);
	assert(NextIndex(3, 0, false, 0) == 1);
	assert(NextIndex(3, 2, false, 0) == 0);
	assert(NextIndex(1, 0, true, 123) == 0);
	assert(NextIndex(3, 2147483647, false, 0) == 0);
	for (auto previous = 0; previous < 4; ++previous) {
		for (auto random = 0; random < 256; ++random) {
			const auto index = NextIndex(4, previous, true, random);
			assert(index >= 0 && index < 4);
			assert(index != previous);
		}
	}
	auto schedule = Schedule();
	assert(schedule.interval == 10800);
	schedule.completed(100);
	assert(!schedule.due(10899));
	assert(schedule.due(10900));
	schedule.flood(100, 40000);
	assert(schedule.interval == 21600);
	assert(schedule.next == 40100);
	schedule.flood(40100, 1);
	assert(schedule.interval == 43200);
	assert(schedule.next == 83300);
	schedule.restarted(40100, 70000);
	assert(schedule.next == 83300);
	schedule.restarted(0, 90000);
	assert(schedule.next == 90000);
	schedule.restarted(0, 0);
	assert(schedule.next == 0);

	auto bio = Ownership<std::string>("before");
	assert(bio.accepts("before"));
	assert(!bio.accepts("phone"));
	bio.prepare("automatic");
	assert(bio.accepts("before"));
	assert(bio.accepts("automatic"));
	assert(!bio.accepts("phone"));
	bio.commit();
	assert(bio.expected == "automatic");
	assert(bio.original == "before");
	assert(!bio.accepts("before"));
	assert(bio.accepts("automatic"));
	bio.prepare(bio.original);
	assert(bio.accepts("automatic"));
	assert(bio.accepts("before"));
	bio.commit();
	assert(bio.expected == "before");

	auto otherAccount = Ownership<std::string>("second");
	assert(otherAccount.original == "second");
	assert(!otherAccount.accepts(bio.original));
	auto pendingBeforeRestart = Ownership<std::string>("original");
	pendingBeforeRestart.prepare("next");
	auto restored = pendingBeforeRestart;
	assert(restored.accepts("original"));
	assert(restored.accepts("next"));
	assert(!restored.accepts("another device"));
	restored.reconcile("original");
	assert(!restored.pending);
	assert(!restored.accepts("next"));
}
