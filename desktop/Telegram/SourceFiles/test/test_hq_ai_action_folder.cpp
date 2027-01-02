#include "test_hq_ai_action_folder_fakes.h"

#include <cassert>

namespace {
HqAi::ActionCard Card(const char *change, const char *name = "Work", QJsonValue rename = QJsonValue()) {
	auto result = HqAi::ActionCard();
	result.name = "manage_folder";
	result.args = {{"change", change}, {"folder", name}, {"new_name", rename}};
	return result;
}
HqAi::ActionResult Submit(Main::Session &session, HqAi::ActionCard card) {
	auto result = std::optional<HqAi::ActionResult>();
	HqAi::SubmitFolder(&session, card, [&](HqAi::ActionResult value) { result = std::move(value); });
	assert(result.has_value());
	return *result;
}
Data::ChatFilter Filter(int id, const char *name, Data::ChatFilter::Flags flags = 0,
		std::set<History*> chats = {}) {
	return Data::ChatFilter(id, {{QString::fromUtf8(name)}, true}, "briefcase", 3, flags,
		chats, std::vector<History*>(chats.begin(), chats.end()), {});
}
} // namespace

int main() {
	using namespace HqAi;
	auto session = Main::Session();
	auto labels = ToolLabels();
	auto invalid = Card("invalid");
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	invalid = Card("create", "");
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	invalid = Card("create", "Long folder name");
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	invalid = Card("rename");
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	invalid = Card("create"); invalid.args["extra"] = true;
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	invalid = Card("create"); invalid.args["folder"] = QString("Bad") + QChar(0x202E);
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	auto card = Card("create");
	assert(PrepareFolder(&session, labels, card).isEmpty());
	assert(FolderRequests.empty());
	auto result = Submit(session, card);
	assert(result.success && !result.undo.isEmpty() && FolderRequests.size() == 1);
	assert(session.data().filters.list().size() == 2);
	card.undo = result.undo;
	assert(Submit(session, card).success);
	assert(session.data().filters.list().size() == 1);
	assert(!Submit(session, card).success);

	auto history = History(); history.owner = &session; history.id = 7;
	session.data().histories.push_back(&history);
	session.data().filters.set(Filter(2, "Work", 4, {&history}));
	session.data().filters.set(Filter(3, "Family"));
	const auto original = session.data().filters.list()[1].tl().value;
	card = Card("rename", "wOrK", "Office");
	assert(PrepareFolder(&session, labels, card).isEmpty());
	result = Submit(session, card);
	assert(result.success);
	const auto renamed = session.data().filters.list()[1].tl().value;
	assert(renamed["title"] == "Office" && renamed["always"] == original["always"]
		&& renamed["pinned"] == original["pinned"] && renamed["color"] == original["color"]
		&& renamed["icon"] == original["icon"] && renamed["flags"] == original["flags"]);
	card.undo = result.undo;
	assert(Submit(session, card).success);
	assert(session.data().filters.list()[1].tl().value == original);

	card = Card("delete");
	assert(PrepareFolder(&session, labels, card).isEmpty());
	assert(card.detail.contains("chats", Qt::CaseInsensitive));
	result = Submit(session, card);
	assert(result.success && session.data().filters.list().size() == 2);
	assert(history.allowed && session.data().histories.size() == 1);
	card.undo = result.undo;
	assert(Submit(session, card).success);
	assert(session.data().filters.list()[1].tl().value == original);
	assert(session.data().filters.list()[2].id() == 3);

	card = Card("rename", "Work", "Office");
	assert(PrepareFolder(&session, labels, card).isEmpty());
	session.data().filters.set(Filter(2, "Work", 8, {&history}));
	const auto requests = FolderRequests.size();
	assert(!Submit(session, card).success && FolderRequests.size() == requests);
	assert(PrepareFolder(&session, labels, card).isEmpty());
	result = Submit(session, card);
	card.undo = result.undo;
	session.data().filters.set(Filter(2, "Office", 16, {&history}));
	assert(!Submit(session, card).success);

	session.data().filters.set(Filter(2, "Work", 256));
	invalid = Card("delete");
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	session.data().filters.set(Filter(2, "Work", 512));
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	session.data().filters.set(Filter(2, "Work", 0, {&history}));
	history.allowed = false;
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	session.data().filters.set(Data::ChatFilter(
		2, {{"Work"}, true}, "briefcase", 3, 0, {&history}, {}, {}));
	assert(PrepareFolder(&session, labels, invalid).isEmpty());
	assert(invalid.chats.empty() && invalid.sources.empty());
	const auto withClosed = session.data().filters.list()[1].tl().value;
	result = Submit(session, invalid);
	assert(result.success);
	invalid.undo = result.undo;
	assert(Submit(session, invalid).success);
	assert(session.data().filters.list()[1].tl().value == withClosed);
	history.allowed = true;
	invalid = Card("create", "WORK");
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	invalid = Card("delete", "wOrK");
	auto locked = History(); locked.owner = &session; locked.id = 8; locked.allowed = false;
	session.data().histories.push_back(&locked);
	session.data().filters.set(Filter(2, "Work", 4));
	assert(PrepareFolder(&session, labels, invalid).isEmpty());
	assert(invalid.sources.empty());
	session.data().filters.set(Filter(2, "Work", 0, {&history}));
	session.data().filters.set(Filter(4, "wORk"));
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	session.data().filters.remove(4);
	session.folderLimit = 2;
	invalid = Card("create", "New");
	assert(!PrepareFolder(&session, labels, invalid).isEmpty());
	session.folderLimit = 10;
	assert(PrepareFolder(&session, labels, invalid).isEmpty());
	FolderReply = false;
	result = Submit(session, invalid);
	assert(!result.success && session.data().filters.list().size() == 3);
	FolderReply = true;
	FolderFail = true;
	assert(!Submit(session, invalid).success);
	FolderFail = false;
	{
		auto owner = Main::Session();
		auto alice = History(); alice.owner = &owner; alice.id = 101;
		auto bob = History(); bob.owner = &owner; bob.id = 102;
		owner.data().histories = {&alice, &bob};
		auto offered = ToolLabels{{&alice, &bob}};
		owner.data().filters.set(Filter(2, "Work", 0, {&alice}));
		const auto previous = owner.data().filters.list()[1].tl().value;
		const auto arrangement = [&](QJsonArray folders) {
			auto value = ActionCard();
			value.name = "arrange_folders";
			value.args = {{"folders", folders}};
			return value;
		};
		const auto group = [](const char *name, QJsonArray chats, QJsonValue emoji = QJsonValue()) {
			return QJsonObject{{"name", name}, {"emoji", emoji}, {"chats", chats}};
		};
		auto batch = arrangement({group("Work", {"c1", "c2"}, u"💼"_q), group("Friends", {"c2"})});
		const auto requests = FolderRequests.size();
		assert(PrepareFolder(&owner, offered, batch).isEmpty());
		assert(FolderRequests.size() == requests && batch.chats.size() == 2);
		const auto planned = batch.snapshot["folders"].toArray();
		assert(planned.size() == 2 && planned[0].toObject()["exists"].toBool());
		assert(!planned[1].toObject()["exists"].toBool());
		auto result = Submit(owner, batch);
		assert(result.success && FolderRequests.size() == requests + 2);
		assert(owner.data().filters.list()[1].always().size() == 2);
		assert(owner.data().filters.list()[1].iconEmoji() == previous["icon"].toString());
		batch.undo = result.undo;
		assert(Submit(owner, batch).success);
		assert(owner.data().filters.list().size() == 2);
		assert(owner.data().filters.list()[1].tl().value == previous);

		auto secret = History();
		secret.owner = &owner;
		secret.id = 9001;
		secret.secret = true;
		auto plain = arrangement({group("Work", {"c2"})});
		assert(PrepareFolder(&owner, offered, plain).isEmpty());
		const auto pinned = Data::ChatFilter(
			2, {{"Work"}, true}, "briefcase", 3, 0, {&alice, &secret}, {&secret, &alice}, {});
		owner.data().filters.set(pinned);
		owner.chatsLimit = 2;
		auto local = arrangement({group("Work", {"c2"})});
		assert(PrepareFolder(&owner, offered, local).isEmpty());
		assert(local.snapshot == plain.snapshot && local.detail == plain.detail);
		auto remove = Card("delete");
		assert(PrepareFolder(&owner, offered, remove) == "changed");
		result = Submit(owner, local);
		assert(result.success && owner.data().filters.list()[1].always().contains(&secret));
		assert(owner.data().filters.list()[1].pinned() == pinned.pinned());
		assert(FolderRequests.back().filter.value["pinned"] == previous["pinned"]);
		local.undo = result.undo;
		assert(Submit(owner, local).success);
		assert(owner.data().filters.list()[1].pinned() == pinned.pinned());
		owner.chatsLimit = 100;
		auto rename = Card("rename", "Work", "Office");
		assert(PrepareFolder(&owner, offered, rename).isEmpty());
		BeforeFolderReply = [&] {
			owner.data().filters.set(Filter(2, "Work", 0, {&alice}));
		};
		result = Submit(owner, rename);
		BeforeFolderReply = {};
		assert(result.success && !owner.data().filters.list()[1].always().contains(&secret));
		rename.undo = result.undo;
		BeforeFolderReply = [&] {
			owner.data().filters.set(pinned.withTitle({{"Office"}, true}));
		};
		assert(Submit(owner, rename).success);
		BeforeFolderReply = {};
		assert(owner.data().filters.list()[1].pinned() == pinned.pinned());

		auto hidden = History(); hidden.owner = &owner; hidden.id = 103; hidden.allowed = false;
		owner.data().histories.push_back(&hidden);
		owner.data().filters.set(Data::ChatFilter(
			2, {{"Work"}, true}, "briefcase", 3, 0, {&alice, &hidden}, {&alice}, {}));
		const auto beforeMixed = owner.data().filters.list()[1].tl().value;
		auto mixed = arrangement({group("wOrK", {"c2"}, u"🚀"_q)});
		assert(PrepareFolder(&owner, offered, mixed).isEmpty());
		assert(mixed.chats == std::vector<History*>{&bob} && mixed.sources.empty());
		assert(mixed.snapshot["folders"].toArray()[0].toObject()["name"] == "Work");
		assert(mixed.snapshot["folders"].toArray()[0].toObject()["emoji"] == beforeMixed["icon"]);
		bob.allowed = false;
		const auto beforeBlocked = FolderRequests.size();
		assert(!Submit(owner, mixed).success && FolderRequests.size() == beforeBlocked);
		bob.allowed = true;
		result = Submit(owner, mixed);
		assert(result.success && owner.data().filters.list()[1].always().contains(&hidden));
		assert(owner.data().filters.list()[1].always().contains(&alice));
		assert(owner.data().filters.list()[1].always().contains(&bob));
		assert(owner.data().filters.list()[1].tl().value["pinned"] == beforeMixed["pinned"]);
		assert(owner.data().filters.list()[1].tl().value["never"] == beforeMixed["never"]);
		assert(owner.data().filters.list()[1].iconEmoji() == beforeMixed["icon"].toString());
		mixed.undo = result.undo;
		assert(Submit(owner, mixed).success);
		assert(owner.data().filters.list()[1].tl().value == beforeMixed);
		owner.data().filters.set(Filter(2, "Work", 0, {&alice}));
		owner.data().histories.pop_back();
		owner.data().filters.set(Filter(4, "WORK"));
		auto ambiguous = arrangement({group("work", {"c1"})});
		assert(!PrepareFolder(&owner, offered, ambiguous).isEmpty());
		owner.data().filters.remove(4);

		const auto nativeName = u"👨‍👩‍👧‍👦Team"_q;
		const auto nativeIcon = u"🧑‍💻"_q;
		const auto native = Data::ChatFilter(5, {{nativeName}, true}, nativeIcon, 7, 0,
			{&alice}, {&alice}, {});
		owner.data().filters.set(native);
		auto nativeArgs = group("ignored", {"c2"}, u"🚀"_q);
		nativeArgs["name"] = nativeName.toLower();
		auto nativeBatch = arrangement({nativeArgs});
		assert(PrepareFolder(&owner, offered, nativeBatch).isEmpty());
		assert(nativeBatch.snapshot["folders"].toArray()[0].toObject()["name"] == nativeName);
		assert(nativeBatch.snapshot["folders"].toArray()[0].toObject()["emoji"] == nativeIcon);
		result = Submit(owner, nativeBatch);
		assert(result.success && owner.data().filters.list()[2].titleText().text == nativeName);
		assert(owner.data().filters.list()[2].iconEmoji() == nativeIcon);
		nativeBatch.undo = result.undo;
		assert(Submit(owner, nativeBatch).success);
		assert(owner.data().filters.list()[2].tl().value == native.tl().value);
		auto nativeDelete = Card("delete");
		nativeDelete.args["folder"] = nativeName.toLower();
		assert(PrepareFolder(&owner, offered, nativeDelete).isEmpty());
		assert(nativeDelete.title.contains(nativeName));
		result = Submit(owner, nativeDelete);
		assert(result.success);
		nativeDelete.undo = result.undo;
		assert(Submit(owner, nativeDelete).success);
		assert(owner.data().filters.list()[2].tl().value == native.tl().value);
		owner.data().filters.remove(5);

		auto duplicate = arrangement({group("Same", {"c1"}), group("same", {"c2"})});
		assert(!PrepareFolder(&owner, offered, duplicate).isEmpty() && !duplicate.detail.isEmpty());
		auto foreign = arrangement({group("New", {"c99"})});
		assert(!PrepareFolder(&owner, offered, foreign).isEmpty());
		auto badEmoji = arrangement({group("New", {"c1"}, u"🙂🙂"_q)});
		assert(!PrepareFolder(&owner, offered, badEmoji).isEmpty());
		bob.allowed = false;
		foreign = arrangement({group("New", {"c2"})});
		assert(!PrepareFolder(&owner, offered, foreign).isEmpty());
		bob.allowed = true;
		owner.chatsLimit = 1;
		auto limited = arrangement({group("Work", {"c1", "c2"})});
		assert(!PrepareFolder(&owner, offered, limited).isEmpty() && limited.detail.contains("1"));
		owner.chatsLimit = 100;
		owner.folderLimit = 1;
		limited = arrangement({group("Work", {"c1"}), group("New", {"c1"})});
		assert(!PrepareFolder(&owner, offered, limited).isEmpty() && limited.detail.contains("0"));
		owner.folderLimit = 10;
		auto selected = arrangement({group("Renamed", {"c1"})});
		assert(PrepareFolder(&owner, offered, selected).isEmpty() && selected.chats.size() == 1);
		auto pending = arrangement({group("Work", {"c2"})});
		assert(PrepareFolder(&owner, offered, pending).isEmpty());
		owner.data().filters.set(Filter(2, "Work", 0, {&bob}));
		const auto beforeChanged = FolderRequests.size();
		assert(!Submit(owner, pending).success && FolderRequests.size() == beforeChanged);
		owner.data().filters.set(Filter(2, "Work", 0, {&alice}));

		auto partial = arrangement({group("First", {"c1"}), group("Second", {"c2"}), group("Third", {"c1"})});
		assert(PrepareFolder(&owner, offered, partial).isEmpty());
		FolderFailAt = FolderRequests.size() + 3;
		result = Submit(owner, partial);
		assert(!result.success && result.undo["folders"].toArray().size() == 2);
		assert(result.result.contains("First") && result.result.contains("Second") && result.result.contains("Third"));
		assert(owner.data().filters.list().size() == 4);
		FolderFailAt = -1;
		partial.undo = result.undo;
		const auto first = owner.data().filters.list()[2];
		owner.data().filters.set(first.withTitle({{u"Changed"_q}, false}));
		const auto beforeUndo = FolderRequests.size();
		assert(!Submit(owner, partial).success && FolderRequests.size() == beforeUndo);
		owner.data().filters.set(first);
		owner.folderLimit = 1;
		FolderFailAt = FolderRequests.size() + 2;
		result = Submit(owner, partial);
		assert(!result.success && result.undo["folders"].toArray().size() == 1);
		assert(owner.data().filters.list().size() == 3);
		FolderFailAt = -1;
		partial.undo = result.undo;
		assert(Submit(owner, partial).success);
		assert(owner.data().filters.list().size() == 2);
		assert(owner.data().filters.list()[1].tl().value == previous);
	}

	{
		auto owner = Main::Session();
		owner.chatsLimit = 250;
		auto histories = std::vector<History>(251);
		auto offered = ToolLabels();
		auto chats = QJsonArray();
		for (auto i = 0; i != int(histories.size()); ++i) {
			histories[i].owner = &owner;
			histories[i].id = 1000 + i;
			owner.data().histories.push_back(&histories[i]);
			offered.chats.push_back(&histories[i]);
			chats.append(u"c%1"_q.arg(i + 1));
		}
		const auto arrangement = [&](QJsonArray selected) {
			auto value = ActionCard();
			value.name = "arrange_folders";
			value.args = {{"folders", QJsonArray{QJsonObject{
				{"name", "Large"}, {"emoji", QJsonValue()}, {"chats", selected}}}}};
			return value;
		};
		auto selected = chats;
		selected.removeLast();
		auto large = arrangement(selected);
		const auto requests = FolderRequests.size();
		assert(PrepareFolder(&owner, offered, large).isEmpty());
		assert(FolderRequests.size() == requests);
		assert(large.chats.size() == 250);
		assert(large.snapshot["folders"].toArray()[0].toObject()["total"] == 250);
		auto tooLarge = arrangement(chats);
		const auto error = PrepareFolder(&owner, offered, tooLarge);
		assert(error.contains("1 chats do not fit") && error.contains("250"));
		assert(tooLarge.detail.contains(u"— 1."_q));
		assert(FolderRequests.size() == requests);
		owner.chatsLimit = 100;
		auto lowerLimit = arrangement(selected);
		assert(PrepareFolder(&owner, offered, lowerLimit).contains("150 chats do not fit"));
		assert(lowerLimit.detail.contains(u"— 150."_q));
		const auto afterLimitChange = Submit(owner, large);
		assert(!afterLimitChange.success && afterLimitChange.result.contains(u"— 150."_q));
		assert(FolderRequests.size() == requests);
		owner.chatsLimit = 250;
		std::set<History*> existing;
		for (auto i = 0; i != 50; ++i) existing.insert(&histories[i]);
		owner.data().filters.set(Filter(2, "Large", 0, existing));
		auto overlap = arrangement(selected);
		assert(PrepareFolder(&owner, offered, overlap).isEmpty());
		assert(overlap.snapshot["folders"].toArray()[0].toObject()["total"] == 250);
		auto additions = chats;
		for (auto i = 0; i != 50; ++i) additions.removeFirst();
		auto plusExisting = arrangement(additions);
		assert(PrepareFolder(&owner, offered, plusExisting).contains("1 chats do not fit"));
		assert(plusExisting.detail.contains(u"— 1."_q));
		assert(FolderRequests.size() == requests);
	}

}
