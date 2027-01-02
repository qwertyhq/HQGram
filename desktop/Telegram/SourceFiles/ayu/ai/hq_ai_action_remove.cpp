#include "ayu/ai/hq_ai_action.h"

#include "ayu/ai/hq_ai_messages.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_tools.h"
#include "api/api_blocked_peers.h"
#include "apiwrap.h"
#include "data/data_channel.h"
#include "data/data_chat.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_components.h"
#include "main/main_session.h"
#include "mtproto/mtproto_response.h"

#include <QtCore/QRegularExpression>

#include <algorithm>
#include <memory>

namespace HqAi {
namespace {

QString RemoveArgsError(const QJsonObject &args) {
	const auto changes = QStringList{"leave", "clear_history", "delete_chat", "block", "unblock"};
	if (args.size() != 3 || !args["chats"].isArray() || !args["change"].isString()
		|| !args["for_everyone"].isBool() || !changes.contains(args["change"].toString())) {
		return u"invalid arguments"_q;
	}
	const auto chats = args["chats"].toArray();
	if (chats.empty() || chats.size() > 30) return u"invalid chat count"_q;
	auto seen = QSet<QString>();
	const auto label = QRegularExpression(u"\\Ac[1-9][0-9]*\\z"_q);
	for (const auto &value : chats) {
		const auto text = value.toString();
		if (!value.isString() || !label.match(text).hasMatch() || seen.contains(text)) {
			return u"invalid chat label"_q;
		}
		seen.insert(text);
	}
	return {};
}

QString RemovePolicyError(const QJsonObject &p, const QString &change) {
	if (!p["allowed"].toBool() || p["self"].toBool() || p["service"].toBool()
		|| p["frozen"].toBool()) return u"chat unavailable"_q;
	if ((change == "leave" || change == "delete_chat") && p["owner"].toBool()) {
		return u"owner"_q;
	}
	if (change == "leave" && (!p["group"].toBool() || !p["member"].toBool())) {
		return u"cannot leave"_q;
	}
	if ((change == "block" || change == "unblock") && !p["user"].toBool()) {
		return u"not a person"_q;
	}
	if (change == "clear_history" && (!p["clear"].toBool() || !p["known"].toBool())) {
		return u"history unavailable"_q;
	}
	return {};
}

QJsonObject RemoveSnapshot(QJsonObject policy, const QString &change) {
	const auto destructive = change == "clear_history" || change == "delete_chat";
	policy.remove("text");
	if (!destructive || (change == "delete_chat" && !policy["user"].toBool())) {
		policy.remove("last");
		policy.remove("edited");
		policy.remove("known");
	}
	if (!destructive) {
		policy.remove("clear");
		policy.remove("revoke");
		policy.remove("broadcast");
	}
	return policy;
}

bool RemoveLeaves(const QJsonObject &policy, const QString &change) {
	return change == "leave" || (change == "delete_chat"
		&& policy["group"].toBool() && policy["member"].toBool());
}

bool RemoveSelected(const QJsonObject &undo, const QString &key) {
	return undo.empty() || undo.contains(key);
}

bool RemoveUndoMatches(const QJsonObject &expected, const QJsonObject &current) {
	return expected["before"].isBool() && expected["after"].isBool()
		&& current["blocked"].isBool() && expected["after"] == current["blocked"];
}

QString Visible(QString text) {
	static const auto hidden = QRegularExpression(u"[\\p{Cf}\\p{Cc}]"_q);
	return text.replace(hidden, u" "_q).simplified();
}

QJsonObject Policy(Main::Session *session, History *history, const QString &change) {
	if (!Allowed(history) || &history->session() != session) return {};
	const auto peer = history->peer;
	const auto channel = peer->asChannel();
	const auto chat = peer->asChat();
	const auto user = peer->asUser();
	const auto last = history->lastServerMessage();
	const auto edited = last ? last->Get<HistoryMessageEdited>() : nullptr;
	const auto clear = !peer->isMonoforum() && (!channel || (channel->amIn()
		&& (channel->canDeleteMessages() || (channel->isMegagroup()
			&& !channel->isPublic() && !channel->isForum()))));
	return RemoveSnapshot({{"allowed", true}, {"self", peer->isSelf()},
		{"service", peer->isNotificationsUser() || peer->isRepliesChat() || peer->isVerifyCodes()},
		{"frozen", bool(session->frozen())}, {"group", bool(channel || chat)},
		{"user", user && !user->isInaccessible()},
		{"owner", channel ? channel->amCreator() : chat && chat->amCreator()},
		{"member", channel ? channel->amIn() : chat && chat->amIn()},
		{"blocked", peer->isBlocked()}, {"revoke", peer->canRevokeFullHistory()},
		{"broadcast", channel && !channel->isMegagroup()},
		{"clear", clear}, {"known", history->lastServerMessageKnown()},
		{"last", last ? QString::number(last->id.bare) : QString()},
		{"edited", edited ? edited->date : 0}}, change);
}

class RemoveJob final : public std::enable_shared_from_this<RemoveJob> {
public:
	RemoveJob(Main::Session *session, ActionCard card, ActionDone done)
	: _session(session), _card(std::move(card)), _done(std::move(done)) {
	}

