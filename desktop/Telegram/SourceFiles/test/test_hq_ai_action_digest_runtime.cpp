#include "test_hq_ai_action_digest_fakes.h"
#include "ayu/ai/hq_ai_provider.h"

#include <cassert>
#include <iostream>
#include <source_location>

namespace {
QJsonArray Saved;
int Started = 0;
int Once = 0;
int Checks = 0;

void Check(bool value, const std::source_location location = std::source_location::current()) {
	++Checks;
	if (!value) std::cerr << "Failed at " << location.line() << ", check " << Checks << std::endl;
	assert(value);
}

QJsonObject Args(QString source, QString name, QString change = "create") {
	return {{"change", change}, {"source", source}, {"name", name},
		{"folder", source == "folder" ? QJsonValue("Clients") : QJsonValue()},
		{"chats", source == "chats" ? QJsonValue(QJsonArray{"c1", "c2"}) : QJsonValue()},
		{"time", change == "create" || change == "edit" ? QJsonValue("09:00") : QJsonValue()},
		{"days", QJsonArray{"mon", "fri"}}, {"focus", "Decisions"}};
}

QJsonObject Existing(QString name, QString change) {
	auto result = Args({}, name, change);
	result["source"] = QJsonValue();
	return result;
}

bool Submit(Main::Session *session, HqAi::ActionCard card) {
	auto completed = false;
	auto success = false;
	HqAi::SubmitDigest(session, card, [&](HqAi::ActionResult result) {
		completed = true;
		success = result.success;
	});
	Check(completed);
	return success;
}
} // namespace

namespace HqAi {
Provider ActiveProvider() { return {}; }
bool Enabled() { return true; }
QJsonArray DigestData(quint64) { return Saved; }
bool SaveDigestData(quint64, QJsonArray data) { Saved = std::move(data); return true; }
QString Text(const char *english, const char *) { return QString::fromUtf8(english); }
QString ToolMessageText(QString text) { return text; }
bool Allowed(History *history) { return history && history->allowed; }
void RunOnce(Main::Session *, QJsonObject) { ++Once; }
void StartDigest(Main::Session *, QString) { ++Started; }
QString ToolLabels::chatLabel(History *history) {
	auto found = std::find(chats.begin(), chats.end(), history);
	if (found == chats.end()) {
		chats.push_back(history);
		found = chats.end() - 1;
	}
	return "c" + QString::number(found - chats.begin() + 1);
}
History *ToolLabels::history(const QString &label) const {
	const auto index = label.mid(1).toInt() - 1;
	return label.startsWith('c') && index >= 0 && index < int(chats.size()) ? chats[index] : nullptr;
}
} // namespace HqAi

