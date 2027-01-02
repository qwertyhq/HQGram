#include "ayu/ai/hq_ai_action.h"

#include "ayu/ai/hq_ai_action_messages_logic.h"
#include "ayu/ai/hq_ai_messages.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_tools.h"
#include "api/api_common.h"
#include "api/api_editing.h"
#include "ayu/utils/telegram_helpers.h"
#include "data/data_message_reactions.h"
#include "main/main_app_config.h"
#include "apiwrap.h"
#include "base/random.h"
#include "base/unixtime.h"
#include "data/data_channel.h"
#include "data/data_chat_participant_status.h"
#include "data/data_histories.h"
#include "data/data_media_types.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_components.h"
#include "history/history_item_helpers.h"
#include "main/main_session.h"
#include "main/session/send_as_peers.h"
#include "mtproto/mtproto_response.h"

#include <QtCore/QRegularExpression>

#include <algorithm>
#include <set>

namespace HqAi {
namespace {

QString Visible(QString text) {
	static const auto hidden = QRegularExpression(u"[\\p{Cf}\\p{Cc}]"_q);
	return text.replace(hidden, u" "_q).simplified();
}

QJsonObject MessageSnapshot(not_null<HistoryItem*> item, bool revoke) {
	const auto edited = item->Get<HistoryMessageEdited>();
	return { { "chat", QString::number(item->history()->peer->id.value) },
		{ "id", QString::number(item->id.bare) },
		{ "text", item->originalText().text },
		{ "date", item->date() },
		{ "edit", edited ? edited->date : 0 },
		{ "revoke", revoke } };
}

struct Batch {
	History *history = nullptr;
	QVector<MTPint> ids;
	bool revoke = false;
};

class MessageJob final : public std::enable_shared_from_this<MessageJob> {
public:
	MessageJob(Main::Session *session, ActionCard card, ActionDone done)
	: _session(session)
	, _card(std::move(card))
	, _done(std::move(done)) {
		for (const auto &value : _card.snapshot["messages"].toArray()) {
			const auto record = value.toObject();
			const auto history = _session->data().history(PeerId(
				record["chat"].toString().toULongLong())).get();
			const auto revoke = record["revoke"].toBool();
			const auto first = _card.name == u"forward_messages"_q && !_batches.empty()
				? _batches.end() - 1 : _batches.begin();
			auto found = std::find_if(first, _batches.end(), [&](const Batch &batch) {
				return batch.history == history && batch.revoke == revoke;
			});
			if (found == _batches.end()) {
				_batches.push_back({history, {}, revoke});
				found = _batches.end() - 1;
			}
			found->ids.push_back(MTP_int(record["id"].toString().toInt()));
		}
	}

	void next() {
		if (_index == int(_batches.size())) {
			_done({true, _card.name == u"forward_messages"_q
				? Text("Forwarded", "Переслано")
				: Text("Deleted", "Удалено"), {}, {}});
			return;
		}
		const auto self = shared_from_this();
		if (!unchanged()) {
			_done({false, Text("Changed, ask again", "Изменилось, спросите ещё раз"),
				u"source changed"_q, {}});
			return;
		}
		const auto batch = _batches[_index];
		if (!Allowed(batch.history)) {
			_done({false, {}, u"source changed"_q, {}});
			return;
		}
		if (_card.name == u"forward_messages"_q) {
			forward(batch);
			return;
		}
		const auto done = [self, batch](const MTPmessages_AffectedMessages &result) {
			self->_session->api().applyAffectedMessages(batch.history->peer, result);
			for (const auto &id : batch.ids) {
				if (const auto item = self->_session->data().message(batch.history->peer, MsgId(id.v))) {
					self->_session->data().destroyMessageWithCacheCleanup(item);
				}
			}
			batch.history->requestChatListMessage();
			++self->_index;
			self->next();
		};
		const auto fail = [self](const MTP::Error &error) { self->failed(error); };
		if (const auto channel = batch.history->peer->asChannel()) {
			_session->api().request(MTPchannels_DeleteMessages(
				channel->inputChannel(), MTP_vector<MTPint>(batch.ids)
			)).done(done).fail(fail).send();
		} else {
			using Flag = MTPmessages_DeleteMessages::Flag;
			_session->api().request(MTPmessages_DeleteMessages(
				MTP_flags(batch.revoke ? Flag::f_revoke : Flag(0)),
				MTP_vector<MTPint>(batch.ids)
			)).done(done).fail(fail).send();
		}
	}

private:
	bool unchanged() const {
		for (const auto &value : _card.snapshot["messages"].toArray()) {
			const auto record = value.toObject();
			const auto item = _session->data().message(PeerId(record["chat"].toString().toULongLong()),
				MsgId(record["id"].toString().toLongLong()));
			const auto earlier = std::any_of(_batches.begin(), _batches.begin() + _index,
				[&](const Batch &batch) {
					return batch.history->peer->id.value == record["chat"].toString().toULongLong()
						&& batch.revoke == record["revoke"].toBool()
						&& std::any_of(batch.ids.begin(), batch.ids.end(), [&](const MTPint &id) {
							return id.v == record["id"].toString().toLongLong();
						});
				});
			if (earlier) {
				continue;
			}
			if (!item || !MessageActionAllowed(Allowed(item), item->isRegular(),
				_card.name == u"forward_messages"_q ? item->allowsForward() : item->canDelete(),
				item->isAyuNoForwards()) || MessageSnapshot(item, record["revoke"].toBool()) != record
				|| (record["revoke"].toBool() && !item->history()->peer->isChannel()
					&& !item->canDeleteForEveryone(base::unixtime::now()))) {
				return false;
			}
		}
		return true;
	}

