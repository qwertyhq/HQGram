#include "ayu/hq_locked_export_policy.h"

#include <cassert>
#include <thread>

int main() {
	auto policy = AyuLock::ExportFilter();
	assert(policy.closed(10));
	policy.set({ { 10, 20 }, false });
	assert(policy.closed(10));
	assert(!policy.closed(30));
	const auto snapshot = policy.snapshot();
	policy.set({ { 40 }, true });
	assert(policy.closed(10));
	assert(!policy.closed(40));
	assert(policy.closed(30));
	assert(!policy.closed(0));
	assert(snapshot->closed(10));
	assert(!snapshot->closed(30));
	policy.set({ { 10 }, false });
	auto worker = std::thread([&] {
		for (auto i = 0; i != 10000; ++i) {
			const auto now = policy.snapshot();
			assert(now->closed(10) != now->closed(20));
		}
	});
	for (auto i = 0; i != 10000; ++i) {
		policy.set({ { std::uint64_t(i % 2 ? 10 : 20) }, bool(i % 3) });
	}
	worker.join();
}
