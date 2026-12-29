#include "ayu/ai/hq_ai_action_digest_logic.h"

#include <cassert>

int main() {
	using namespace HqAi;
	auto args = QJsonObject{{"change", "create"}, {"folder", "Clients"},
		{"time", "20:00"}, {"days", QJsonValue()}, {"focus", QJsonValue()}};
	assert(ParseDigestAction(args).error.isEmpty());
	assert(ParseDigestAction(args).future && ParseDigestAction(args).days.empty());
	args["time"] = "25:00";
	assert(!ParseDigestAction(args).error.isEmpty());
	args["time"] = "8:00";
	assert(!ParseDigestAction(args).error.isEmpty());
	args["time"] = "";
	assert(!ParseDigestAction(args).error.isEmpty());
	args["time"] = "08:00";
	args["days"] = QJsonArray{"mon", "mon"};
	assert(!ParseDigestAction(args).error.isEmpty());
	args["days"] = QJsonArray{"sun", "mon"};
	assert(ParseDigestAction(args).days == QJsonArray({"mon", "sun"}));
	args["focus"] = QString(501, 'x');
	assert(!ParseDigestAction(args).error.isEmpty());
	args["focus"] = QJsonValue();
	args["change"] = "pause";
	assert(!ParseDigestAction(args).error.isEmpty());
	args["time"] = QJsonValue();
	assert(ParseDigestAction(args).error.isEmpty());
	args["future"] = false;
	assert(!ParseDigestAction(args).future);
	args["future"] = "false";
	assert(!ParseDigestAction(args).error.isEmpty());
	args.remove("future");
	args["untrusted"] = "ignored";
	assert(!ParseDigestAction(args).error.isEmpty());

	auto news = QJsonObject{{"change", "create"}, {"source", "news"},
		{"name", "Morning news"}, {"folder", QJsonValue()}, {"chats", QJsonValue()},
		{"time", "09:00"}, {"days", QJsonValue()}, {"focus", "Decisions"}};
	assert(ParseDigestAction(news).error.isEmpty());
	auto invalidSource = news;
	invalidSource["source"] = "";
	assert(!ParseDigestAction(invalidSource).error.isEmpty());
	invalidSource = news;
	invalidSource["folder"] = "";
	assert(!ParseDigestAction(invalidSource).error.isEmpty());
	auto selected = news;
	selected["source"] = "chats";
	selected["chats"] = QJsonArray{"c1", "c2"};
	assert(ParseDigestAction(selected).error.isEmpty());
	selected["chats"] = QJsonArray();
	assert(!ParseDigestAction(selected).error.isEmpty());
	selected["chats"] = QJsonArray{"c1", "c1"};
	assert(!ParseDigestAction(selected).error.isEmpty());
	selected["chats"] = QJsonArray();
	auto many = QJsonArray();
	for (auto i = 1; i <= 50; ++i) many.append("c" + QString::number(i));
	selected["chats"] = many;
	assert(ParseDigestAction(selected).error.isEmpty());
	many.append("c51");
	selected["chats"] = many;
	assert(!ParseDigestAction(selected).error.isEmpty());
	selected["chats"] = QJsonArray{42};
	assert(!ParseDigestAction(selected).error.isEmpty());
	selected["chats"] = QJsonArray{"c1"};
	selected["folder"] = "Clients";
	assert(!ParseDigestAction(selected).error.isEmpty());
	auto existing = news;
	existing["change"] = "pause";
	existing["source"] = QJsonValue();
	existing["time"] = QJsonValue();
	assert(ParseDigestAction(existing).error.isEmpty());
	existing["name"] = QJsonValue();
	assert(!ParseDigestAction(existing).error.isEmpty());
	news["name"] = QString(61, 'n');
	assert(!ParseDigestAction(news).error.isEmpty());

	const auto config = QJsonObject{{"id", "one"}, {"folderId", 2}, {"provider", ""}, {"enabled", true}};
	const auto created = ChangeDigestData({}, "create", {}, config);
	assert(created.error.isEmpty() && created.data.size() == 1);
	assert(!ChangeDigestData(created.data, "create", {}, config).error.isEmpty());
	auto anotherFolder = config;
	anotherFolder["id"] = "two";
	assert(ChangeDigestData(created.data, "create", {}, anotherFolder).data.size() == 2);
	auto newsConfig = QJsonObject{{"id", "news"}, {"source", "news"}, {"name", "Morning"},
		{"peers", QJsonArray()}, {"enabled", true}, {"time", "09:00"}, {"days", QJsonArray{"mon"}}};
	auto chatsConfig = newsConfig;
	chatsConfig["id"] = "chats";
	chatsConfig["source"] = "chats";
	chatsConfig["peers"] = QJsonArray{"1", "2"};
	const auto sources = QJsonArray{config, newsConfig, chatsConfig};
	assert(ChangeDigestData(sources, "pause", chatsConfig, chatsConfig).error.isEmpty());
	assert(ChangeDigestData(sources, "delete", newsConfig, newsConfig).data == QJsonArray({config, chatsConfig}));
	const auto newsState = DigestStateEntry(newsConfig, {}, "");
	assert(newsState["source"] == "news" && newsState["name"] == "Morning");
	assert(newsState["folder"].isNull() && newsState["time"] == "09:00");
	const auto chatState = DigestStateEntry(chatsConfig, {}, "");
	assert(chatState["source"] == "chats" && chatState["chat_count"].toInt() == 2);
	assert(DigestStateEntry(config, "Legacy folder", "")["source"] == "folder");
	auto changed = config;
	changed["provider"] = "other";
	assert(!ChangeDigestData({changed}, "resume", config, config).error.isEmpty());
	assert(!ChangeDigestData({config, config}, "edit", config, changed).error.isEmpty());
	assert(ChangeDigestData({config}, "edit", config, changed).data[0] == changed);
	assert(ChangeDigestData({config}, "delete", config, config).data.empty());
	assert(!ChangeDigestData({}, "pause", config, config).error.isEmpty());
	assert(ChangeDigestData({}, "run_now", {}, config).error.isEmpty());
	auto scheduled = config;
	scheduled["focus"] = "private focus";
	scheduled["future"] = false;
	scheduled["peers"] = QJsonArray{"1"};
	scheduled["last"] = 100;
	auto issueOverride = scheduled;
	issueOverride["future"] = true;
	issueOverride["focus"] = "only this issue";
	issueOverride["peers"] = QJsonArray{"1", "2"};
	assert(DigestRunOverride(scheduled, issueOverride));
	assert(PersistentDigestConfig("run_now", scheduled, issueOverride) == scheduled);
	assert(PersistentDigestConfig("edit", scheduled, issueOverride) == issueOverride);
	assert(!DigestRunOverride(scheduled, scheduled));
	assert(PersistentDigestConfig("run_now", scheduled, scheduled)["last"].toInt() == 100);
	assert(!DigestStateEntry(scheduled, "Clients", "new-provider").contains("focus"));
	assert(DigestStateEntry(scheduled, "Clients", "")["focus"] == "private focus");
	auto full = QJsonArray();
	for (auto i = 0; i != 10; ++i) full.append(QJsonObject{{"folderId", 10 + i}});
	assert(!ChangeDigestData(full, "create", {}, config).error.isEmpty());
}