	void failed(const MTP::Error &error) {
		_done({false, MTP::IgnoreError(error) ? QString()
			: Text("Could not complete: ", "Не получилось: ") + Visible(error.type()),
			u"telegram rejected request"_q, {}});
	}

	void forward(const Batch &batch) {
		const auto self = shared_from_this();
		const auto destination = _card.chats.front();
		if (!Allowed(destination) || !Data::CanSend(destination, ChatRestriction::SendOther)
			|| destination->peer->starsPerMessageChecked() != 0
			|| destination->peer->slowmodeSecondsLeft() > 0) {
			_done({false, {}, u"recipient changed"_q, {}});
			return;
		}
		auto random = QVector<MTPlong>();
		for (auto i = 0; i != batch.ids.size(); ++i) {
			random.push_back(MTP_long(base::RandomValue<uint64>()));
		}
		const auto sender = _session->sendAsPeers().resolveChosen(destination->peer);
		if (QString::number(sender->id.value) != _card.snapshot["sender"].toString()) {
			_done({false, {}, u"sender changed"_q, {}});
			return;
		}
		auto items = HistoryItemsList();
		for (const auto &id : batch.ids) {
			const auto item = _session->data().message(batch.history->peer, MsgId(id.v));
			if (!item) {
				_done({false, {}, u"source changed"_q, {}});
				return;
			}
			items.push_back(item);
		}
		if (GetErrorForSending(destination, { .forward = &items })) {
			_done({false, {}, u"forwarding restricted"_q, {}});
			return;
		}
		auto options = Api::SendOptions();
		options.sendAs = sender;
		using Flag = MTPmessages_ForwardMessages::Flag;
		auto flags = Flag() | Flag();
		if (!sender->isSelf()) {
			flags |= Flag::f_send_as;
		}
		if (ShouldSendSilent(destination->peer, options)) {
			flags |= Flag::f_silent;
		}
		_session->data().histories().sendPreparedMessage(
			destination, {}, 0,
			[=](not_null<History*> target, FullReplyTo) -> Data::Histories::PreparedMessage {
				return MTPmessages_ForwardMessages(
					MTP_flags(flags), batch.history->peer->input(), MTP_vector<MTPint>(batch.ids),
					MTP_vector<MTPlong>(random), target->peer->input(), MTP_int(0),
					MTPInputReplyTo(), MTP_int(0), MTP_int(0),
					(sender->isSelf() ? MTP_inputPeerEmpty() : sender->input()),
					MTPInputQuickReplyShortcut(), MTP_long(0), MTPint(), MTP_long(0), MTPSuggestedPost());
			}, [self](const MTPUpdates &, const MTP::Response &) {
				++self->_index;
				self->next();
			}, [self](const MTP::Error &error, const MTP::Response &) {
				self->failed(error);
			});
	}

