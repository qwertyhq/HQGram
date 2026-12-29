#include "ayu/ai/hq_ai_voice_logic.h"

#include <cassert>

int main() {
	using namespace HqAi;

	// Nothing is asked and nothing is recorded until all is in place.
	auto now = VoiceConditions();
	assert(CheckVoice(now) == VoiceCheck::Unavailable);
	now = { .available = true, .model = true, .microphone = true };
	assert(CheckVoice(now) == VoiceCheck::Ready);
	now.call = true;
	assert(CheckVoice(now) == VoiceCheck::Call);
	now.recording = true;
	assert(CheckVoice(now) == VoiceCheck::Call);
	now.call = false;
	assert(CheckVoice(now) == VoiceCheck::Recording);
	now = { .available = true };
	assert(CheckVoice(now) == VoiceCheck::Download);
	now.denied = true;
	assert(CheckVoice(now) == VoiceCheck::Download);
	now.model = true;
	assert(CheckVoice(now) == VoiceCheck::Denied);
	now.denied = false;
	assert(CheckVoice(now) == VoiceCheck::Permission);
	now.available = false;
	assert(CheckVoice(now) == VoiceCheck::Unavailable);

	// An empty field: the microphone, or Stop while the answer is written.
	using Buttons = VoiceButtons;
	auto composer = VoiceComposer{ .available = true };
	assert((ChooseVoiceButtons(composer) == Buttons{ VoiceSend::Record, false }));
	composer.busy = true;
	assert((ChooseVoiceButtons(composer) == Buttons{ VoiceSend::Stop, true }));
	composer.content = true;
	assert((ChooseVoiceButtons(composer) == Buttons{ VoiceSend::Send, true }));
	composer.busy = false;
	assert((ChooseVoiceButtons(composer) == Buttons{ VoiceSend::Send, true }));

	// The bar records with the microphone and sends the paused text.
	composer.dictating = true;
	assert(ChooseVoiceButtons(composer).send == VoiceSend::Record);
	composer.busy = true;
	composer.content = false;
	assert(ChooseVoiceButtons(composer).send == VoiceSend::Record);
	composer.paused = true;
	assert(ChooseVoiceButtons(composer).send == VoiceSend::Send);

	// Without a microphone nothing offers to dictate.
	composer = {};
	assert((ChooseVoiceButtons(composer) == Buttons{ VoiceSend::Send, false }));
	composer.busy = true;
	assert((ChooseVoiceButtons(composer) == Buttons{ VoiceSend::Stop, false }));
	composer.content = true;
	assert((ChooseVoiceButtons(composer) == Buttons{ VoiceSend::Send, false }));

	// The words go after the typed text and are not glued to it.
	assert(VoiceAddition("", " hello ") == "hello");
	assert(VoiceAddition("Tell me", "about it") == " about it");
	assert(VoiceAddition("Tell me ", "about it") == "about it");
	assert(VoiceAddition("Tell me\n", "about it") == "about it");
	assert(VoiceAddition("Tell me", " \n").isEmpty());
	assert(VoiceAddition("", "").isEmpty());
}
