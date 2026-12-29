#include "ayu/ai/hq_ai_action_send_logic.h"

#include <cassert>

int main() {
	using namespace HqAi;
	const auto now = QDateTime(QDate(2026, 12, 29), QTime(13, 0));
	const auto base = QJsonObject{{"chat", "c1"}, {"text", ""},
		{"reply_to", QJsonValue()}, {"at", QJsonValue()}, {"attachments", QJsonArray{2, 1}}};
	const auto parsed = ParseSendAction("send_message", base, now);
	assert(parsed.error.isEmpty() && parsed.attachments == std::vector<int>({2, 1}));
	for (const auto &attachments : {QJsonArray{0}, QJsonArray{-1}, QJsonArray{6},
			QJsonArray{1.5}, QJsonArray{1e15}, QJsonArray{"1"}, QJsonArray{true},
			QJsonArray{QJsonValue()}, QJsonArray{1, 1}, QJsonArray{1, 2, 3, 4, 5, 1}}) {
		auto bad = base;
		bad["attachments"] = attachments;
		assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
	}
	for (const auto &attachments : {QJsonValue(), QJsonValue(true), QJsonValue("1")}) {
		auto bad = base;
		bad["attachments"] = attachments;
		assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
	}
	auto without = base;
	without.remove("attachments");
	assert(!ParseSendAction("send_message", without, now).error.isEmpty());
	auto noFiles = base;
	noFiles["attachments"] = QJsonArray();
	assert(!ParseSendAction("send_message", noFiles, now).error.isEmpty());
	noFiles["text"] = "hello";
	assert(ParseSendAction("send_message", noFiles, now).error.isEmpty());
	auto remind = QJsonObject{{"text", "hello"}, {"at", "2026-12-30T09:00"}};
	assert(ParseSendAction("remind", remind, now).error.isEmpty());
	remind["attachments"] = QJsonArray{1};
	assert(!ParseSendAction("remind", remind, now).error.isEmpty());

	auto first = FileAttachment();
	first.id = "first";
	first.name = "a.txt";
	first.data = "a";
	first.size = 1;
	auto second = first;
	second.id = "second";
	second.name = "b.txt";
	auto files = std::vector<FileAttachment>{first, second};
	assert(SelectSendFiles(parsed.attachments, files).isEmpty());
	assert(files.size() == 2 && files[0].id == "second" && files[1].id == "first");
	assert(!SelectSendFiles({3}, files).isEmpty());
	files = {first, second};
	files[1].data.clear();
	assert(!SelectSendFiles({2}, files).isEmpty());
	files = {first, second};
	assert(SelectSendFiles({1}, files).isEmpty() && files.size() == 1);
	files = {first, second};
	assert(SelectSendFiles({}, files).isEmpty() && files.empty());
}