	void next() {
		if (_index == int(_card.chats.size())) {
			if (_blockChanged) _session->api().blockedPeers().reload();
			_done({true, _card.undo.empty() ? Text("Done", "Готово")
				: Text("Restored", "Возвращено"), {}, _undo});
			return;
		}
		if (!preflight()) return;
		const auto history = _card.chats[_index];
		const auto peer = history->peer;
		const auto change = _card.args["change"].toString();
		const auto self = shared_from_this();
		if (change == "block" || change == "unblock") {
			const auto key = QString::number(peer->id.value);
			const auto before = peer->isBlocked();
			const auto target = _card.undo.empty() ? change == "block"
				: _card.undo[key].toObject()["before"].toBool();
			if (before == target) { advance(); return; }
			const auto done = [self, peer, key, before, target](const MTPBool &result) {
				if (!mtpIsTrue(result)) { self->failed(u"telegram rejected request"_q); return; }
				peer->setIsBlocked(target);
				self->_blockChanged = true;
				if (self->_card.undo.empty()) {
					self->_undo.insert(key, QJsonObject{{"before", before}, {"after", target}});
				}
				self->advance();
			};
			const auto fail = [self](const MTP::Error &error) { self->failed(error); };
			if (target) {
				_session->api().request(MTPcontacts_Block(
					MTP_flags(0),
					MTPint(),
					peer->input()
				)).done(done).fail(fail).send();
			} else {
				_session->api().request(MTPcontacts_Unblock(MTP_flags(0), peer->input()))
					.done(done).fail(fail).send();
			}
		} else if (change == "leave" || (change == "delete_chat" && peer->isChannel())) {
			leave(history);
		} else if (change == "delete_chat" && peer->isChat() && !_left
			&& peer->asChat()->amIn()) {
			leave(history);
		} else {
			clear(history);
		}
	}

private:
	bool preflight() {
		if (_card.chats.empty() || _card.chats.size() > 30 || !RemoveArgsError(_card.args).isEmpty()) {
			failed(u"invalid arguments"_q); return false;
		}
		const auto change = _card.args["change"].toString();
		if (!_card.undo.empty() && change != "block" && change != "unblock") {
			failed(u"cannot undo"_q); return false;
		}
		auto selected = QSet<History*>();
		for (const auto history : _card.chats) {
			if (!history || selected.contains(history)) {
				failed(u"invalid selection"_q); return false;
			}
			selected.insert(history);
		}
		for (auto i = _index; i < int(_card.chats.size()); ++i) {
			const auto history = _card.chats[i];
			const auto current = Policy(_session, history, change);
			const auto error = RemovePolicyError(current, change);
			if (!error.isEmpty()) { failed(error); return false; }
			const auto key = QString::number(history->peer->id.value);
			if (!_card.undo.empty()) {
				const auto expected = _card.undo[key];
				if (!expected.isObject() || !RemoveUndoMatches(expected.toObject(), current)) {
					failed(u"changed"_q); return false;
				}
			} else {
				auto expected = _card.snapshot[key].toObject();
				auto actual = current;
				if (i == _index && _left) {
					expected.remove("member"); actual.remove("member");
				}
				if (expected != actual) { failed(u"changed"_q); return false; }
			}
		}
		return true;
	}

