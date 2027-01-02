#pragma once

#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QMap>
#include <QtCore/QSet>
#include <QtCore/QString>

#include <algorithm>

namespace HqAi {

struct DialogFlow {
	int generation = 0;
	int rounds = 0;
	int repeated = 0;
	bool running = false;
	bool limited = false;

	void start() {
		++generation;
		rounds = repeated = 0;
		running = true;
		limited = false;
	}
	void stop() {
		++generation;
		running = false;
	}
	[[nodiscard]] bool active(int value) const {
		return running && generation == value;
	}
	[[nodiscard]] bool nextRound() {
		if (!running) {
			return false;
		} else if (rounds == 30) {
			limited = true;
			running = false;
			return false;
		}
		++rounds;
		return true;
	}
};

/** Milliseconds before the failed round may go again, zero when that would not help. */
[[nodiscard]] inline int DialogRepeatDelay(
		int status,
		const QString &code,
		int retryAfter,
		int repeated) {
	if (repeated >= 2 || retryAfter > 20
		|| code.contains("usage_limit") || code.contains("quota")) {
		return 0;
	}
	const auto temporary = status == 429 || status >= 500
		|| (!status && code == "request_rejected")
		|| code == "network_error" || code == "stream_interrupted"
		|| code == "response_empty"
		|| code == "sort_changed" // A message has gone while the round was on its way.
		|| code == "server_error" || code == "response_failed"
		|| code == "response_error" || code == "rate_limit_exceeded"
		|| code == "server_is_overloaded" || code == "slow_down";
	return temporary ? std::max(repeated ? 4000 : 1000, retryAfter * 1000) : 0;
}

inline void CancelDialogCalls(
		QJsonArray &input,
		const QJsonArray &calls,
		int first) {
	for (auto i = first; i < calls.size(); ++i) {
		input.append(QJsonObject{
			{ "type", "function_call_output" },
			{ "call_id", calls[i].toObject()["call_id"] },
			{ "output", "cancelled: the owner stopped this request." },
		});
	}
}

inline void TrimDialogConversations(
		QJsonArray &saved,
		const QSet<QString> &active = {}) {
	auto regular = 0;
	auto digests = QMap<QString, int>();
	for (auto i = 0; i < saved.size(); ++i) {
		const auto id = saved[i].toObject()["id"].toString();
		if (active.contains(id)) {
			continue;
		}
		const auto excess = id.startsWith("digest:")
			? (++digests[id.section(':', 1, 1)] > 30)
			: (++regular > 20);
		if (excess) {
			saved.removeAt(i--);
		}
	}
}

inline void RememberDialogConversation(
		QJsonArray &saved,
		const QJsonObject &conversation,
		const QSet<QString> &active = {}) {
	for (auto i = 0; i != saved.size(); ++i) {
		if (saved[i].toObject()["id"] == conversation["id"]) {
			saved.removeAt(i);
			break;
		}
	}
	if (!conversation["entries"].toArray().isEmpty()) {
		saved.prepend(conversation);
	}
	TrimDialogConversations(saved, active);
}

[[nodiscard]] inline QString DialogEarlierResult() {
	return QString::fromUtf8("Read earlier. Read again if needed.");
}

[[nodiscard]] inline QString DialogGoneResult() {
	return QString::fromLatin1(
		"Changed or no longer available. Read again if needed.");
}

[[nodiscard]] inline qsizetype DialogInputSize(const QJsonArray &input) {
	return QString::fromUtf8(QJsonDocument(input).toJson(
		QJsonDocument::Compact)).size();
}

inline bool TrimDialogInput(QJsonArray &input, qsizetype maximum) {
	const auto original = DialogInputSize(input);
	auto size = original;
	for (auto i = 0; i != input.size() && size > maximum; ++i) {
		auto item = input[i].toObject();
		if (item["type"].toString() != QString::fromLatin1("function_call_output")) {
			continue;
		}
		const auto output = item["output"].toString();
		if (output.size() <= DialogEarlierResult().size()) {
			continue;
		}
		item["output"] = DialogEarlierResult();
		input[i] = item;
		size = DialogInputSize(input);
	}
	while (size > maximum) {
		auto next = 1;
		while (next < input.size()
			&& input[next].toObject()["role"] != QString::fromLatin1("user")) {
			++next;
		}
		if (next == input.size()) {
			break;
		}
		while (next--) {
			input.removeFirst();
		}
		size = DialogInputSize(input);
	}
	return size < original;
}

[[nodiscard]] inline QString BoundedDialogResult(QString output, int limit) {
	return output.size() <= limit
		? output
		: QString::fromLatin1("Result too large. Read a shorter period.");
}

[[nodiscard]] inline QJsonArray DialogStoredInput(const QJsonArray &entries) {
	auto input = QJsonArray();
	for (const auto &value : entries) {
		const auto entry = value.toObject();
		const auto text = entry["text"].toString();
		if (!text.isEmpty() || entry["mine"].toBool()) {
			input.append(QJsonObject{
				{ "role", entry["mine"].toBool() ? "user" : "assistant" },
				{ "content", text },
			});
		}
	}
	return input;
}

} // namespace HqAi
