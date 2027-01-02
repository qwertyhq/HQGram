#include "ayu/ai/hq_ai_digest.h"

#include "ayu/ai/hq_ai_action_digest_logic.h"
#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_provider.h"
#include "ayu/ai/hq_ai_text.h"
#include "data/data_chat_filters.h"
#include "data/data_channel.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "dialogs/dialogs_main_list.h"
#include "dialogs/dialogs_row.h"
#include "history/history.h"
#include "main/main_session.h"

#include <QtCore/QLocale>

#include <algorithm>

namespace HqAi {
namespace {

const Data::ChatFilter *DigestFolder(Main::Session *session, int id) {
	for (const auto &filter : session->data().chatsFilters().list()) {
		if (filter.id() && filter.id() == id) return &filter;
	}
	return nullptr;
}

QString DayText(const QJsonArray &days) {
	if (days.empty()) return Text("every day", "каждый день");
	const auto names = QStringList{"mon", "tue", "wed", "thu", "fri", "sat", "sun"};
	const auto locale = QLocale(Ayu::UseRussian() ? "ru_RU" : "en_US");
	auto result = QStringList();
	for (const auto &day : days) result.push_back(locale.dayName(names.indexOf(day.toString()) + 1, QLocale::ShortFormat));
	return result.join(Text(", ", ", "));
}

QString ChatCount(int count) {
	if (!Ayu::UseRussian()) return QString::number(count)
		+ (count == 1 ? u" chat"_q : u" chats"_q);
	const auto one = count % 10 == 1 && count % 100 != 11;
	const auto few = count % 10 >= 2 && count % 10 <= 4
		&& (count % 100 < 12 || count % 100 > 14);
	return QString::number(count) + (one ? u" чат"_q : few ? u" чата"_q : u" чатов"_q);
}

std::vector<History*> DigestPeers(Main::Session *session, const Data::ChatFilter &filter) {
	auto result = std::vector<History*>();
	const auto add = [&](History *history) {
		if (!history || &history->session() != session || !Allowed(history) || !filter.contains(history)) return;
		const auto channel = history->peer->asChannel();
		if (channel && !channel->amIn()) return;
		if (std::find(result.begin(), result.end(), history) == result.end()) result.push_back(history);
	};
	for (const auto history : filter.always()) add(history);
	for (const auto row : *session->data().chatsFilters().chatsList(filter.id())->indexed()) add(row->key().history());
	std::sort(result.begin(), result.end(), [](History *a, History *b) {
		return a->peer->id.value < b->peer->id.value;
	});
	return result;
}

QJsonArray PeerIds(const std::vector<History*> &peers) {
	auto result = QJsonArray();
	for (const auto history : peers) result.append(QString::number(history->peer->id.value));
	return result;
}

std::vector<History*> StoredPeers(Main::Session *session, const QJsonObject &config) {
	auto result = std::vector<History*>();
	for (const auto &id : config["peers"].toArray()) {
		const auto history = session->data().historyLoaded(PeerId(id.toString().toULongLong()));
		if (!history || !Allowed(history) || !history->inChatList()) continue;
		const auto channel = history->peer->asChannel();
		if (channel && !channel->amIn()) continue;
		if (std::find(result.begin(), result.end(), history) == result.end()) result.push_back(history);
	}
	return result;
}

} // namespace

DigestFolderStatus CheckDigestFolder(Main::Session *session,
		const QJsonObject &config, QString *renamed) {
	auto &filters = session->data().chatsFilters();
	if (!filters.loaded()) {
		filters.load();
		return DigestFolderStatus::Loading;
	}
	const auto folder = DigestFolder(session, config["folderId"].toInt());
	if (!folder) return DigestFolderStatus::Missing;
	const auto name = config["folder"].toString();
	if (!name.isEmpty() && name != folder->titleText().text) {
		const auto peers = config["peers"].toArray();
		const auto current = DigestPeers(session, *folder);
		// Telegram can reuse the filter ID between two syncs.
		if (!current.empty() && std::none_of(current.begin(), current.end(), [&](History *history) {
			return peers.contains(QString::number(history->peer->id.value));
		})) {
			return DigestFolderStatus::Missing;
		}
		if (renamed && !current.empty()) *renamed = folder->titleText().text;
	}
	return DigestFolderStatus::Ready;
}

QString PrepareDigest(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	const auto args = ParseDigestAction(card.args);
	if (!args.error.isEmpty()) return args.error;
	if (!Enabled() && args.change != "pause" && args.change != "delete") return "assistant unavailable";
	const auto changing = args.change == "create" || args.change == "edit";
	auto folder = static_cast<const Data::ChatFilter*>(nullptr);
	if (args.source == "folder" && !args.folder.isEmpty()) {
		if (!session->data().chatsFilters().loaded()) return "folders unavailable";
		for (const auto &filter : session->data().chatsFilters().list()) {
			if (!filter.id() || filter.titleText().text.compare(args.folder, Qt::CaseInsensitive) != 0) continue;
			if (folder) return "ambiguous folder";
			folder = &filter;
		}
	}
	auto chosen = std::vector<History*>();
	for (const auto &label : args.chats) {
		const auto history = labels.history(label);
		if (!history || &history->session() != session || !Allowed(history)
			|| !history->inChatList()) return "chat unavailable";
		const auto channel = history->peer->asChannel();
		if (channel && !channel->amIn()) return "chat unavailable";
		if (std::find(chosen.begin(), chosen.end(), history) != chosen.end()) return "duplicate chat";
		chosen.push_back(history);
	}
	const auto data = DigestData(session->uniqueId());
	auto stored = QJsonObject();
	for (const auto &value : data) {
		const auto item = value.toObject();
		const auto same = !args.name.isEmpty()
			? item["name"].toString().compare(args.name, Qt::CaseInsensitive) == 0
			: DigestSource(item) == args.source && (args.source == "folder"
				? (folder ? item["folderId"].toInt() == folder->id()
					: item["name"].toString().compare(args.folder, Qt::CaseInsensitive) == 0)
				: args.source == "news" || item["peers"].toArray() == PeerIds(chosen));
		if (!same) continue;
		if (!stored.empty()) return "ambiguous digest";
		stored = item;
	}
	const auto saved = std::move(stored);
	if (args.change == "create" && !saved.empty()) return "digest already exists";
	if (args.change == "create" && data.size() >= 10) return "digest limit reached";
	if (saved.empty() && args.change != "create" && args.change != "run_now") return "digest not found";
	const auto source = args.source.isEmpty() ? DigestSource(saved) : args.source;
	if (!changing && !saved.empty()) {
		if (source != DigestSource(saved)
			|| (folder && folder->id() != saved["folderId"].toInt())
			|| (!chosen.empty() && PeerIds(chosen) != saved["peers"].toArray())) return "source changed";
	}
	if (source == "folder" && !folder && args.folder.isEmpty()) {
		folder = DigestFolder(session, saved["folderId"].toInt());
	}
	if (source == "folder" && !folder && args.change != "pause" && args.change != "delete") return "folder not found";
	if (source == "chats" && chosen.empty() && DigestSource(saved) == "chats") {
		chosen = StoredPeers(session, saved);
	}
	if (source == "chats" && chosen.empty() && args.change != "pause" && args.change != "delete") return "chats unavailable";
	const auto provider = ActiveProvider();
	const auto available = source == "folder" && folder ? DigestPeers(session, *folder)
		: source == "chats" ? chosen : std::vector<History*>();
	const auto future = source == "folder" && (card.args.contains("future") ? args.future
		: saved.empty() || saved["future"].toBool(true));
	card.args["future"] = future;
	card.sources = available;
	if (!saved.empty() && !changing && !future && source == "folder") {
		const auto permitted = saved["peers"].toArray();
		std::erase_if(card.sources, [&](History *history) {
			return !permitted.contains(QString::number(history->peer->id.value));
		});
	}
	card.chats.clear();
	card.text = ToolMessageText(args.focus);
	auto config = saved;
	if (config.empty()) {
		config = {{"id", QUuid::createUuid().toString(QUuid::WithoutBraces)},
			{"last", 0}, {"created", QDateTime::currentSecsSinceEpoch()}, {"enabled", true},
			{"failures", 0}, {"time", "20:00"}, {"days", QJsonArray()}};
	}
	const auto folderName = folder ? folder->titleText().text : saved["folder"].toString(saved["name"].toString());
	const auto digestName = !args.name.isEmpty() ? args.name : !saved.empty() ? saved["name"].toString()
		: source == "folder" ? folderName.left(60) : source == "news" ? Text("News", "Новости")
		: Text("Selected chats", "Выбранные чаты");
	if (digestName.isEmpty()) return "invalid name";
	for (const auto &value : data) {
		const auto item = value.toObject();
		if (item["id"] != config["id"]
			&& item["name"].toString().compare(digestName, Qt::CaseInsensitive) == 0) return "digest already exists";
	}
	config["name"] = digestName;
	config["source"] = source;
	if (source == "folder") {
		config["folderId"] = folder ? folder->id() : saved["folderId"].toInt();
		config["folder"] = folderName;
	} else {
		config.remove("folderId");
		config.remove("folder");
	}
	if (changing || saved.empty()) {
		config["focus"] = card.text;
		config["future"] = future;
		config["days"] = args.days;
		if (!args.time.isEmpty()) config["time"] = args.time;
		if (saved.empty() || source != DigestSource(saved) || source == "folder" || !args.chats.isEmpty()) {
			config["peers"] = PeerIds(card.sources);
		}
	} else {
		card.text = card.args["focus"].isNull() ? saved["focus"].toString() : ToolMessageText(args.focus);
		if (args.change == "resume" || args.change == "run_now") {
			config["focus"] = card.text;
			config["future"] = future;
		}
	}
	if (changing || args.change == "resume") config["created"] = QDateTime::currentSecsSinceEpoch();
	if (args.change == "pause") config["enabled"] = false;
	if (args.change == "resume") {
		config["enabled"] = true;
		config["failures"] = 0;
	}
	if (args.change != "pause" && args.change != "delete") config["provider"] = provider.id;
	card.snapshot = {{"config", config}, {"saved", saved}, {"peers", PeerIds(available)},
		{"provider", provider.id}, {"provider_name", provider.name}, {"source", source},
		{"folderId", config.value("folderId")}, {"folder_name", folderName}};
	card.title = args.change == "create" ? Text("Create digest", "Создать сводку")
		: args.change == "edit" ? Text("Edit digest", "Изменить сводку")
		: args.change == "pause" ? Text("Pause digest", "Приостановить сводку")
		: args.change == "resume" ? Text("Resume digest", "Возобновить сводку")
		: args.change == "delete" ? Text("Delete digest", "Удалить сводку")
		: Text("Make digest now", "Сделать сводку сейчас");
	card.title += Text(" “%1”", " «%1»").arg(ToolMessageText(digestName));
	const auto name = ToolMessageText(provider.name.isEmpty() ? u"ChatGPT"_q : provider.name);
	const auto count = int(card.sources.size());
	card.detail = source == "folder" ? Text("Folder “%1” · %2", "Папка «%1» · %2")
		.arg(ToolMessageText(folderName), ChatCount(count))
		: source == "news" ? Text("News tab · Added and For you · Public channels only",
			"Вкладка «Новости» · Добавленные и Для вас · Только открытые каналы")
		: Text("Selected chats · %1", "Выбранные чаты · %1").arg(ChatCount(count));
	if (source == "chats") {
		auto titles = QStringList();
		for (const auto history : card.sources) titles.push_back(ToolMessageText(history->peer->name()));
		card.detail += '\n' + titles.join(u", "_q);
	}
	if (args.change == "pause" || args.change == "delete") {
		card.detail += '\n' + Text("No new messages will be read. Existing issues stay in your conversations.",
			"Новые сообщения читать не буду. Готовые выпуски останутся в разговорах.");
	} else {
		card.detail += '\n' + (args.change == "run_now"
			? Text("The assistant will now read new messages from these sources and send them to %1.",
				"Помощник сейчас сам прочитает новые сообщения этих источников и отправит их в %1.").arg(name)
			: Text("At %1, %2, the assistant will automatically read new messages from these sources and send them to %3.",
				"%2 в %1 помощник сам прочитает новые сообщения этих источников и отправит их в %3.")
				.arg(config["time"].toString(), [&] {
					auto days = DayText(config["days"].toArray());
					if (!days.isEmpty()) days[0] = days[0].toUpper();
					return days;
				}(), name));
		card.detail += '\n' + (source == "news"
			? Text("Up to 200 posts from each feed. Private, password-protected and unavailable channels are excluded.",
				"До 200 постов каждой ленты. Закрытые, защищённые паролем и недоступные каналы исключаются.")
			: source == "chats"
			? Text("Up to 1000 messages per chat or topic. Locked and unavailable chats are skipped.",
				"До 1000 сообщений на чат или тему. Чаты под замком и недоступные чаты пропускаются.")
			: Text("Up to 500 chats and 1000 messages per chat or topic. Password-protected and unavailable chats are excluded.",
				"До 500 чатов и 1000 сообщений на чат или тему. Закрытые паролем и недоступные чаты исключаются."));
		card.detail += '\n' + Text("This digest runs on this computer while the app is open. Chats are not marked as read.",
			"Сводка работает на этом компьютере, пока программа открыта. Чаты прочитанными не отмечаются.");
	}
	return {};
}

void SubmitDigest(Main::Session *session, ActionCard card, ActionDone done) {
	auto current = card;
	auto labels = ToolLabels();
	if (current.args.value("source") == "chats" && current.args.value("chats").isArray()) {
		auto chats = QJsonArray();
		for (const auto history : card.sources) chats.append(labels.chatLabel(history));
		current.args["chats"] = chats;
	}
	const auto error = PrepareDigest(session, labels, current);
	auto expected = card.snapshot;
	auto actual = current.snapshot;
	expected.remove("config");
	actual.remove("config");
	if (!error.isEmpty() || expected != actual) { done({false, {}, "changed"}); return; }
	const auto change = card.args["change"].toString();
	auto config = current.snapshot["config"].toObject();
	if (change == "create" || change == "edit" || change == "resume" || change == "run_now") {
		if (card.text.size() > 500) { done({false, {}, "invalid focus"}); return; }
		config["focus"] = ToolMessageText(card.text);
		config["future"] = DigestSource(config) == "folder" && card.args["future"].toBool(true);
	}
	if (change == "create" || change == "edit" || change == "resume") {
		config["created"] = QDateTime::currentSecsSinceEpoch();
	}
	const auto saved = card.snapshot["saved"].toObject();
	const auto temporary = change == "run_now" && DigestRunOverride(saved, config);
	const auto persistent = PersistentDigestConfig(change, saved, config);
	const auto mutation = ChangeDigestData(DigestData(session->uniqueId()), change, saved, persistent);
	if (!mutation.error.isEmpty()) { done({false, {}, mutation.error}); return; }
	if (!(change == "run_now" && saved.empty()) && !SaveDigestData(session->uniqueId(), mutation.data)) {
		done({false, {}, "storage failed"}); return;
	}
	if (change == "run_now") {
		if (saved.empty() || temporary) RunOnce(session, config);
		else StartDigest(session, config["id"].toString());
	}
	done({true, change == "run_now" ? Text("Digest started", "Сводка запущена")
		: change == "delete" ? Text("Digest deleted", "Сводка удалена")
		: change == "pause" ? Text("Digest paused", "Сводка приостановлена")
		: Text("Saved", "Сохранено"), {}, {}});
}

QJsonArray DigestState(Main::Session *session) {
	auto result = QJsonArray();
	for (const auto &value : DigestData(session->uniqueId())) {
		const auto config = value.toObject();
		const auto folder = DigestFolder(session, config["folderId"].toInt());
		const auto folderName = folder ? folder->titleText().text
			: config["folder"].toString(config["name"].toString());
		result.append(DigestStateEntry(config, ToolMessageText(folderName), ActiveProvider().id));
	}
	return result;
}

} // namespace HqAi
