#include "ayu/ai/hq_ai_action_organize_logic.h"

#include <cassert>

int main() {
	assert(!HqAi::OrganizeCardSizeValid(0));
	assert(HqAi::OrganizeCardSizeValid(1));
	assert(HqAi::OrganizeCardSizeValid(50));
	assert(HqAi::OrganizeCardSizeValid(51));
	assert(HqAi::OrganizeCardSizeValid(200));
	assert(!HqAi::OrganizeCardSizeValid(201));
	assert(HqAi::OrganizeChatExcess(200, 200) == 0);
	assert(HqAi::OrganizeChatExcess(201, 200) == 1);
	assert(HqAi::OrganizeChatExcess(500, 300) == 200);
	assert(HqAi::OrganizeChatExcess(300, 500) == 0);
	const auto expected = QJsonObject{{"folder", "old"}, {"chats", "1,2"}};
	assert(HqAi::OrganizeUndoMatches(expected, expected));
	auto changed = expected;
	changed.insert("chats", "1,2,3");
	assert(!HqAi::OrganizeUndoMatches(expected, changed));
	changed = expected;
	changed.insert("folder", "renamed");
	assert(!HqAi::OrganizeUndoMatches(expected, changed));
	const auto peers = QJsonObject{{"c1", expected}, {"c2", expected}};
	auto current = peers;
	current.insert("c2", changed);
	assert(HqAi::OrganizeUndoCanApply(peers, current, {"c1"}));
	assert(!HqAi::OrganizeUndoCanApply(peers, current, {"c1", "c2"}));
	assert(!HqAi::OrganizeUndoCanApply(peers, current, {"missing"}));
	assert(!HqAi::OrganizeUndoCanApply(peers, current, {}));
	assert(HqAi::OrganizePinExcess({"a", "b"}, {"a", "c", "d"}, 2) == 2);
	assert(HqAi::OrganizeCanPin({"a", "b"}, {"a"}, 2));
	assert(!HqAi::OrganizeCanPin({"a", "b"}, {"c"}, 2));
	assert(HqAi::OrganizeCanPin({"a"}, {"b", "b"}, 2));
	assert(!HqAi::OrganizeCanPin({"a"}, {"b", "c"}, 2));
	const auto pin = QJsonObject{{"pinned", true}, {"folder", 0}};
	auto movedPin = pin;
	movedPin.insert("folder", 1);
	assert(!HqAi::OrganizeUndoMatches(pin, movedPin));
	const auto ghost = QJsonObject{{"read", 1}, {"typing", 1}, {"stories", 1}};
	auto changedGhost = ghost;
	changedGhost.insert("typing", 2);
	assert(!HqAi::OrganizeUndoMatches(ghost, changedGhost));
	assert(!HqAi::OrganizeUndoMatches({{"unread", true}}, {{"unread", false}}));
	assert(!HqAi::OrganizeUndoMatches({{"order", QJsonArray{"a", "b"}}},
		{{"order", QJsonArray{"b", "a"}}}));
	const auto orders = QJsonObject{{"0", QJsonArray{"a", "b"}}, {"1", QJsonArray{"c"}}};
	assert(HqAi::OrganizePinOrdersMatch(orders, {{"0", QJsonArray{"a", "b"}}}));
	assert(!HqAi::OrganizePinOrdersMatch(orders, {{"0", QJsonArray{"b", "a"}}}));
	assert(!HqAi::OrganizePinOrdersMatch(orders, {{"2", QJsonArray{"a"}}}));
	const auto pins = QJsonArray{"folder:1", "a", "b", "c"};
	assert(HqAi::OrganizeRemainingPins(pins, {"a", "c", "d"}) == (QJsonArray{"folder:1", "b"}));
	assert(HqAi::OrganizeRemainingPins(pins, {"d"}) == pins);
}
