#include "ayu/ai/hq_ai_dialog_logic.h"

#include "ayu/ai/hq_ai_stream_text.h"
#include "ayu/ai/hq_ai_action.h"

#include <cassert>
#include <iostream>

int main() {
	assert(HqAi::DialogRepeatDelay(0, "stream_interrupted", 0, 0) == 1000);
	assert(HqAi::DialogRepeatDelay(503, "request_rejected", 0, 1) == 4000);
	assert(HqAi::DialogRepeatDelay(429, "rate_limit_exceeded", 7, 0) == 7000);
	assert(HqAi::DialogRepeatDelay(0, "sort_changed", 0, 0) == 1000);
	assert(!HqAi::DialogRepeatDelay(503, "request_rejected", 0, 2));
	assert(!HqAi::DialogRepeatDelay(429, "rate_limit_exceeded", 60, 0));
	assert(!HqAi::DialogRepeatDelay(429, "subscription_sharing_usage_limit_exceeded", 0, 0));
	assert(!HqAi::DialogRepeatDelay(429, "insufficient_quota", 0, 0));
	assert(!HqAi::DialogRepeatDelay(401, "request_rejected", 0, 0));
	assert(!HqAi::DialogRepeatDelay(0, "sign_in_required", 0, 0));
	using namespace HqAi;
	assert(StreamingMarkdown("**bold") == "**bold**");
	assert(StreamingMarkdown("`code") == "`code`");
	assert(StreamingMarkdown("[link](https:") == "[link]");
	assert(StreamingMarkdown("table\n| x |") == "table\n");
	assert(StreamingMarkdown("```cpp\n| x |") == "```cpp\n| x |");
	auto card = ActionCard();
	card.text = "private";
	card.snapshot = {{"source", "read secret"}};
	assert(ActionCard::restore(card.record()).state == ActionState::Expired);
	auto current = card;
	assert(card.unchanged(current));
	current.snapshot.insert("edit", 1);
	assert(!card.unchanged(current));
	auto writes = 0;
	assert(card.begin([&] { ++writes; return true; }));
	assert(!card.begin([&] { ++writes; return true; }));
	assert(writes == 1);
	auto restoredCard = ActionCard::restore(card.record());
	assert(restoredCard.state == ActionState::Unknown);
	assert(!restoredCard.begin([] { return true; }));
	assert(!QJsonDocument(card.record()).toJson().contains("secret"));
	card.edited = true;
	card.state = ActionState::Done;
	assert(card.output().contains("edited") && !card.output().contains("private"));
	auto failed = ActionCard();
	assert(!failed.begin([] { return false; }));
	assert(failed.state == ActionState::Failed);
	auto limit = ActionLimit();
	for (auto i = 0; i != 10; ++i) {
		assert(limit.accept({}));
	}
	assert(!limit.accept({}));
	auto flow = DialogFlow();
	flow.start();
	const auto first = flow.generation;
	for (auto i = 0; i != 30; ++i) {
		assert(flow.nextRound());
	}
	assert(!flow.nextRound());
	assert(flow.limited);
	flow.stop();
	assert(!flow.active(first));
	flow.start();
	assert(flow.active(flow.generation));
	assert(!flow.active(first));
	assert(flow.nextRound());
	assert(flow.rounds == 1);
	flow.stop();
	assert(!flow.nextRound());

	auto input = QJsonArray{
		QJsonObject{{"role", "user"}, {"content", "question"}},
		QJsonObject{{"type", "function_call"}, {"call_id", "c1"}},
		QJsonObject{{"type", "function_call_output"}, {"call_id", "c1"},
			{"output", QString(45000, QChar('a'))}},
		QJsonObject{{"type", "function_call"}, {"call_id", "c2"}},
		QJsonObject{{"type", "function_call_output"}, {"call_id", "c2"},
			{"output", QString(30000, QChar('b'))}},
	};
	TrimDialogInput(input, 50000);
	assert(DialogInputSize(input) <= 50000);
	assert(input.size() == 5);
	assert(input[2].toObject()["output"].toString() == DialogEarlierResult());
	assert(input[4].toObject()["output"].toString().size() == 30000);
	assert(input[2].toObject()["call_id"].toString() == "c1");
	TrimDialogInput(input, 1000);
	assert(DialogInputSize(input) <= 1000);
	assert(input[4].toObject()["output"].toString() == DialogEarlierResult());
	auto giant = QJsonArray{
		QJsonObject{{"role", "user"}, {"content", QString(210000, QChar('x'))}},
	};
	TrimDialogInput(giant, 200000);
	assert(DialogInputSize(giant) > 200000);
	auto oldTurns = QJsonArray{
		QJsonObject{{"role", "user"}, {"content", QString(100000, QChar('x'))}},
		QJsonObject{{"role", "assistant"}, {"content", QString(100000, QChar('x'))}},
		QJsonObject{{"role", "user"}, {"content", QString::fromLatin1("new request")}},
	};
	TrimDialogInput(oldTurns, 200000);
	assert(oldTurns.size() == 1);
	assert(oldTurns[0].toObject()["content"] == "new request");
	// A message in the middle of a turn: whole parts go, no result loses its call.
	auto middle = QJsonArray{
		QJsonObject{{"role", "user"}, {"content", QString(3000, QChar('x'))}},
		QJsonObject{{"type", "function_call"}, {"call_id", "c1"}},
		QJsonObject{{"type", "function_call_output"}, {"call_id", "c1"}, {"output", "one"}},
		QJsonObject{{"role", "user"}, {"content", "new details"}},
		QJsonObject{{"type", "function_call"}, {"call_id", "c2"}},
		QJsonObject{{"type", "function_call_output"}, {"call_id", "c2"}, {"output", "two"}},
	};
	TrimDialogInput(middle, 1000);
	assert(middle.size() == 3 && middle[0].toObject()["content"] == "new details");
	assert(middle[1].toObject()["call_id"] == "c2" && middle[2].toObject()["call_id"] == "c2");
	assert(BoundedDialogResult(QString(40001, QChar('a')), 40000).size() < 40000);
	assert(BoundedDialogResult(QString(40000, QChar('a')), 40000).size() == 40000);

	auto restored = QJsonArray{
		QJsonObject{{"mine", true}, {"text", "Please search"}},
		QJsonObject{{"mine", false}, {"text", "An answer"}},
	};
	const auto history = DialogStoredInput(restored);
	assert(history.size() == 2);
	assert(history[0].toObject()["role"] == "user");
	assert(history[1].toObject()["role"] == "assistant");
	assert(!QJsonDocument(history).toJson().contains("function_call_output"));
	assert(!QJsonDocument(history).toJson().contains("read_messages"));
	auto interrupted = QJsonArray();
	CancelDialogCalls(interrupted, QJsonArray{
		QJsonObject{{"call_id", "finished"}},
		QJsonObject{{"call_id", "pending"}},
	}, 1);
	assert(interrupted.size() == 1);
	assert(interrupted[0].toObject()["call_id"] == "pending");
	assert(interrupted[0].toObject()["output"].toString().startsWith("cancelled"));

	auto saved = QJsonArray();
	for (auto i = 0; i != 25; ++i) {
		RememberDialogConversation(saved, QJsonObject{
			{"id", QString::number(i)}, {"entries", restored},
		});
	}
	assert(saved.size() == 20);
	assert(saved[0].toObject()["id"] == "24");
	assert(saved[19].toObject()["id"] == "5");
	RememberDialogConversation(saved, QJsonObject{{"id", "8"}, {"entries", restored}});
	assert(saved.size() == 20);
	assert(saved[0].toObject()["id"] == "8");
	RememberDialogConversation(saved, QJsonObject{{"id", "8"}, {"entries", QJsonArray()}});
	assert(saved.size() == 19);
	std::cout << "dialog limits, permissions, cancellation and storage passed\n";
}