	void leave(History *history) {
		const auto self = shared_from_this();
		const auto peer = history->peer;
		if (!Policy(_session, history, _card.args["change"].toString())["member"].toBool()) {
			advance(); return;
		}
		if (const auto channel = peer->asChannel()) {
			_session->api().request(MTPchannels_LeaveChannel(channel->inputChannel()))
				.done([self, peer](const MTPUpdates &result) {
					self->_session->api().applyUpdates(result);
					self->_session->data().deleteConversationLocally(peer);
					self->advance();
				}).fail([self](const MTP::Error &error) { self->failed(error); }).send();
		} else {
			_session->api().request(MTPmessages_DeleteChatUser(MTP_flags(0),
				peer->asChat()->inputChat(), _session->user()->inputUser()
			)).done([self, peer](const MTPUpdates &result) {
				self->_session->api().applyUpdates(result);
				if (self->_card.args["change"] == "delete_chat") {
					self->_left = true;
					self->next();
				} else {
					self->_session->data().deleteConversationLocally(peer);
					self->advance();
				}
			}).fail([self](const MTP::Error &error) { self->failed(error); }).send();
		}
	}

	void clear(History *history) {
		const auto self = shared_from_this();
		const auto peer = history->peer;
		const auto justClear = _card.args["change"] == "clear_history";
		const auto original = _card.snapshot[QString::number(peer->id.value)].toObject();
		const auto revoke = (justClear && original["broadcast"].toBool())
			|| (_card.args["for_everyone"].toBool() && original["revoke"].toBool());
		if (justClear && _clearTillId < 0) {
			if (!history->lastServerMessageKnown()) { failed(u"history unavailable"_q); return; }
			_clearTillId = original["last"].toString().toInt();
		}
		const auto maxId = justClear ? _clearTillId : 0;
		const auto finished = [self, history, justClear, maxId] {
			const auto last = history->lastServerMessage();
			if (!justClear) {
				self->_session->data().deleteConversationLocally(history->peer);
			} else if (!history->lastServerMessageKnown() || (last && last->id.bare > maxId)) {
				history->clearUpTill(MsgId(maxId));
			} else {
				history->clear(History::ClearType::ClearHistory);
			}
			self->advance();
		};
		if (justClear && !maxId) { advance(); return; }
		const auto fail = [self](const MTP::Error &error) { self->failed(error); };
		if (const auto channel = peer->asChannel()) {
			using Flag = MTPchannels_DeleteHistory::Flag;
			_session->api().request(MTPchannels_DeleteHistory(
				MTP_flags(revoke ? Flag::f_for_everyone : Flag(0)),
				channel->inputChannel(), MTP_int(maxId)
			)).done([self, finished](const MTPUpdates &result) {
				self->_session->api().applyUpdates(result); finished();
			}).fail(fail).send();
		} else {
			using Flag = MTPmessages_DeleteHistory::Flag;
			_session->api().request(MTPmessages_DeleteHistory(
				MTP_flags((justClear ? Flag::f_just_clear : Flag(0))
					| (revoke ? Flag::f_revoke : Flag(0))), peer->input(),
				MTP_int(maxId), MTPint(), MTPint()
			)).done([self, peer, finished](const MTPmessages_AffectedHistory &result) {
				if (self->_session->api().applyAffectedHistory(peer, result) > 0) self->next();
				else finished();
			}).fail(fail).send();
		}
	}

