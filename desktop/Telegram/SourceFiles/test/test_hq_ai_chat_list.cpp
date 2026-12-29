#include "ayu/ai/hq_ai_chat_list_logic.h"

#include <cassert>
#include <initializer_list>

int main() {
	using namespace HqAi;
	auto count = 0;
	for (const auto page : { 100, 100, 150 }) {
		count += page;
		assert(NextListStep(count, count == 350, false, 200, 0) == ListStep::More);
	}
	assert(NextListStep(count + 50, true, true, 600, 0) == ListStep::Complete);
	assert(NextListStep(0, true, true, 600, 0) == ListStep::Complete);
	assert(NextListStep(200, false, false, 15000, 0) == ListStep::More);
	assert(NextListStep(200, false, false, 59999, 0) == ListStep::More);
	assert(NextListStep(200, false, false, 60000, 0) == ListStep::Partial);
	assert(NextListStep(350, true, true, 60000, 0) == ListStep::Complete);
	assert(NextListStep(200, false, false, 400, 30000) == ListStep::More);
	assert(NextListStep(200, false, false, 400, 61000) == ListStep::Partial);
	assert(NextListStep(5000, false, true, 400, 0) == ListStep::Partial);
	assert(NextListStep(5000, true, true, 400, 0) == ListStep::Complete);
	assert(NextListStep(5001, true, true, 400, 0) == ListStep::Partial);
	auto progress = ListProgress();
	progress.observe(100, 0, 0);
	assert(progress.idle(14000) == 14000);
	progress.observe(200, 14000, 0);
	assert(progress.idle(16000) == 2000);
	progress.observe(200, 20000, 10000);
	assert(progress.idle(20000) == 0);
	progress.observe(200, 29999, 1);
	progress.observe(200, 30000, 0);
	assert(progress.idle(30000) == 1);
	progress.observe(350, 30000, 0);
	assert(NextListStep(350, false, false, 40000, 0, progress.idle(40000)) == ListStep::More);
	assert(NextListStep(350, false, false, 45000, 0, progress.idle(45000)) == ListStep::Partial);
	progress = {};
	progress.observe(350, 0, 0);
	assert(NextListStep(350, false, false, 0, 0, progress.idle(0)) == ListStep::More);
	for (auto page = 1; page <= 50; ++page) {
		progress.observe(page * 100, page * 1000, 0);
		assert(NextListStep(page * 100, page == 50, page == 50,
			page * 1000, 0, progress.idle(page * 1000))
			== (page == 50 ? ListStep::Complete : ListStep::More));
	}
	progress.observe(5000, 59000, 0);
	assert(NextListStep(5000, true, true, 59000, 0, progress.idle(59000)) == ListStep::Complete);
}