int main() {
	using namespace HqAi;
	auto session = Main::Session();
	auto peer1 = PeerData{PeerId(1), "Alice"};
	auto peer2 = PeerData{PeerId(2), "Bob"};
	auto first = History();
	auto second = History();
	first.peer = &peer1;
	first.owner = &session;
	second.peer = &peer2;
	second.owner = &session;
	session.storage.histories = {{1, &first}, {2, &second}};
	session.storage.filters.values = {{7, "Clients", {&first, &second}}, {8, "Other", {&first}}};
	auto labels = ToolLabels();
	labels.chats = {&first, &second};
	for (const auto source : {"folder", "chats", "news"}) {
		auto card = ActionCard();
		card.args = Args(source, source);
		const auto before = Saved;
		Check(PrepareDigest(&session, labels, card).isEmpty());
		Check(Saved == before);
		Check(Submit(&session, card));
	}
	Check(Saved.size() == 3);
	Check(DigestState(&session).size() == 3);
	const auto config = QJsonObject{{"folderId", 7}, {"folder", "Clients"}, {"peers", QJsonArray{"1"}}};
	auto &folder = session.storage.filters.values[0];
	folder.title = "Renamed";
	auto renamed = QString();
	Check(CheckDigestFolder(&session, config, &renamed) == DigestFolderStatus::Ready);
	Check(renamed == folder.title);
	folder.chats = {&second};
	Check(CheckDigestFolder(&session, config) == DigestFolderStatus::Missing);
	auto updated = config;
	updated["folder"] = renamed;
	Check(CheckDigestFolder(&session, updated) == DigestFolderStatus::Ready);
	folder.title = "Clients";
	Check(CheckDigestFolder(&session, config) == DigestFolderStatus::Ready);
	folder.chats = {&first, &second};
	for (const auto source : {"folder", "chats", "news"}) {
		for (const auto change : {"edit", "pause", "resume", "run_now"}) {
			auto card = ActionCard();
			card.args = Existing(source, change);
			if (QString(change) == "edit") {
				card.args["focus"] = QJsonValue();
				card.args["days"] = QJsonValue();
			}
			Check(PrepareDigest(&session, labels, card).isEmpty());
			if (QString(change) == "edit") {
				Check(card.text.isEmpty());
				Check(card.snapshot["config"].toObject()["days"].toArray().isEmpty());
			}
			Check(Submit(&session, card));
		}
	}
	Check(Started == 3 && Once == 0);
	auto wrong = ActionCard();
	wrong.args = Args("folder", "folder", "run_now");
	wrong.args["folder"] = "Other";
	Check(!PrepareDigest(&session, labels, wrong).isEmpty());
	wrong.args = Args("chats", "chats", "resume");
	wrong.args["chats"] = QJsonArray{"c2"};
	Check(!PrepareDigest(&session, labels, wrong).isEmpty());
	wrong.args = Args("folder", "folder", "edit");
	wrong.args["folder"] = "Missing";
	Check(!PrepareDigest(&session, labels, wrong).isEmpty());
	wrong.args = Existing("folder", "edit");
	wrong.args["source"] = "chats";
	Check(!PrepareDigest(&session, labels, wrong).isEmpty());
	second.listed = false;
	wrong.args = Args("chats", "Removed");
	Check(!PrepareDigest(&session, labels, wrong).isEmpty());
	second.listed = true;
	auto unsubscribed = ChannelData();
	unsubscribed.member = false;
	peer2.channel = &unsubscribed;
	wrong.args = Args("chats", "Unsubscribed");
	Check(!PrepareDigest(&session, labels, wrong).isEmpty());
	peer2.channel = nullptr;

	auto stale = ActionCard();
	stale.args = Args("chats", "chats", "edit");
	Check(PrepareDigest(&session, labels, stale).isEmpty());
	second.allowed = false;
	Check(!Submit(&session, stale));
	second.allowed = true;
	session.storage.histories.erase(2);
	auto missing = ActionCard();
	missing.args = Existing("chats", "run_now");
	Check(PrepareDigest(&session, {}, missing).isEmpty());
	Check(missing.sources == std::vector<History*>({&first}));
	session.storage.histories[2] = &second;
	for (const auto source : {"folder", "chats", "news"}) {
		auto card = ActionCard();
		card.args = Existing(source, "delete");
		Check(PrepareDigest(&session, {}, card).isEmpty());
		Check(Submit(&session, card));
	}
	Check(Saved.empty());
	Saved = QJsonArray{QJsonObject{{"id", "legacy"}, {"folderId", 7}, {"name", "Clients"},
		{"peers", QJsonArray{"1", "2"}}, {"future", false}, {"last", 123}, {"time", "18:00"},
		{"days", QJsonArray()}, {"focus", "Legacy focus"}, {"provider", ""}, {"enabled", true}}};
	auto legacy = ActionCard();
	legacy.args = {{"change", "edit"}, {"folder", "Clients"}, {"time", QJsonValue()},
		{"days", QJsonValue()}, {"focus", QJsonValue()}};
	Check(PrepareDigest(&session, labels, legacy).isEmpty());
	const auto legacyConfig = legacy.snapshot["config"].toObject();
	Check(legacyConfig["source"] == "folder" && legacyConfig["last"].toInt() == 123);
	Check(legacyConfig["time"] == "18:00" && !legacyConfig["future"].toBool());
	Check(Submit(&session, legacy));
	session.storage.filters.values.clear();
	auto deletedFolder = ActionCard();
	deletedFolder.args = Existing("Clients", "pause");
	Check(PrepareDigest(&session, {}, deletedFolder).isEmpty());
	Check(Submit(&session, deletedFolder));
	Check(!Saved[0].toObject()["enabled"].toBool());
	std::cout << "digest action runtime: " << Checks << " checks passed\n";
}
