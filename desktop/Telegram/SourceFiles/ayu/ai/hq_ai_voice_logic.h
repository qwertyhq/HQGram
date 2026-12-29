#pragma once

#include <QtCore/QString>

namespace HqAi {

struct VoiceConditions {
	bool available = false;
	bool call = false;
	bool recording = false;
	bool model = false;
	bool microphone = false;
	bool denied = false;
};

enum class VoiceCheck {
	Unavailable,
	Call,
	Recording,
	Download,
	Denied,
	Permission,
	Ready,
};

// The first thing that stands between the microphone button and the recording.
[[nodiscard]] inline VoiceCheck CheckVoice(const VoiceConditions &now) {
	return !now.available
		? VoiceCheck::Unavailable
		: now.call
		? VoiceCheck::Call
		: now.recording
		? VoiceCheck::Recording
		: !now.model
		? VoiceCheck::Download
		: now.denied
		? VoiceCheck::Denied
		: !now.microphone
		? VoiceCheck::Permission
		: VoiceCheck::Ready;
}

enum class VoiceSend {
	Send,
	Stop,
	Record,
};

struct VoiceComposer {
	bool content = false;
	bool busy = false;
	bool available = false;
	bool dictating = false;
	bool paused = false;
};

struct VoiceButtons {
	VoiceSend send = VoiceSend::Send;
	bool microphone = false;

	friend inline bool operator==(VoiceButtons, VoiceButtons) = default;
};

// The native bar takes Enter only while the send button is a microphone.
[[nodiscard]] inline VoiceButtons ChooseVoiceButtons(const VoiceComposer &now) {
	return {
		.send = now.dictating
			? (now.paused ? VoiceSend::Send : VoiceSend::Record)
			: now.content
			? VoiceSend::Send
			: now.busy
			? VoiceSend::Stop
			: now.available
			? VoiceSend::Record
			: VoiceSend::Send,
		.microphone = now.available && (now.content || now.busy),
	};
}

// What to put after the typed text, so that it is not glued to the words.
[[nodiscard]] inline QString VoiceAddition(
		const QString &typed,
		const QString &words) {
	const auto text = words.trimmed();
	return (text.isEmpty() || typed.isEmpty() || typed.back().isSpace())
		? text
		: (QChar(' ') + text);
}

} // namespace HqAi
