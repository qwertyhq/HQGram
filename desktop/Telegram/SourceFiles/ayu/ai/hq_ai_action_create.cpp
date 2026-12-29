#include "ayu/ai/hq_ai_action.h"

#include "api/api_common.h"
#include "api/api_polls.h"
#include "api/api_self_destruct.h"
#include "apiwrap.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_tools.h"
#include "ayu/utils/telegram_helpers.h"
#include "base/random.h"
#include "boxes/peers/edit_peer_common.h"
#include "data/data_chat_participant_status.h"
#include "data/data_peer.h"
#include "data/data_poll.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "main/main_app_config.h"
#include "main/main_session.h"
#include "main/session/send_as_peers.h"
#include "mtproto/mtproto_config.h"

#include <algorithm>

namespace HqAi {
namespace {

QString NormalizeCreateArguments(const QString &name, QJsonObject &args,
		int titleLimit, int maxOptions) {
	const auto labelValid = [](const QString &label) {
		const auto number = label.mid(1).toInt();
		return number > 0 && label == QString::fromLatin1("c") + QString::number(number);
	};
	if (name == "create_group") {
		if (args.size() != 2 || !args["title"].isString() || !args["people"].isArray()) {
			return QString::fromLatin1("invalid arguments");
		}
		const auto title = ToolMessageText(args["title"].toString());
		const auto people = args["people"].toArray();
		if (title.isEmpty() || title.size() > titleLimit || people.empty() || people.size() > 30) {
			return QString::fromLatin1("invalid group");
		}
		auto seen = QSet<QString>();
		for (const auto &value : people) {
			const auto label = value.toString();
			if (!value.isString() || !labelValid(label) || seen.contains(label)) {
				return QString::fromLatin1("invalid person label");
			}
			seen.insert(label);
		}
		args["title"] = title;
		return {};
	} else if (name != "create_poll" || args.size() != 5
		|| !args["chat"].isString() || !args["question"].isString()
		|| !args["options"].isArray() || !args["anonymous"].isBool()
		|| !args["several_answers"].isBool()) {
		return QString::fromLatin1("invalid arguments");
	}
	const auto label = args["chat"].toString();
	if (label != "me" && !labelValid(label)) return QString::fromLatin1("invalid chat label");
	const auto question = ToolMessageText(args["question"].toString());
	const auto options = args["options"].toArray();
	if (question.isEmpty() || question.size() > 255 || options.size() < 2
		|| options.size() > std::min(maxOptions, 10)) {
		return QString::fromLatin1("invalid poll");
	}
	auto cleaned = QJsonArray();
	for (const auto &value : options) {
		if (!value.isString()) return QString::fromLatin1("invalid poll option");
		const auto text = ToolMessageText(value.toString());
		if (text.isEmpty() || text.size() > 100) return QString::fromLatin1("invalid poll option");
		cleaned.append(text);
	}
	args["question"] = question;
	args["options"] = cleaned;
	return {};
}

bool EligibleGroupPerson(bool allowed, bool person, bool bot,
		bool inaccessible, bool self, bool service) {
	return allowed && person && !bot && !inaccessible && !self && !service;
}

bool SelectedPeople(const QJsonArray &offered, const QStringList &selected) {
	if (selected.empty() || selected.size() > 30) return false;
	auto seen = QSet<QString>();
	for (const auto &id : selected) {
		if (!offered.contains(id) || seen.contains(id)) return false;
		seen.insert(id);
	}
	return true;
}

bool CanPostPoll(bool allowed, bool canSend, bool paid, bool slowmode,
		bool broadcast, bool anonymous) {
	return allowed && canSend && !paid && !slowmode && (!broadcast || anonymous);
}

bool CreateGroupSizeAllowed(int selected, int limit) {
	return selected >= 1 && selected <= 30 && selected < limit;
}

QString PeerKey(History *history) {
	return QString::number(history->peer->id.value);
}

bool Person(History *history, Main::Session *session) {
	if (!history || &history->session() != session) return false;
	const auto user = history->peer->asUser();
	return EligibleGroupPerson(Allowed(history), user != nullptr,
		user && user->isBot(), user && user->isInaccessible(),
		user && user->isSelf(), history->peer->isServiceUser());
}

bool PollAllowed(History *history, Main::Session *session, const QJsonObject &args) {
	return history && &history->session() == session
		&& CanPostPoll(Allowed(history), Data::CanSend(history, ChatRestriction::SendPolls),
			history->peer->starsPerMessageChecked() > 0, history->peer->slowmodeApplied(),
			history->peer->isBroadcast(), args["anonymous"].toBool());
}

QJsonObject PollSnapshot(Main::Session *session, History *history, const QJsonObject &args) {
	return {{"peer", PeerKey(history)}, {"sender", QString::number(
		session->sendAsPeers().resolveChosen(history->peer)->id.value)},
		{"question", args["question"]}, {"options", args["options"]},
		{"anonymous", args["anonymous"]}, {"several_answers", args["several_answers"]}};
}

} // namespace

QString PrepareCreate(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	const auto error = NormalizeCreateArguments(card.name, card.args,
		Ui::EditPeer::kMaxGroupChannelTitle, session->appConfig().pollOptionsLimit());
	if (!error.isEmpty()) return error;
	card.chats.clear();
	card.lines.clear();
	if (card.name == u"create_group"_q) {
		auto people = QJsonArray();
		for (const auto &value : card.args["people"].toArray()) {
			const auto history = labels.history(value.toString());
			if (!Person(history, session)
				|| std::find(card.chats.begin(), card.chats.end(), history) != card.chats.end()) {
				return u"person unavailable"_q;
			}
			card.chats.push_back(history);
			people.append(PeerKey(history));
		}
		if (!CreateGroupSizeAllowed(int(card.chats.size()), session->serverConfig().chatSizeMax)) {
			return u"group member limit reached"_q;
		}
		card.title = card.args["title"].toString();
		card.detail = Text("Create group", "Создать группу");
		card.snapshot = {{"people", people}, {"title", card.title},
			{"ttl", session->api().selfDestruct().periodDefaultHistoryTTLCurrent()}};
		return {};
	}
	const auto label = card.args["chat"].toString();
	const auto history = label == u"me"_q
		? session->data().history(session->user()).get() : labels.history(label);
	if (!PollAllowed(history, session, card.args)) return u"polls unavailable in this chat"_q;
	card.chats = {history};
	card.title = Text("Create poll", "Создать опрос");
	card.text = card.args["question"].toString();
	for (const auto &option : card.args["options"].toArray()) {
		card.lines.push_back(QString::number(card.lines.size() + 1) + u". "_q + option.toString());
	}
	card.detail = (card.args["anonymous"].toBool()
		? Text("Anonymous", "Анонимный") : Text("Votes are visible", "Видно, кто голосовал"))
		+ u" · "_q + (card.args["several_answers"].toBool()
			? Text("Multiple answers", "Несколько ответов") : Text("One answer", "Один ответ"));
	const auto sender = session->sendAsPeers().resolveChosen(history->peer);
	if (!sender->isSelf() || history->peer->isBroadcast()) {
		card.detail += '\n' + Text("From: ", "От имени: ") + ToolMessageText(
			(history->peer->isBroadcast() && sender->isSelf()) ? history->peer->name() : sender->name());
	}
	card.snapshot = PollSnapshot(session, history, card.args);
	return {};
}

void SubmitCreate(Main::Session *session, ActionCard card, ActionDone done) {
	const auto error = NormalizeCreateArguments(card.name, card.args,
		Ui::EditPeer::kMaxGroupChannelTitle, session->appConfig().pollOptionsLimit());
	if (!error.isEmpty()) {
		done({false, {}, error});
		return;
	}
	if (card.name == u"create_group"_q) {
		auto selected = QStringList();
		auto inputs = QVector<MTPInputUser>();
		for (const auto history : card.chats) {
			if (!Person(history, session)) {
				done({false, {}, u"changed"_q});
				return;
			}
			selected.push_back(PeerKey(history));
			inputs.push_back(history->peer->asUser()->inputUser());
		}
		const auto ttl = session->api().selfDestruct().periodDefaultHistoryTTLCurrent();
		if (!CreateGroupSizeAllowed(int(selected.size()), session->serverConfig().chatSizeMax)
			|| !SelectedPeople(card.snapshot["people"].toArray(), selected)
			|| card.args["title"] != card.snapshot["title"] || ttl != card.snapshot["ttl"].toInt()) {
			done({false, {}, u"changed"_q});
			return;
		}
		session->api().request(MTPmessages_CreateChat(
			MTP_flags(MTPmessages_CreateChat::Flag::f_ttl_period),
			MTP_vector<MTPInputUser>(inputs), MTP_string(card.args["title"].toString()), MTP_int(ttl)
		)).done([session, done](const MTPmessages_InvitedUsers &result) {
			const auto &data = result.data();
			session->api().applyUpdates(data.vupdates());
			auto missing = QStringList();
			for (const auto &value : data.vmissing_invitees().v) {
				const auto user = session->data().userLoaded(value.data().vuser_id());
				const auto history = user ? session->data().history(user).get() : nullptr;
				missing.push_back(history && Allowed(history)
					? ToolMessageText(ChatTitle(history, Ayu::UseRussian()))
					: Text("Unavailable person", "Недоступный участник"));
			}
			done({true, missing.empty() ? Text("Group created", "Группа создана")
				: Text("Group created. Could not add: ", "Группа создана. Не удалось добавить: ")
					+ missing.join(u", "_q)});
		}).fail([done](const MTP::Error &) {
			done({false, Text("Could not create the group", "Не получилось создать группу"),
				u"telegram rejected request"_q});
		}).send();
		return;
	}
	if (card.chats.size() != 1 || !PollAllowed(card.chats.front(), session, card.args)
		|| PollSnapshot(session, card.chats.front(), card.args) != card.snapshot) {
		done({false, {}, u"changed"_q});
		return;
	}
	const auto history = card.chats.front();
	auto poll = PollData(&session->data(), base::RandomValue<uint64>());
	poll.question.text = card.args["question"].toString();
	for (const auto &value : card.args["options"].toArray()) {
		auto answer = PollAnswer();
		answer.text.text = value.toString();
		answer.option = QByteArray(1, char('0' + poll.answers.size()));
		poll.answers.push_back(std::move(answer));
	}
	using Flag = PollData::Flag;
	poll.setFlags((card.args["anonymous"].toBool() ? Flag() : Flag::PublicVotes)
		| (card.args["several_answers"].toBool() ? Flag::MultiChoice : Flag()));
	auto options = Api::SendOptions();
	options.skipComposerCleanup = true;
	options.skipAiRewrite = true;
	options.sendAs = session->sendAsPeers().resolveChosen(history->peer);
	applyGhostScheduling(session, options);
	auto action = Api::SendAction(history, options);
	action.clearDraft = false;
	const auto scheduled = action.options.scheduled;
	session->api().polls().create(poll, {}, std::move(action), [done, scheduled] {
		done({true, scheduled ? Text("Scheduled for ", "Запланировано на ")
			+ QDateTime::fromSecsSinceEpoch(scheduled).toString(u"dd.MM HH:mm"_q)
			: Text("Sent", "Отправлено")});
	}, [done](bool) {
		done({false, Text("Could not send", "Не получилось отправить"),
			u"telegram rejected request"_q});
	});
}

} // namespace HqAi
