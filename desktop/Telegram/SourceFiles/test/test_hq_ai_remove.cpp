#include "remove_logic.h"

#include <cassert>

int main() {
	auto policy = QJsonObject{{"allowed", true}, {"user", true}, {"member", true},
		{"clear", true}, {"known", true}};
	assert(RemovePolicyError(policy, "delete_chat").isEmpty());
	assert(RemovePolicyError(policy, "clear_history").isEmpty());
	assert(RemovePolicyError(policy, "block").isEmpty());
	assert(!RemovePolicyError(policy, "leave").isEmpty());
	policy["user"] = false;
	policy["group"] = true;
	policy["owner"] = true;
	assert(RemovePolicyError(policy, "leave") == "owner");
	assert(RemovePolicyError(policy, "delete_chat") == "owner");
	assert(RemovePolicyError(policy, "clear_history").isEmpty());
	policy["owner"] = false;
	assert(RemovePolicyError(policy, "leave").isEmpty());
	policy["member"] = false;
	assert(!RemovePolicyError(policy, "leave").isEmpty());
	policy["self"] = true;
	assert(!RemovePolicyError(policy, "delete_chat").isEmpty());
	policy["self"] = false;
	policy["allowed"] = false;
	assert(!RemovePolicyError(policy, "clear_history").isEmpty());
	policy["allowed"] = true;
	policy["clear"] = false;
	assert(!RemovePolicyError(policy, "clear_history").isEmpty());
	policy["clear"] = true;
	policy["user"] = true;
	policy["known"] = false;
	assert(!RemovePolicyError(policy, "clear_history").isEmpty());
	const auto personal = QJsonObject{{"allowed", true}, {"user", true},
		{"known", true}, {"last", "100"}, {"edited", 0}, {"text", "old"},
		{"clear", true}, {"revoke", true}, {"blocked", false}};
	auto incoming = personal;
	incoming["last"] = "101";
	incoming["text"] = "new private message";
	for (const auto &change : {"leave", "block", "unblock"}) {
		assert(RemoveSnapshot(personal, change) == RemoveSnapshot(incoming, change));
		assert(!RemoveSnapshot(personal, change).contains("last"));
	}
	for (const auto &change : {"clear_history", "delete_chat"}) {
		assert(RemoveSnapshot(personal, change) != RemoveSnapshot(incoming, change));
		auto edited = personal;
		edited["edited"] = 123;
		assert(RemoveSnapshot(personal, change) != RemoveSnapshot(edited, change));
		assert(!RemoveSnapshot(personal, change).contains("text"));
	}
	auto channel = personal;
	channel["user"] = false;
	channel["group"] = true;
	channel["member"] = true;
	channel["broadcast"] = true;
	auto snapshots = QJsonArray();
	for (auto i = 0; i != 20; ++i) {
		auto item = channel;
		item["last"] = QString::number(i + 1);
		snapshots.append(RemoveSnapshot(item, "leave"));
	}
	auto leaving = 0;
	for (auto i = 0; i != 20; ++i) {
		auto current = channel;
		current["last"] = QString::number(i + 100);
		current["edited"] = 321;
		current["known"] = false;
		current["text"] = "A new channel post";
		const auto ready = RemoveSnapshot(current, "leave");
		assert(RemovePolicyError(ready, "leave").isEmpty());
		assert(snapshots[i].toObject() == ready);
		++leaving;
	}
	assert(leaving == 20);
	auto current = channel;
	current["last"] = "200";
	assert(RemoveSnapshot(channel, "clear_history") != RemoveSnapshot(current, "clear_history"));
	assert(RemoveSnapshot(channel, "delete_chat") == RemoveSnapshot(current, "delete_chat"));
	current["known"] = false;
	assert(!RemovePolicyError(RemoveSnapshot(current, "clear_history"), "clear_history").isEmpty());
	assert(RemoveLeaves(channel, "delete_chat"));
	assert(!RemoveLeaves(channel, "clear_history"));
	assert(!RemoveLeaves(personal, "delete_chat"));
	auto changedRole = channel;
	changedRole["owner"] = true;
	assert(RemoveSnapshot(channel, "leave") != RemoveSnapshot(changedRole, "leave"));
	assert(RemovePolicyError(RemoveSnapshot(changedRole, "leave"), "leave") == "owner");
	auto blocked = personal;
	blocked["blocked"] = true;
	assert(RemoveSnapshot(personal, "block") != RemoveSnapshot(blocked, "block"));
	const auto undo = QJsonObject{{"before", false}, {"after", true}};
	const auto partial = QJsonObject{{"2", undo}};
	assert(RemoveSelected({}, "1"));
	assert(!RemoveSelected(partial, "1"));
	assert(RemoveSelected(partial, "2"));
	assert(RemoveUndoMatches(undo, {{"blocked", true}}));
	assert(!RemoveUndoMatches(undo, {{"blocked", false}}));
	assert(!RemoveUndoMatches({}, {{"blocked", false}}));
	assert(!RemoveUndoMatches(undo, {}));
	auto args = QJsonObject{{"chats", QJsonArray{"c1"}}, {"change", "block"},
		{"for_everyone", false}};
	assert(RemoveArgsError(args).isEmpty());
	args["chats"] = QJsonArray{"c1", "c1"};
	assert(!RemoveArgsError(args).isEmpty());
	args["chats"] = QJsonArray{};
	assert(!RemoveArgsError(args).isEmpty());
	auto chats = QJsonArray();
	for (auto i = 1; i <= 30; ++i) chats.append("c" + QString::number(i));
	args["chats"] = chats;
	assert(RemoveArgsError(args).isEmpty());
	chats.append("c31"); args["chats"] = chats;
	assert(!RemoveArgsError(args).isEmpty());
	args["chats"] = QJsonArray{"me"};
	assert(!RemoveArgsError(args).isEmpty());
	args["chats"] = QJsonArray{"c0"};
	assert(!RemoveArgsError(args).isEmpty());
	args["chats"] = QJsonArray{"c1\n"};
	assert(!RemoveArgsError(args).isEmpty());
	args["chats"] = QJsonArray{"c1"}; args["change"] = "invented";
	assert(!RemoveArgsError(args).isEmpty());
	args["change"] = "leave"; args["for_everyone"] = "yes";
	assert(!RemoveArgsError(args).isEmpty());
}
