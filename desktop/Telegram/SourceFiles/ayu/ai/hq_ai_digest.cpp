#include "ayu/ai/hq_ai_digest.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_chat_list.h"
#include "ayu/ai/hq_ai_chat.h"
#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_digest_logic.h"
#include "ayu/ai/hq_ai_digest_run_logic.h"
#include "ayu/ai/hq_ai_provider.h"
#include "ayu/ai/hq_ai_text.h"
#include "data/data_chat_filters.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "history/history.h"
#include "main/main_session.h"
#include "window/window_session_controller.h"
#include "rpl/event_stream.h"

#include <QtCore/QPointer>
#include <QtCore/QSet>
#include <QtCore/QTimer>
#include <map>

namespace HqAi {
namespace {

struct Schedule {
	QTimer timer;
	QMap<QString, QJsonObject> running;
	QMap<QString, QString> progress;
	QSet<QString> detached;
};

std::map<Main::Session*, Schedule> Schedules;
rpl::event_stream<> Updates;

bool SameRun(QJsonObject current, const QJsonObject &expected) {
	current.remove("_stopping");
	return current == expected;
}

QString FolderGone() {
	return Text("Folder deleted or replaced. Digest paused.",
		"Папка удалена или заменена. Сводка приостановлена.");
}

void CheckFolders(Main::Session *session) {
	if (!session->data().chatsFilters().loaded()) return;
	auto &state = Schedules.at(session);
	const auto missing = [&](const QJsonObject &config, QString *renamed = nullptr) {
		return config["folderId"].toInt() > 0
			&& CheckDigestFolder(session, config, renamed) == DigestFolderStatus::Missing;
	};
	auto notify = false;
	for (const auto &id : state.running.keys()) {
		if (!missing(state.running.value(id))) continue;
		state.running.remove(id);
		state.progress[id] = FolderGone();
		notify = true;
	}
	auto data = DigestData(session->uniqueId());
	auto changed = false;
	for (auto i = 0; i != data.size(); ++i) {
		auto config = data.at(i).toObject();
		const auto id = config["id"].toString();
		auto renamed = QString();
		if (!state.detached.contains(id) && !missing(config, &renamed)) {
			if (renamed.isEmpty() || state.running.contains(id)) continue;
			config["folder"] = renamed;
			data[i] = config;
			changed = true;
			continue;
		}
		notify |= config["enabled"].toBool() && !state.detached.contains(id);
		state.detached.insert(id);
		config["enabled"] = false;
		config.remove("folderId");
		data[i] = config;
		changed = true;
	}
	if (changed && SaveDigestData(session->uniqueId(), data)) state.detached.clear();
	if (notify) {
		Updates.fire({});
		if (Enabled() && !SigningIn()) NotifyDigest(session, FolderGone(), {});
	}
}

void WaitForFolder(Main::Session *session, QJsonObject config,
		std::function<void(DigestIssue)> finish, int attempts = 0) {
	if (!DigestActive(session, config)) {
		finish({});
		return;
	}
	const auto status = CheckDigestFolder(session, config);
	if (status == DigestFolderStatus::Missing) {
		finish({ {}, FolderGone() });
	} else if (status == DigestFolderStatus::Ready) {
		RunDigest(session, config, std::move(finish));
	} else if (attempts >= 60) {
		finish({ {}, Text("Could not load folders.", "Не удалось загрузить папки.") });
	} else {
		QTimer::singleShot(500, &Schedules.at(session).timer, [=] {
			WaitForFolder(session, config, finish, attempts + 1);
		});
	}
}

int FindDigest(const QJsonArray &data, const QString &id) {
	for (auto i = 0; i < data.size(); ++i) {
		if (data[i].toObject()["id"] == id) {
			return i;
		}
	}
	return -1;
}

void Launch(Main::Session *session, QJsonObject config, bool once, bool manual) {
	auto &state = Schedules.at(session);
	const auto key = config["id"].toString();
	if (state.running.contains(key)) {
		return;
	}
	const auto now = QDateTime::currentDateTime();
	const auto source = config.value("source").toString("folder");
	config["_once"] = once;
	config["_run"] = QUuid::createUuid().toString();
	state.running[key] = config;
	if (state.progress.size() > 20) {
		for (const auto &old : state.progress.keys()) {
			if (!state.running.contains(old)) {
				state.progress.remove(old);
			}
		}
	}
	state.progress[key] = Text("Loading chats…", "Загружаю чаты…");
	if (config.value("_missed").toBool()) {
		AssistantDialog(session)->beginMissed(key);
	} else if (manual) {
		ShowDigestProgress(session, key);
	}
	const auto guard = QPointer<QTimer>(&state.timer);
	const auto finish = [=](DigestIssue issue) {
		if (!guard || Schedules.find(session) == Schedules.end()) {
			return;
		}
		const auto active = DigestActive(session, config);
		auto &state = Schedules.at(session);
		if (!SameRun(state.running.value(key), config)) {
			return;
		}
		const auto stopped = DigestStopping(session, config);
		state.running.remove(key);
		state.progress.remove(key);
		const auto missed = config.value("_missed").toBool();
		const auto show = missed && AssistantDialog(session)->finishMissed(key);
		if (!active) {
			Updates.fire({});
			return;
		}
		if (missed && !issue.error.isEmpty()) {
			issue.text += u"\n\n"_q + issue.error;
			issue.error.clear();
		}
		const auto name = config["name"].toString();
		auto conversation = u"digest:"_q + key + ':' + config["_run"].toString();
		if (issue.error.isEmpty() && !AssistantDialog(session)->saveDigest(
				conversation, name + u" · "_q + now.toString(u"dd.MM.yyyy HH:mm"_q),
				issue.text, issue.labels)) {
			issue.error = Text("Could not save the digest.", "Не удалось сохранить сводку.");
		}
		const auto failed = !issue.error.isEmpty();
		auto title = failed ? issue.error
			: Text("%1: %2 waiting for a reply", "%1: %2 ждут ответа").arg(name).arg(issue.waiting);
		if (!once) {
			auto data = DigestData(session->uniqueId());
			const auto i = FindDigest(data, key);
			if (i < 0) {
				return;
			}
			auto updated = data[i].toObject();
			const auto failures = failed ? updated["failures"].toInt() + 1 : 0;
			updated["failures"] = failures;
			if (!failed && issue.read) {
				updated["last"] = DigestLastSecond(config, now.toSecsSinceEpoch());
			} else if (failed && source == "folder" && CheckDigestFolder(session, config)
					== DigestFolderStatus::Missing) {
				updated["enabled"] = false;
				updated.remove("folderId");
			} else if (failures >= 3) {
				updated["enabled"] = false;
				title += Text(" Paused after three failures.",
					" После трёх ошибок сводка приостановлена.");
			}
			data[i] = updated;
			if (!SaveDigestData(session->uniqueId(), data)) {
				title = Text("Could not save digest settings.", "Не удалось сохранить настройки сводки.");
			}
		}
		if (manual) {
			state.progress[key] = title;
		}
		Updates.fire({});
		if (show && !failed) {
			AssistantDialog(session)->selectConversation(conversation);
		}
		if (!stopped && (!show || failed || !ChatInFocus(session))) {
			NotifyDigest(session, title, failed ? QString() : conversation);
		}
	};
	if (config.value("_missed").toBool() || source == "news") {
		RunDigest(session, config, finish);
		return;
	}
	LoadChatList(&state.timer, session, [=](bool complete) {
		if (!DigestActive(session, config)) {
			finish({});
		} else if (!complete) {
			finish({ {}, Text("Could not load chats for the digest.",
				"Не удалось загрузить чаты для сводки.") });
		} else if (source == "chats") {
			RunDigest(session, config, finish);
		} else {
			WaitForFolder(session, config, finish);
		}
	});
}

void Start(Main::Session *session, const QString &id, bool automatic) {
	if (!Enabled() || SigningIn() || Schedules.at(session).running.contains(id)
		|| Schedules.at(session).detached.contains(id)) {
		return;
	}
	auto data = DigestData(session->uniqueId());
	const auto i = FindDigest(data, id);
	if (i < 0) {
		return;
	}
	auto config = data[i].toObject();
	const auto now = QDateTime::currentDateTime();
	const auto due = DigestDue(config, now);
	if (config["provider"] != ActiveProvider().id || (automatic && due.isEmpty())) {
		return;
	}
	if (!due.isEmpty()) {
		config["started"] = due;
	}
	config["attempt"] = now.toSecsSinceEpoch();
	data[i] = config;
	if (SaveDigestData(session->uniqueId(), data)) {
		Launch(session, config, false, !automatic);
	}
}

} // namespace

bool DigestActive(Main::Session *session, const QJsonObject &config) {
	const auto found = Schedules.find(session);
	const auto key = config["id"].toString();
	if (found == Schedules.end() || !SameRun(found->second.running.value(key), config)
		|| !Enabled() || SigningIn() || ActiveProvider().id != config["provider"].toString()) {
		return false;
	}
	if (config["_once"].toBool()) {
		return true;
	}
	const auto data = DigestData(session->uniqueId());
	const auto i = FindDigest(data, key);
	auto expected = config;
	expected.remove("_once");
	expected.remove("_run");
	return i >= 0 && data[i].toObject() == expected;
}

bool DigestRunning(Main::Session *session, QString id) {
	const auto i = Schedules.find(session);
	return i != Schedules.end() && i->second.running.contains(id);
}

bool DigestStopping(Main::Session *session, const QJsonObject &config) {
	const auto found = Schedules.find(session);
	return found != Schedules.end()
		&& found->second.running.value(config["id"].toString())["_stopping"].toBool();
}

void StopDigest(Main::Session *session, QString id) {
	if (DigestRunning(session, id)) {
		auto &state = Schedules.at(session);
		if (state.running.value(id)["_missed"].toBool()) {
			state.running[id]["_stopping"] = true;
		} else {
			state.running.remove(id);
		}
		state.progress[id] = Text("Stopped", "Остановлено");
		Updates.fire({});
	}
}

rpl::producer<> DigestUpdates() {
	return Updates.events();
}

QString DigestProgress(Main::Session *session, QString id) {
	return Schedules.contains(session) ? Schedules.at(session).progress.value(id) : QString();
}

void DigestProgressUpdate(Main::Session *session, const QJsonObject &config, QString text) {
	if (DigestActive(session, config)) {
		Schedules.at(session).progress[config["id"].toString()] = text;
		if (config.value("_missed").toBool()) {
			AssistantDialog(session)->updateMissed(config["id"].toString(), std::move(text));
		}
		Updates.fire({});
	}
}

void StartDigests(Main::Session *session) {
	auto &state = Schedules[session];
	session->lifetime().add([=] { Schedules.erase(session); });
	session->data().chatsFilters().changed() | rpl::on_next([=] {
		CheckFolders(session);
	}, session->lifetime());
	ProviderChanges() | rpl::on_next([=] {
		Schedules.at(session).running.clear();
		Schedules.at(session).progress.clear();
		Updates.fire({});
	}, session->lifetime());
	const auto check = [=] {
		if (Enabled() && !SigningIn()) {
			if (!Schedules.at(session).detached.empty()) CheckFolders(session);
			for (const auto &item : DigestData(session->uniqueId())) {
				Start(session, item.toObject()["id"].toString(), true);
			}
		}
	};
	QObject::connect(&state.timer, &QTimer::timeout, check);
	state.timer.start(60000);
	QTimer::singleShot(0, &state.timer, [=] {
		CheckFolders(session);
		check();
	});
}

void StartDigest(Main::Session *session, QString id) {
	Start(session, id, false);
}

void RunOnce(Main::Session *session, QJsonObject config) {
	if (Enabled() && !SigningIn() && config["provider"] == ActiveProvider().id) {
		Launch(session, std::move(config), true, true);
	}
}

void RunMissed(
		not_null<Window::SessionController*> controller,
		std::vector<History*> chats) {
	const auto session = &controller->session();
	if (!Enabled() || SigningIn()) {
		return;
	}
	auto peers = QJsonArray();
	for (const auto history : chats) {
		if (history && &history->session() == session && Allowed(history)) {
			const auto id = QString::number(history->peer->id.value);
			if (!peers.contains(id)) peers.append(id);
		}
	}
	if (peers.empty()) {
		return;
	}
	if (!Schedules.contains(session)) {
		StartDigests(session);
	}
	ShowChat(controller);
	Launch(session, {
		{ "id", QUuid::createUuid().toString() },
		{ "_missed", true },
		{ "name", Text("What I missed", "Что я пропустил") },
		{ "provider", ActiveProvider().id },
		{ "peers", peers },
	}, true, true);
}

} // namespace HqAi
