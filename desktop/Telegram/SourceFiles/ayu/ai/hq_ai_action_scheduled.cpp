#include "ayu/ai/hq_ai_action.h"

#include "api/api_common.h"
#include "apiwrap.h"
#include "ayu/ai/hq_ai_tools.h"
#include "ayu/ai/hq_ai_text.h"
#include "data/components/scheduled_messages.h"
#include "data/data_media_types.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_components.h"
#include "main/main_session.h"
#include "mtproto/sender.h"

#include <QtCore/QLocale>

#include <algorithm>
#include <map>

namespace HqAi {
namespace {

QString ScheduledTime(HistoryItem *item) {
	return item->date() == Api::kScheduledUntilOnlineTimestamp
		? Text("When online", "Когда будет в сети")
		: QDateTime::fromSecsSinceEpoch(item->date()).toLocalTime().toString(Qt::ISODate);
}

QJsonObject ScheduledSnapshot(Main::Session *session, HistoryItem *item) {
	const auto edit = item->Get<HistoryMessageEdited>();
	return {
		{ "peer", QString::number(item->history()->peer->id.value) },
		{ "id", QString::number(item->id.bare) },
		{ "remote", QString::number(session->scheduledMessages().lookupId(item).bare) },
		{ "text", item->originalText().text },
		{ "date", item->date() },
		{ "edit", edit ? edit->date : 0 },
	};
}

class ScheduledRead final : public std::enable_shared_from_this<ScheduledRead> {
public:
	ScheduledRead(Main::Session *session, History *history, bool russian,
		std::function<void(MessageSelection)> done);
	void start();
	void cancel();

private:
	void received(const MTPmessages_Messages &messages);
	void finish(MessageSelection selection);

	Main::Session *const _session;
	History *const _history;
	const bool _russian;
	std::function<void(MessageSelection)> _done;
	MTP::Sender _api;
	mtpRequestId _request = 0;

};

struct ScheduledBatch {
	History *history = nullptr;
	std::vector<QJsonObject> messages;
};

class ScheduledCancel final : public std::enable_shared_from_this<ScheduledCancel> {
public:
	ScheduledCancel(Main::Session *session, ActionCard card, ActionDone done);
	void next();

private:
	bool unchanged() const;

