#include "ayu/hq_lock_policy.h"

#include <cassert>

int main() {
	using namespace AyuLock;
	constexpr auto kGrace = Policy::kGrace;
	auto a = Policy();
	auto b = Policy();
	a.lock(10);
	assert(a.closed(10, 0) && !b.closed(10, 0));
	a.open(10, 0);
	assert(!a.closed(10, 1));
	a.leave(10, 1);
	assert(a.closed(10, 1));

	// Five minutes, coming back in time stops the countdown.
	a.delay = Delay::FiveMinutes;
	a.open(10, 0);
	a.leave(10, 5);
	assert(!a.closed(10, 4 + kGrace));
	assert(a.closed(10, 5 + kGrace));
	a.open(10, 0);
	a.leave(10, 6);
	a.track(10, true, 100);
	assert(!a.closed(10, 2 * kGrace));
	a.leave(10, 200);
	a.track(10, true, 200 + kGrace);
	assert(a.closed(10, 200 + kGrace));
	assert(a.expire(200 + kGrace) && !a.expire(200 + kGrace));

	// Closes only when minimised.
	a.delay = Delay::Minimize;
	a.open(10, 0);
	a.leave(10, 3);
	assert(!a.closed(10, 2 * kGrace));
	a.minimise(4, [](Policy::Id) { return true; });
	assert(!a.closed(10, 5));
	a.minimise(5, [](Policy::Id) { return false; });
	assert(a.closed(10, 5));

	// Five minutes survive minimising, the other modes close at once.
	a.delay = Delay::FiveMinutes;
	a.open(10, 0);
	a.minimise(7, [](Policy::Id) { return false; });
	assert(!a.closed(10, 6 + kGrace) && a.closed(10, 7 + kGrace));
	a.delay = Delay::Immediate;
	a.open(10, 0);
	a.minimise(8, [](Policy::Id) { return false; });
	assert(a.closed(10, 8));

	// A chat that is not on the screen any more is closed without a call.
	a.open(10, 1000);
	a.track(10, true, 1500);
	a.track(10, false, 1500 + Policy::kGoneAfter - 1);
	assert(!a.closed(10, 2000));
	a.track(10, false, 1500 + Policy::kGoneAfter);
	assert(a.closed(10, 2000));
	// It may take a while to load before it is shown for the first time.
	a.open(10, 1000);
	a.track(10, false, 1000 + Policy::kNeverShownAfter - 1);
	assert(!a.closed(10, 1000));
	a.track(10, false, 1000 + Policy::kNeverShownAfter);
	assert(a.closed(10, 1000));

	assert(a.migrate(10, 11));
	assert(!a.migrate(10, 11));
	assert(a.closed(10, 1) && a.closed(11, 1));
	a.open(11, 1);
	a.passcodeChanged(true);
	assert(a.closed(11, 1));
	a.passcodeChanged(false);
	assert(!a.closed(11, 1));

	// An unreadable list: each chat opens with the code, a change starts anew.
	b.failed = true;
	assert(b.closed(10, 1) && b.closed(42, 1));
	b.open(10, 1);
	assert(!b.closed(10, 1) && b.closed(42, 1));
	b.leave(10, 2);
	assert(b.closed(10, 2));
	b.recover();
	b.lock(42);
	assert(!b.closed(10, 3) && b.closed(42, 3));
	b.recover();
	assert(b.closed(42, 3));
	b.unlock(42);
	assert(!b.closed(42, 3));
}
