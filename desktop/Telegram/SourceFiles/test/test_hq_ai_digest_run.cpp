#include "ayu/ai/hq_ai_digest_run_logic.h"

#include <QtCore/QElapsedTimer>

#include <cassert>
#include <iostream>

int main() {
	using namespace HqAi;
	assert(DigestSince(0, 100000) == 13600);
	assert(DigestSince(90000, 100000) == 90000);
	assert(DigestSince(110000, 100000) == 100000);
	const auto run = QJsonObject{{"attempt", 100000}, {"_once", false}};
	const auto last = DigestLastSecond(run, 100012);
	assert(last == 99999 && DigestSince(last, 110000) + 1 == 100000);
	assert(DigestLastSecond({{"attempt", 100000}, {"_once", true}}, 100012) == 100012);
	assert(DigestSourceAllowed(true, true, true, false));
	assert(DigestSourceAllowed(true, true, false, true));
	assert(!DigestSourceAllowed(false, true, true, true));
	assert(!DigestSourceAllowed(true, false, true, true));
	assert(!DigestSourceAllowed(true, true, false, false));
	auto candidates = std::vector<DigestCandidate>();
	for (auto i = 0; i != 100; ++i) {
		candidates.push_back({QString::number(i), 200 + i, i >= 60, true});
	}
	candidates.push_back({"closed", 1000, true, false});
	candidates.push_back({"no-news", 99, true, true});
	const auto chosen = SelectDigestChats(candidates, 100);
	assert(chosen.chats.size() == 100 && chosen.noNew == 1 && chosen.omitted == 0);
	assert(chosen.chats.front() == "99" && chosen.chats.back() == "0");
	for (const auto &id : chosen.chats) assert(id != "closed");
	assert(SelectDigestChats({}, 100).chats.empty());

	auto chats = QJsonArray();
	for (auto i = 1; i <= 4; ++i) {
		chats.append(QJsonObject{{"chat", QString("c%1").arg(i)},
			{"messages", QJsonArray{QJsonObject{{"number", i}, {"text", QString(100, 'x')}}}}});
	}
	const auto packed = PackDigestChats(chats, 400);
	assert(packed.batches.size() == 2 && packed.omittedMessages == 0 && packed.omittedChats == 0);
	for (const auto &batch : packed.batches) assert(DigestJsonSize(batch) <= 400);
	const auto large = QJsonArray{QJsonObject{{"chat", "c1"},
		{"messages", QJsonArray{QJsonObject{{"number", 1}, {"text", QString(2000, 'x')}},
			QJsonObject{{"number", 2}, {"text", "newest"}}}}}};
	const auto trimmed = PackDigestChats(large, 200);
	assert(trimmed.omittedMessages == 1 && trimmed.batches.size() == 1);
	assert(trimmed.batches[0][0].toObject()["messages"].toArray()[0].toObject()["number"] == 2);
	assert(PackDigestChats(large, 10).omittedChats == 1);

	assert(kDigestChatLimit == 500 && kDigestMessageLimit == 1000);
	auto repeated = QJsonArray();
	for (auto topic = 1; topic != 4; ++topic) {
		auto messages = QJsonArray();
		for (auto number = 1; number != 8; ++number) {
			messages.append(QJsonObject{{"number", topic * 10 + number},
				{"text", QString(100, 'x')}});
		}
		repeated.append(QJsonObject{{"chat", "c1"}, {"topic", QString::number(topic)},
			{"title", "Group"}, {"messages", messages}});
	}
	const auto divided = PackDigestChats(repeated, 450);
	assert(divided.omittedChats == 0 && divided.omittedMessages == 0);
	auto preserved = QSet<int>();
	for (const auto &batch : divided.batches) {
		assert(DigestJsonSize(batch) <= 450);
		for (const auto &value : batch) {
			const auto row = value.toObject();
			assert(row["title"] == "Group" && row["topic"].isString());
			for (const auto &message : row["messages"].toArray()) {
				const auto number = message.toObject()["number"].toInt();
				assert(!preserved.contains(number));
				preserved.insert(number);
			}
		}
	}
	assert(preserved.size() == 21 && divided.batches.size() > 3);
	const auto together = PackDigestChats(repeated, 100000);
	assert(together.batches.size() == 1 && together.batches[0].size() == 3);
	auto tiny = QJsonArray();
	for (auto i = 0; i != 100; ++i) {
		tiny.append(QJsonObject{{"chat", "c1"}, {"topic", QString::number(i)},
			{"messages", QJsonArray{QJsonObject{{"number", i + 1}, {"text", "x"}}}}});
	}
	const auto grouped = PackDigestChats(tiny, 100000);
	assert(grouped.batches.size() == 3 && grouped.batches[0].size() == kDigestPartLimit);
	const auto halves = SplitDigestBatch(repeated);
	assert(halves.size() == 2);
	auto counts = std::vector<int>();
	for (const auto &half : halves) {
		auto count = 0;
		for (const auto &value : half) {
			const auto row = value.toObject();
			assert(row["topic"].isString() && row["title"] == "Group");
			count += row["messages"].toArray().size();
		}
		counts.push_back(count);
	}
	assert(counts[0] == 10 && counts[1] == 11);
	assert(SplitDigestBatch({}).empty());
	assert(SplitDigestBatch({chats[0]}).empty());
	assert(SplitDigestBatch({chats[0], chats[1]}).size() == 2);

	auto manyCandidates = std::vector<DigestCandidate>();
	for (auto i = 0; i != 501; ++i) {
		manyCandidates.push_back({QString::number(i), 200 + i, true, true});
	}
	const auto limited = SelectDigestChats(std::move(manyCandidates), 100);
	assert(limited.chats.size() == 500 && limited.omitted == 1);
	auto largeAccount = QJsonArray();
	auto nextNumber = 1;
	for (auto chat = 0; chat != 120; ++chat) {
		const auto topics = chat < 10 ? 12 : 1;
		for (auto topic = 0; topic != topics; ++topic) {
			auto messages = QJsonArray();
			const auto rowNumber = int(largeAccount.size());
			const auto amount = 20000 / 230 + int(rowNumber < 20000 % 230);
			for (auto i = 0; i != amount; ++i) {
				messages.append(QJsonObject{{"number", nextNumber++}, {"text", QString(100, 'x')}});
			}
			largeAccount.append(QJsonObject{{"chat", QString("c%1").arg(chat + 1)},
				{"topic", QString("Topic %1").arg(topic)}, {"messages", messages}});
		}
	}
	assert(largeAccount.size() == 230 && nextNumber == 20001);
	auto timer = QElapsedTimer();
	timer.start();
	const auto accountPacked = PackDigestChats(largeAccount, 10000);
	const auto elapsed = timer.elapsed();
	assert(accountPacked.omittedMessages == 0 && accountPacked.omittedChats == 0);
	auto received = QSet<int>();
	for (const auto &batch : accountPacked.batches) {
		assert(DigestJsonSize(batch) <= 10000);
		assert(batch.size() <= kDigestPartLimit);
		for (const auto &value : batch) {
			const auto row = value.toObject();
			assert(row["topic"].isString());
			for (const auto &message : row["messages"].toArray()) {
				const auto number = message.toObject()["number"].toInt();
				assert(!received.contains(number));
				received.insert(number);
			}
		}
	}
	assert(received.size() == 20000);
	std::cout << "digest packing chats=120 topics=120 messages=" << received.size()
		<< " batches=" << accountPacked.batches.size() << " elapsed_ms=" << elapsed << '\n';

	const auto numbers = QSet<int>{1, 2};
	const auto labels = QSet<QString>{"c1"};
	const auto clean = [&](const char *text) {
		const auto result = CleanDigestText(QString::fromUtf8(text), numbers, labels);
		return std::make_pair(result.text, result.cited);
	};
	using Clean = std::pair<QString, bool>;
	assert(clean("Decision [1]. Next [2] {{c1}}") == Clean("Decision [1]. Next [2] {{c1}}", true));
	assert(clean("Both [1, 2]") == Clean("Both [1] [2]", true));
	assert(clean("Both[1;7]") == Clean("Both [1]", true));
	assert(clean("Invented [3]") == Clean("Invented", false));
	assert(clean("Secret {{c2}} [1]") == Clean("Secret  [1]", true));
	assert(clean("Unsupported statement") == Clean("Unsupported statement", false));
	assert(clean("Bad [999999999999999999999]") == Clean("Bad", false));
	assert(clean("[1]") == Clean("[1]", true));

	const auto sources = QJsonArray{
		QJsonObject{{"chat", "c1"}, {"topic", "One"}, {"messages", QJsonArray{QJsonObject{{"number", 1}}}}},
		QJsonObject{{"chat", "c1"}, {"topic", "Two"}, {"messages", QJsonArray{QJsonObject{{"number", 2}}}}},
		QJsonObject{{"chat", "c2"}, {"messages", QJsonArray{QJsonObject{{"number", 3}}}}},
	};
	const auto numbered = NumberDigestParts(sources);
	for (auto i = 0; i != 3; ++i) assert(numbered[i].toObject()["part"] == i + 1);
	assert(NumberDigestParts(numbered) == numbered);
	const auto parsed = [&](QString text, bool strict = true) {
		auto result = QString();
		for (const auto &row : ParseDigestRows(text, numbered, strict)) {
			result += QString::number(row.toObject()["part"].toInt());
		}
		return result;
	};
	const auto answer = QString::fromLatin1("{\"parts\":["
		"{\"part\":1,\"summary\":\"Decision [1]\",\"waiting\":\"Reply [1]\",\"important\":true},"
		"{\"part\":2,\"summary\":\"Next [2]\"},"
		"{\"part\":3,\"summary\":\"Third [3]\",\"waiting\":\"\"}]}");
	assert(parsed(answer) == "123");
	assert(parsed("```json\n" + answer + "\n```") == "123");
	assert(parsed("Here you are: " + answer + " Done.") == "123");
	assert(ParseDigestRows(answer, numbered)[0].toObject()["important"].toBool());
	// One spoiled part does not take the others with it.
	assert(parsed(QString(answer).replace("Next [2]", "Next [3]")) == "13");
	assert(parsed(QString(answer).replace("Next [2]", "Next"), false) == "123");
	assert(parsed(QString(answer).replace("\"part\":2", "\"part\":1")) == "13");
	assert(parsed(QString(answer).replace("\"part\":2", "\"part\":9")) == "13");
	assert(parsed(QString(answer).replace("Reply [1]", "Reply")) == "23");
	assert(parsed(QString(answer).replace("Next [2]", QString(5000, 'x') + " [2]")) == "13");
	assert(parsed("not json").isEmpty() && parsed("{}").isEmpty() && parsed("} {").isEmpty());

	auto posts = numbered;
	auto post = posts[0].toObject();
	post["channel"] = true;
	posts[0] = post;
	const auto told = ParseDigestRows(answer, posts);
	assert(told.size() == 3 && told[0].toObject()["waiting"].toString().isEmpty());
	assert(ParseDigestRows(QString(answer).replace("Reply [1]", "Reply"), posts).size() == 3);
	// The mark of a channel stays in every piece of a long chat.
	auto busy = QJsonArray();
	for (auto i = 1; i != 41; ++i) busy.append(QJsonObject{{"number", i}, {"text", QString(40, 'x')}});
	const auto pieces = PackDigestChats({QJsonObject{{"chat", "c1"}, {"channel", true}, {"messages", busy}}}, 600);
	assert(pieces.batches.size() > 3);
	for (const auto &batch : pieces.batches) {
		assert(batch[0].toObject()["channel"].toBool());
		for (const auto &half : SplitDigestBatch(batch)) {
			assert(NumberDigestParts(half)[0].toObject()["channel"].toBool());
		}
	}

	const auto many = QString("- A [1]\n\n\u2022 B [2]\n3. C [3]\nD [4]");
	assert(DigestLines(many) == QStringList({"A [1]", "B [2]", "C [3]", "D [4]"}));
	assert(DigestLines("2024 was good [1]") == QStringList("2024 was good [1]"));
	auto one = DigestChannel{ "{{c1}}", {}, { { {}, many } } };
	assert(DigestChannelsText({ one }) == QString::fromUtf8("- {{c1}} · A [1]  \n  B [2]  \n  C [3]"));
	one.notice = "Cut.";
	assert(DigestChannelLines(one, true) == QStringList({"A [1]", "Cut."}));
	// The important part first, then the newest, a line from each of them.
	one = { "{{c1}}", {}, { { {}, "Old [1]\nOlder [2]" }, { {}, "Main [3]\nMore [4]", true }, { {}, "New [5]" } } };
	assert(DigestChannelLines(one, false) == QStringList({"Main [3]", "New [5]", "Old [1]"}));
	assert(DigestChannelLines(one, true).size() == 3);
	for (const auto count : {30, 31}) {
		auto channels = std::vector<DigestChannel>();
		for (auto i = 1; i <= count; ++i) {
			channels.push_back({ QString("{{c%1}}").arg(i), {}, { { {}, many, i == count } } });
		}
		const auto text = DigestChannelsText(channels);
		assert(text.startsWith(QString::fromUtf8("- {{c%1}} · A [1]  \n  B [2]  \n  C [3]\n- {{c1}} · A [1]").arg(count)));
		assert(text.count('\n') + 1 == (count == 30 ? 90 : 33));
	}

	assert(DigestTopicTitle(" Plans [12] {{c3}} **x**\n# y ") == "Plans 12 c3 x y");
	assert(DigestTopicTitle(QString::fromUtf8("Общая тема")) == QString::fromUtf8("Общая тема"));
}