	Main::Session *const _session;
	const ActionCard _card;
	const ActionDone _done;
	std::vector<ScheduledBatch> _batches;
	int _index = 0;

};

ScheduledRead::ScheduledRead(Main::Session *session, History *history, bool russian,
		std::function<void(MessageSelection)> done)
: _session(session)
, _history(history)
, _russian(russian)
, _done(std::move(done))
, _api(&session->mtp()) {
}

void ScheduledRead::start() {
	const auto weak = weak_from_this();
	_request = _api.request(MTPmessages_GetScheduledHistory(
		_history->peer->input(), MTP_long(0)
	)).done([weak](const MTPmessages_Messages &messages) {
		if (const auto self = weak.lock()) {
			self->_request = 0;
			self->received(messages);
		}
	}).fail([weak](const MTP::Error &) {
		if (const auto self = weak.lock()) {
			self->_request = 0;
			self->finish({ {}, false, u"scheduled messages unavailable"_q });
		}
	}).handleFloodErrors().send();
}

void ScheduledRead::cancel() {
	if (const auto request = std::exchange(_request, 0)) {
		_api.request(request).cancel();
	}
	_done = {};
}

void ScheduledRead::received(const MTPmessages_Messages &messages) {
	if (!Allowed(_history)) {
		finish({ {}, false, u"chat unavailable"_q });
		return;
	}
	auto result = MessageSelection();
	messages.match([&](const MTPDmessages_messagesNotModified &) {
		result.error = u"scheduled messages unavailable"_q;
	}, [&](const auto &data) {
		_session->data().processUsers(data.vusers());
		_session->data().processChats(data.vchats());
		for (const auto &message : data.vmessages().v) {
			if (message.type() != mtpc_message
				|| peerFromMTP(message.c_message().vpeer_id()) != _history->peer->id) {
				continue;
			}
			_session->scheduledMessages().apply(
				MTP_updateNewScheduledMessage(message).c_updateNewScheduledMessage());
			const auto local = _session->scheduledMessages().localMessageId(message.c_message().vid().v);
			const auto item = _session->scheduledMessages().lookupItem(_history->peer->id, local);
			if (!ScheduledAllowed(item)) {
				continue;
			}
			const auto author = item->author();
			const auto mine = author->isSelf();
			auto text = ToolMessageText(item->originalText().text);
			if (text.isEmpty()) {
				text = _russian ? u"[вложение]"_q : u"[attachment]"_q;
			}
			result.messages.push_back({ item->id.bare,
				mine ? (_russian ? u"Я"_q : u"Me"_q) : ToolText(author->name()),
				ScheduledTime(item), std::move(text), 0, mine });
		}
	});
	std::sort(result.messages.begin(), result.messages.end(), [](const auto &a, const auto &b) {
		return a.time > b.time;
	});
	finish(std::move(result));
}

void ScheduledRead::finish(MessageSelection selection) {
	if (const auto done = std::exchange(_done, {})) {
		done(std::move(selection));
	}
}

ScheduledCancel::ScheduledCancel(Main::Session *session, ActionCard card, ActionDone done)
: _session(session)
, _card(std::move(card))
, _done(std::move(done)) {
	for (const auto &value : _card.snapshot["messages"].toArray()) {
		const auto record = value.toObject();
		const auto peer = record["peer"].toString().toULongLong();
		const auto found = std::find_if(_card.chats.begin(), _card.chats.end(), [&](History *history) {
			return history && history->peer->id.value == peer;
		});
		if (found == _card.chats.end()) {
			continue;
		}
		const auto history = *found;
		auto batch = std::find_if(_batches.begin(), _batches.end(), [&](const ScheduledBatch &entry) {
			return entry.history == history;
		});
		if (batch == _batches.end()) {
			_batches.push_back({ history, {} });
			batch = _batches.end() - 1;
		}
		batch->messages.push_back(record);
	}
}

bool ScheduledCancel::unchanged() const {
	for (auto i = _index; i != int(_batches.size()); ++i) {
		const auto &batch = _batches[i];
		if (!Allowed(batch.history) || &batch.history->session() != _session) {
			return false;
		}
		for (const auto &record : batch.messages) {
			const auto item = _session->scheduledMessages().lookupItem(batch.history->peer->id,
				MsgId(record["id"].toString().toLongLong()));
			if (!ScheduledAllowed(item) || !item->canDelete()
				|| ScheduledSnapshot(_session, item) != record) {
				return false;
			}
		}
	}
	return true;
}

void ScheduledCancel::next() {
	if (_batches.empty()) {
		_done({ false, {}, u"scheduled messages unavailable"_q });
		return;
	} else if (_index == int(_batches.size())) {
		_done({ true, Text("Scheduled messages cancelled", "Отложенные сообщения отменены") });
		return;
	} else if (!unchanged()) {
		_done({ false, {}, u"changed"_q });
		return;
	}
	auto ids = QVector<MTPint>();
	const auto &batch = _batches[_index];
	for (const auto &record : batch.messages) {
		ids.push_back(MTP_int(record["remote"].toString().toInt()));
	}
	const auto self = shared_from_this();
	_session->api().request(MTPmessages_DeleteScheduledMessages(
		batch.history->peer->input(), MTP_vector<MTPint>(ids)
	)).done([self](const MTPUpdates &updates) {
		self->_session->api().applyUpdates(updates);
		++self->_index;
		self->next();
	}).fail([self](const MTP::Error &) {
		self->_done({ false, {}, u"telegram rejected request"_q });
	}).send();
}

} // namespace

bool ScheduledAllowed(HistoryItem *item) {
	if (!item || !item->isScheduled() || item->isSending() || item->hasFailed()
		|| !Allowed(item->history())) {
		return false;
	}
	auto policy = MessagePolicy();
	policy.messageCopyRestricted = item->isAyuNoForwards();
	policy.archivedDeleted = item->isDeleted();
	policy.disappearing = item->ttlDestroyAt() != 0 || item->isEphemeral() || item->isBurnt();
	policy.paidMedia = item->hasUnpaidContent();
	policy.service = item->isService();
	if (const auto media = item->media()) {
		policy.disappearing |= media->ttlSeconds() != 0;
		if (const auto invoice = media->invoice()) {
			policy.paidMedia |= invoice->isPaidMedia || Data::HasExtendedMedia(*invoice);
		}
	}
	return Allowed(policy);
}

std::function<void()> ReadScheduled(Main::Session *session, History *history, bool russian,
		std::function<void(MessageSelection)> done) {
	if (!history || &history->session() != session || !Allowed(history)) {
		done({ {}, false, u"chat unavailable"_q });
		return {};
	}
	const auto request = std::make_shared<ScheduledRead>(session, history, russian, std::move(done));
	request->start();
	return [request] { request->cancel(); };
}

QString PrepareScheduled(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	const auto numbers = ScheduledNumbers(card.args);
	if (card.name != u"cancel_scheduled"_q || numbers.empty()) {
		return u"invalid arguments"_q;
	}
	card.chats.clear();
	card.lines.clear();
	auto snapshot = QJsonArray();
	for (const auto number : numbers) {
		const auto [history, id] = labels.scheduledMessage(number);
		if (!history || &history->session() != session || !Allowed(history)) {
			return u"unknown scheduled message"_q;
		}
		const auto item = session->scheduledMessages().lookupItem(history->peer->id, MsgId(id));
		if (!ScheduledAllowed(item) || !item->canDelete()) {
			return u"scheduled message unavailable"_q;
		}
		if (std::find(card.chats.begin(), card.chats.end(), history) == card.chats.end()) {
			card.chats.push_back(history);
		}
		snapshot.append(ScheduledSnapshot(session, item));
		const auto when = item->date() == Api::kScheduledUntilOnlineTimestamp
			? ScheduledTime(item)
			: QLocale(Ayu::UseRussian() ? "ru_RU" : "en_US").toString(
				QDateTime::fromSecsSinceEpoch(item->date()), u"d MMMM, HH:mm"_q);
		const auto text = ToolMessageText(item->originalText().text);
		card.lines.push_back(when + u" · "_q + (text.isEmpty()
			? Text("[attachment]", "[вложение]") : text));
	}
	card.title = Text("Cancel scheduled messages (%1)", "Отменить отложенные сообщения (%1)")
		.arg(numbers.size());
	card.snapshot = { { "messages", snapshot } };
	return {};
}

void SubmitScheduled(Main::Session *session, ActionCard card, ActionDone done) {
	std::make_shared<ScheduledCancel>(session, std::move(card), std::move(done))->next();
}

} // namespace HqAi