	Main::Session *const _session;
	const ActionCard _card;
	const ActionDone _done;
	std::vector<Batch> _batches;
	int _index = 0;
};

QString OperationPermission(not_null<HistoryItem*> item, const ActionCard &card) {
	if (!Allowed(item) || !item->isRegular()) {
		return u"message unavailable"_q;
	}
	if (card.name == u"edit_message"_q) {
		return EditMessageAllowed(item->out(), item->allowsEdit(base::unixtime::now()),
			int(card.text.size())) ? QString() : u"cannot edit message"_q;
	}
	const auto change = card.args["change"].toString();
	if (change == u"pin"_q || change == u"unpin"_q) {
		return item->canPin() ? QString() : u"cannot pin message"_q;
	}
	if (!item->canReact()) {
		return u"reactions unavailable"_q;
	}
	if (change == u"react"_q) {
		const auto emoji = card.args["emoji"].toString();
		const auto possible = Data::LookupPossibleReactions(item);
		const auto allowed = std::any_of(possible.recent.begin(), possible.recent.end(),
			[&](not_null<const Data::Reaction*> reaction) {
				return (!reaction->premium || item->history()->session().premium())
					&& !reaction->id.custom() && !reaction->id.paid()
					&& reaction->id.emoji() == emoji;
			});
		if (!allowed) {
			return u"reaction unavailable"_q;
		}
	}
	return {};
}

QJsonObject OperationSnapshot(not_null<HistoryItem*> item, const ActionCard &card) {
	auto result = MessageSnapshot(item, false);
	if (card.name == u"message_action"_q) {
		const auto change = card.args["change"].toString();
		if (change == u"pin"_q || change == u"unpin"_q) {
			result.insert("pinned", item->isPinned());
		} else {
			auto reactions = QJsonArray();
			for (const auto &id : item->chosenReactions()) {
				reactions.append(Data::ReactionEntityData(id));
			}
			result.insert("reactions", reactions);
		}
	}
	return result;
}

QString PrepareOperation(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	const auto edit = card.name == u"edit_message"_q;
	const auto &args = card.args;
	const auto numbers = edit ? QJsonArray{args["message"]} : args["messages"].toArray();
	const auto change = args["change"].toString();
	if (edit) {
		if (args.size() != 2 || !args["text"].isString() || !args["message"].isDouble()) {
			return u"invalid arguments"_q;
		}
		card.text = args["text"].toString();
		if (card.text.trimmed().isEmpty() || card.text.size() > 4096) {
			return u"invalid text"_q;
		}
	} else if (args.size() != 4 || !args["messages"].isArray()
		|| !args["change"].isString() || !args["notify"].isBool()
		|| !(args["emoji"].isNull() || args["emoji"].isString())
		|| !ValidMessageChange(change.toStdString(), int(numbers.size()),
			!args["emoji"].isNull(), args["notify"].toBool())) {
		return u"invalid arguments"_q;
	}
	if (!edit && change == u"save"_q) {
		auto forward = ActionCard();
		forward.name = u"forward_messages"_q;
		forward.args = {{"messages", numbers}, {"to", "me"}};
		if (const auto error = PrepareMessages(session, labels, forward); !error.isEmpty()) {
			return error;
		}
		card.chats = std::move(forward.chats);
		card.sources = std::move(forward.sources);
		card.lines = std::move(forward.lines);
		card.snapshot = std::move(forward.snapshot);
		card.title = Text("Save to Saved Messages", "В Избранное");
		card.detail = forward.detail;
		return {};
	}
	card.chats.clear();
	card.sources.clear();
	card.lines.clear();
	auto records = QJsonArray();
	auto formatted = false;
	auto seen = std::set<std::pair<uint64, int64>>();
	for (const auto &value : numbers) {
		if (!value.isDouble() || !KnownMessageNumber(value.toDouble(), int(labels.messages.size()))) {
			return u"unknown message label"_q;
		}
		const auto [history, id] = labels.messages[value.toInt() - 1];
		const auto item = history ? session->data().message(history->peer, MsgId(id)) : nullptr;
		if (!item || &history->session() != session || !seen.emplace(history->peer->id.value, id).second) {
			return u"message unavailable"_q;
		}
		if (const auto error = OperationPermission(item, card); !error.isEmpty()) {
			return error;
		}
		formatted = edit && !item->originalText().entities.empty();
		records.append(OperationSnapshot(item, card));
		card.lines.push_back(Visible(item->author()->name()) + u": "_q
			+ Visible(item->originalText().text.isEmpty()
				? item->notificationText().text : item->originalText().text));
		if (std::find(card.chats.begin(), card.chats.end(), history) == card.chats.end()) {
			card.chats.push_back(history);
			card.sources.push_back(history);
		}
	}
	card.snapshot = {{"messages", records}};
	card.title = edit ? Text("Edit message", "Изменить сообщение")
		: change == u"react"_q ? Text("React ", "Поставить реакцию ") + args["emoji"].toString()
		: change == u"unreact"_q ? Text("Remove reactions", "Убрать реакции")
		: change == u"pin"_q ? Text("Pin messages", "Закрепить сообщения")
		: Text("Unpin messages", "Открепить сообщения");
	card.detail = formatted
		? Text("Text formatting will be lost.", "Оформление текста пропадёт")
		: !edit && change == u"pin"_q
		? (args["notify"].toBool() ? Text("With notification", "С уведомлением")
			: Text("Without notification", "Без уведомления")) : QString();
	return {};
}

class OperationJob final : public std::enable_shared_from_this<OperationJob> {
public:
	OperationJob(Main::Session *session, ActionCard card, ActionDone done)
	: _session(session), _card(std::move(card)), _done(std::move(done)) {
	}