	void advance() { ++_index; _left = false; _clearTillId = -1; next(); }
	void failed(QString reason) {
		if (_blockChanged) _session->api().blockedPeers().reload();
		_done({false, Text("Could not complete", "Не получилось"), std::move(reason), _undo});
	}
	void failed(const MTP::Error &error) {
		if (_blockChanged) _session->api().blockedPeers().reload();
		_done({false, MTP::IgnoreError(error) ? QString()
			: Text("Could not complete: ", "Не получилось: ") + Visible(error.type()),
			u"telegram rejected request"_q, _undo});
	}

	Main::Session *const _session;
	const ActionCard _card;
	const ActionDone _done;
	QJsonObject _undo;
	int _index = 0;
	int _clearTillId = -1;
	bool _left = false;
	bool _blockChanged = false;
};

} // namespace

QString PrepareRemove(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	if (card.name != u"remove_chats"_q) return u"unknown action"_q;
	if (const auto error = RemoveArgsError(card.args); !error.isEmpty()) return error;
	card.chats.clear(); card.lines.clear(); card.snapshot = {};
	const auto change = card.args["change"].toString();
	const auto destructive = change == "delete_chat" || change == "clear_history";
	for (const auto &value : card.args["chats"].toArray()) {
		const auto history = labels.history(value.toString());
		const auto policy = Policy(session, history, change);
		if (const auto error = RemovePolicyError(policy, change); !error.isEmpty()) return error;
		card.chats.push_back(history);
		card.snapshot.insert(QString::number(history->peer->id.value), policy);
		const auto all = (change == "clear_history" && policy["broadcast"].toBool())
			|| (destructive && card.args["for_everyone"].toBool() && policy["revoke"].toBool());
		card.lines.push_back(Visible(ChatTitle(history, Ayu::UseRussian()))
			+ (RemoveLeaves(policy, change)
				? Text(" — you will leave the chat and may lose access",
					" — вы выйдете из чата и можете потерять доступ")
				: change == "clear_history" && policy["broadcast"].toBool()
				? Text(" — posts will be deleted for everyone", " — публикации исчезнут у всех")
				: destructive ? all
				? policy["user"].toBool()
					? Text(" — history will disappear for both sides", " — история пропадёт у обоих")
					: Text(" — history will disappear for everyone", " — история пропадёт у всех")
				: Text(" — history will disappear only for you", " — история пропадёт только у вас")
				: change == "block" ? Text(" — will be blocked", " — будет заблокирован")
				: Text(" — will be unblocked", " — будет разблокирован")));
	}
	card.title = change == "leave" ? Text("Leave chats", "Выйти из чатов")
		: change == "clear_history" ? Text("Clear history", "Очистить историю")
		: change == "delete_chat" ? Text("Delete chats", "Удалить чаты")
		: change == "block" ? Text("Block", "Заблокировать") : Text("Unblock", "Разблокировать");
	card.detail = destructive ? Text("This cannot be undone. The effect is shown for each chat.",
		"Это нельзя отменить. У каждого чата указано, что произойдёт.")
		: change == "leave" ? Text("You will lose access to these groups or channels. This cannot be undone here.",
			"Вы выйдете из этих групп или каналов. Вернуть доступ здесь не получится.")
		: Text("The block setting will change only for your account.",
			"Блокировка изменится только в вашем аккаунте.");
	return {};
}

void SubmitRemove(Main::Session *session, ActionCard card, ActionDone done) {
	std::erase_if(card.chats, [&](History *history) {
		return history && !RemoveSelected(card.undo, QString::number(history->peer->id.value));
	});
	if (card.chats.empty()) { done({false, {}, u"no chats selected"_q}); return; }
	std::make_shared<RemoveJob>(session, std::move(card), std::move(done))->next();
}

} // namespace HqAi
