#include "ayu/hq_typing_policy.h"

#include <cassert>

int main() {
	using namespace AyuTyping;
	auto policy = Policy();
	assert(policy.set(1, Action::Typing, Duration::Hour, 100));
	assert(policy.takeDue(1, 100));
	assert(!policy.takeDue(1, 5099));
	assert(policy.takeDue(1, 5100));
	assert(policy.set(1, Action::Voice, Duration::QuarterHour, 5200));
	assert(!policy.takeDue(1, 5200));
	assert(policy.takeDue(1, 10100));
	assert(policy.get(1)->action == Action::Voice);
	assert(policy.set(2, Action::Round, Duration::UntilOff, 100));
	assert(policy.set(3, Action::Sticker, Duration::UntilOff, 100));
	assert(!policy.set(4, Action::Typing, Duration::Hour, 100));
	assert(policy.size() == 3);
	assert(policy.expired(1, 905200));
	assert(!policy.expired(1, 905199));
	assert(!policy.expired(2, 100000000));
	assert(policy.set(1, Action::Off, Duration::Hour, 10500));
	assert(!policy.get(1));
	assert(policy.set(1, Action::Typing, Duration::Hour, 10500));
	assert(!policy.takeDue(1, 10500));
	assert(policy.takeDue(1, 15100));
	policy.stop(1);
	assert(!policy.get(1));
	assert(policy.set(4, Action::Typing, Duration::Hour, 20000));
	assert(policy.get(4)->until == 3620000);
	policy.clear();
	assert(policy.size() == 0);
	assert(!policy.takeDue(99, 123));
	assert(!policy.set(9, Action(99), Duration::Hour, 0));
	assert(!policy.set(9, Action::Typing, Duration(99), 0));
}
