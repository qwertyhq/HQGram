#include "ayu/ai/hq_ai_mascot.h"

#include <cassert>

int main() {
	using namespace HqAi;
	using Pose = MascotPose;
	assert(ChooseMascotPose({ .conversationChanged = true }) == Pose::Hello);
	assert(ChooseMascotPose({ .finished = true, .conversationChanged = true }) == Pose::Hello);
	assert(ChooseMascotPose({ .working = true }) == Pose::Think);
	assert(ChooseMascotPose({ .working = true, .waiting = true }) == Pose::Hello);
	assert(ChooseMascotPose({ .failed = true }) == Pose::Sorry);
	assert(ChooseMascotPose({ .finished = true }) == Pose::Happy);
	assert(ChooseMascotPose({ .working = true, .finished = true }) == Pose::Think);
	assert(ChooseMascotPose({ .working = true, .failed = true }) == Pose::Think);
	assert(ChooseMascotPose({ .finished = false }) == Pose::Hello); // Stopped.
	assert(ChooseMascotPose({ .failed = true, .finished = true }) == Pose::Sorry);
	assert(MascotIndex("") == MascotIndex("planet"));
	assert(MascotIndex("unknown") == MascotIndex("planet"));
	for (auto i = 0; i != std::size(kMascots); ++i) {
		assert(MascotIndex(kMascots[i].id) == i);
	}
}