	void next() {
		const auto records = _card.snapshot["messages"].toArray();
		if (_index == records.size()) {
			_done({true, Text("Done", "Готово"), {}, {}});
			return;
		}
		const auto record = records[_index].toObject();
		const auto item = _session->data().message(PeerId(record["chat"].toString().toULongLong()),
			MsgId(record["id"].toString().toLongLong()));
		if (!item || !OperationPermission(item, _card).isEmpty()
			|| OperationSnapshot(item, _card) != record) {
			_done({false, Text("Changed, ask again", "Изменилось, спросите ещё раз"),
				u"source changed"_q, {}});
			return;
		}
		const auto self = shared_from_this();
		const auto complete = [self] { ++self->_index; self->next(); };
		if (_card.name == u"edit_message"_q) {
			Api::EditCaption(item, TextWithEntities{_card.text}, {}, complete,
				[self](const QString &error) {
					self->_done({false, Text("Could not complete: ", "Не получилось: ")
						+ Visible(error), u"telegram rejected request"_q, {}});
				});
			return;
		}
		const auto done = [self, complete, id = item->fullId()](const MTPUpdates &updates) {
			self->_session->api().applyUpdates(updates);
			if (const auto current = self->_session->data().message(id);
				current && self->_card.args["change"].toString().contains(u"react"_q)) {
				markReadAfterAction(current->history());
			}
			complete();
		};
		const auto fail = [self](const MTP::Error &error) {
			self->_done({false, MTP::IgnoreError(error) ? QString()
				: Text("Could not complete: ", "Не получилось: ") + Visible(error.type()),
				u"telegram rejected request"_q, {}});
		};
		const auto change = _card.args["change"].toString();
		if (change == u"pin"_q || change == u"unpin"_q) {
			using Flag = MTPmessages_UpdatePinnedMessage::Flag;
			auto flags = Flag() | Flag();
			if (change == u"unpin"_q) {
				flags |= Flag::f_unpin;
			}
			if (!_card.args["notify"].toBool()) {
				flags |= Flag::f_silent;
			}
			_session->api().request(MTPmessages_UpdatePinnedMessage(
				MTP_flags(flags), item->history()->peer->input(), MTP_int(item->id)
			)).done(done).fail(fail).send();
		} else {
			auto chosen = item->chosenReactions();
			std::erase_if(chosen, [](const Data::ReactionId &id) { return id.paid(); });
			if (change == u"unreact"_q) {
				chosen.clear();
			} else {
				const auto reaction = Data::ReactionId{_card.args["emoji"].toString()};
				if (std::find(chosen.begin(), chosen.end(), reaction) == chosen.end()) {
					const auto limit = std::max(1, _session->appConfig().get<int>(
						_session->premium() ? "reactions_user_max_premium" : "reactions_user_max_default",
						_session->premium() ? 3 : 1));
					while (int(chosen.size()) >= limit) {
						chosen.pop_back();
					}
					chosen.push_back(reaction);
				}
			}
			auto reactions = QVector<MTPReaction>();
			for (const auto &id : chosen) {
				reactions.push_back(Data::ReactionToMTP(id));
			}
			using Flag = MTPmessages_SendReaction::Flag;
			_session->api().request(MTPmessages_SendReaction(
				MTP_flags(chosen.empty() ? Flag() : Flag::f_reaction),
				item->history()->peer->input(), MTP_int(item->id), MTP_vector<MTPReaction>(reactions)
			)).done(done).fail(fail).send();
		}
	}

private:
	Main::Session *const _session;
	const ActionCard _card;
	const ActionDone _done;
	int _index = 0;
};

} // namespace

QString PrepareMessages(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	if (card.name == u"message_action"_q || card.name == u"edit_message"_q) {
		return PrepareOperation(session, labels, card);
	}
	const auto forward = card.name == u"forward_messages"_q;
	if (!forward && card.name != u"delete_messages"_q) {
		return u"unknown action"_q;
	}
	const auto &args = card.args;
	const auto keys = args.keys();
	if (keys.size() != 2 || !args["messages"].isArray()
		|| (forward ? !args["to"].isString() : !args["for_everyone"].isBool())) {
		return u"invalid arguments"_q;
	}
	const auto numbers = args["messages"].toArray();
	if (numbers.empty() || numbers.size() > (forward ? 50 : 100)) {
		return u"invalid message count"_q;
	}
	card.chats.clear();
	card.lines.clear();
	auto snapshot = QJsonArray();
	auto all = 0;
	auto local = 0;
	if (forward) {
		const auto label = args["to"].toString();
		const auto destination = label == u"me"_q ? session->data().history(session->user()).get()
			: labels.history(label);
		if (!destination || &destination->session() != session || !Allowed(destination)
			|| !Data::CanSend(destination, ChatRestriction::SendOther)) {
			return u"recipient unavailable"_q;
		} else if (destination->peer->starsPerMessageChecked() != 0
			|| destination->peer->slowmodeSecondsLeft() > 0) {
			return u"recipient requires payment or slow mode"_q;
		}
		card.chats.push_back(destination);
		const auto sender = session->sendAsPeers().resolveChosen(destination->peer);
		card.snapshot = {{"sender", QString::number(sender->id.value)}};
	} else {
		card.snapshot = {};
	}
	auto items = HistoryItemsList();
	auto seen = std::set<int>();
	auto sourceIds = std::set<std::pair<uint64, int64>>();
	for (const auto &value : numbers) {
		const auto number = value.toInt();
		if (!value.isDouble() || !KnownMessageNumber(value.toDouble(), int(labels.messages.size()))
			|| !seen.insert(number).second) {
			return u"unknown message label"_q;
		}
		const auto [history, id] = labels.messages[number - 1];
		const auto item = history ? session->data().message(history->peer, MsgId(id)) : nullptr;
		if (!item || &history->session() != session
			|| !MessageActionAllowed(Allowed(item), item->isRegular(),
			forward ? item->allowsForward() : item->canDelete(), item->isAyuNoForwards())) {
			return u"message unavailable"_q;
		}
		if (!sourceIds.emplace(history->peer->id.value, id).second) {
			return u"duplicate message"_q;
		}
		items.push_back(item);
		if (std::find(card.sources.begin(), card.sources.end(), history) == card.sources.end()) {
			card.sources.push_back(history);
		}
		const auto channel = history->peer->isChannel();
		const auto revoke = DeleteForEveryone(args["for_everyone"].toBool(),
			item->canDeleteForEveryone(base::unixtime::now()), channel);
		if (revoke) {
			++all;
		} else {
			++local;
		}
		snapshot.append(MessageSnapshot(item, !forward && revoke));
		const auto preview = forward && item->media()
			? item->media()->notificationText().text
			: !item->originalText().text.isEmpty()
			? item->originalText().text
			: item->notificationText().text;
		card.lines.push_back(Visible(item->author()->name()) + u": "_q
			+ (forward ? preview : Visible(preview)));
		if (!forward && std::find(card.chats.begin(), card.chats.end(), history) == card.chats.end()) {
			card.chats.push_back(history);
		}
	}
	if (forward && GetErrorForSending(card.chats.front(), { .forward = &items })) {
		return u"forwarding restricted"_q;
	}
	card.snapshot.insert("messages", snapshot);
	const auto count = MessageCount(int(numbers.size()), Ayu::UseRussian());
	card.title = (forward ? Text("Forward ", "Переслать ") : Text("Delete ", "Удалить ")) + count;
	card.detail = forward
		? Text("To: ", "Кому: ")
			+ Visible(ChatTitle(card.chats.front(), Ayu::UseRussian()))
		: all && local
		? Text("For everyone: %1. Only for you: %2.",
			"У всех: %1. Только у вас: %2.").arg(all).arg(local)
		: all ? Text("For everyone", "У всех") : Text("Only for you", "Только у вас");
	if (forward) {
		const auto sender = session->sendAsPeers().resolveChosen(card.chats.front()->peer);
		if (!sender->isSelf()) {
			card.detail += '\n' + Text("From: ", "От имени: ") + Visible(sender->name());
		}
	}
	return {};
}

void SubmitMessages(Main::Session *session, ActionCard card, ActionDone done) {
	if (card.snapshot["messages"].toArray().empty() || card.chats.empty()) {
		done({false, {}, u"invalid action"_q, {}});
		return;
	}
	if (card.name == u"message_action"_q && card.args["change"] == u"save"_q) {
		card.name = u"forward_messages"_q;
	} else if (card.name == u"message_action"_q || card.name == u"edit_message"_q) {
		std::make_shared<OperationJob>(session, std::move(card), std::move(done))->next();
		return;
	}
	std::make_shared<MessageJob>(session, std::move(card), std::move(done))->next();
}

} // namespace HqAi
