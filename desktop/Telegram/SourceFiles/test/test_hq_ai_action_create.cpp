#include "ayu/ai/hq_ai_action.h"
#include "create_logic.cpp"

#include <cassert>
#include <iostream>

int main() {
	using namespace HqAi;
	auto group = QJsonObject{{"title", "Trip"}, {"people", QJsonArray{"c1", "c2"}}};
	assert(NormalizeCreateArguments("create_group", group, 128, 10).isEmpty());
	auto bad = group;
	bad["people"] = QJsonArray{"c1", "c1"};
	assert(!NormalizeCreateArguments("create_group", bad, 128, 10).isEmpty());
	for (const auto label : {"me", "c0", "c01", "@someone", "c1 injected"}) {
		bad = group;
		bad["people"] = QJsonArray{label};
		assert(!NormalizeCreateArguments("create_group", bad, 128, 10).isEmpty());
	}
	bad = group;
	bad["title"] = QString(129, 'x');
	assert(!NormalizeCreateArguments("create_group", bad, 128, 10).isEmpty());
	bad = group;
	bad["extra"] = true;
	assert(!NormalizeCreateArguments("create_group", bad, 128, 10).isEmpty());
	bad = group;
	auto people = QJsonArray();
	for (auto i = 1; i <= 31; ++i) people.append(QString("c%1").arg(i));
	bad["people"] = people;
	assert(!NormalizeCreateArguments("create_group", bad, 128, 10).isEmpty());
	bad["people"] = QJsonArray();
	assert(!NormalizeCreateArguments("create_group", bad, 128, 10).isEmpty());
	assert(CreateGroupSizeAllowed(30, 200));
	assert(!CreateGroupSizeAllowed(30, 30));
	assert(!CreateGroupSizeAllowed(0, 200));
	assert(!CreateGroupSizeAllowed(31, 200));
	assert(EligibleGroupPerson(true, true, false, false, false, false));
	for (auto i = 0; i != 6; ++i) {
		auto values = std::array{true, true, false, false, false, false};
		values[i] = !values[i];
		assert(!EligibleGroupPerson(values[0], values[1], values[2], values[3], values[4], values[5]));
	}
	assert(SelectedPeople(QJsonArray{"7", "8"}, {"8"}));
	assert(!SelectedPeople(QJsonArray{"7", "8"}, {}));
	assert(!SelectedPeople(QJsonArray{"7", "8"}, {"9"}));
	assert(!SelectedPeople(QJsonArray{"7", "8"}, {"7", "7"}));
	auto poll = QJsonObject{{"chat", "c1"}, {"question", "Where?"},
		{"options", QJsonArray{"Home", "Away"}}, {"anonymous", true}, {"several_answers", false}};
	assert(NormalizeCreateArguments("create_poll", poll, 128, 10).isEmpty());
	bad = poll;
	bad["question"] = QString(256, 'x');
	assert(!NormalizeCreateArguments("create_poll", bad, 128, 10).isEmpty());
	bad = poll;
	bad["options"] = QJsonArray{QString(101, 'x'), "Other"};
	assert(!NormalizeCreateArguments("create_poll", bad, 128, 10).isEmpty());
	bad = poll;
	bad["anonymous"] = "true";
	assert(!NormalizeCreateArguments("create_poll", bad, 128, 10).isEmpty());
	bad = poll;
	bad["question"] = QString(QChar(0x202e));
	assert(!NormalizeCreateArguments("create_poll", bad, 128, 10).isEmpty());
	bad = poll;
	bad["options"] = QJsonArray{"one"};
	assert(!NormalizeCreateArguments("create_poll", bad, 128, 10).isEmpty());
	bad = poll;
	bad["options"] = QJsonArray{"one", "two", "three"};
	assert(!NormalizeCreateArguments("create_poll", bad, 128, 2).isEmpty());
	bad = poll;
	bad["options"] = QJsonArray{1, 2};
	assert(!NormalizeCreateArguments("create_poll", bad, 128, 10).isEmpty());
	assert(CanPostPoll(true, true, false, false, false, true));
	assert(!CanPostPoll(false, true, false, false, false, true));
	assert(!CanPostPoll(true, false, false, false, false, true));
	assert(!CanPostPoll(true, true, true, false, false, true));
	assert(!CanPostPoll(true, true, false, true, false, true));
	assert(!CanPostPoll(true, true, false, false, true, false));
	auto card = ActionCard();
	card.snapshot = {{"people", QJsonArray{"7", "8"}}};
	auto writes = 0;
	assert(card.begin([&] { ++writes; return true; }));
	assert(!card.begin([&] { ++writes; return true; }) && writes == 1);
	assert(ActionCard::restore(card.record()).state == ActionState::Unknown);
	std::cout << "Assistant group and poll validation passed\n";
}
