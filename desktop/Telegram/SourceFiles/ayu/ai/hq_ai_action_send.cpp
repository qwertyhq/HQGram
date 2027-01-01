#include "ayu/ai/hq_ai_action.h"

#include "api/api_common.h"
#include "api/api_sending.h"
#include "apiwrap.h"
#include "ayu/ai/hq_ai_action_send_logic.h"
#include "base/invoke_queued.h"
#include "base/random.h"
#include "crl/crl_on_main.h"
#include "ayu/ai/hq_ai_reminder.h"
#include "ayu/ai/hq_ai_tools.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/utils/telegram_helpers.h"
#include "data/components/ephemeral_messages.h"
#include "data/components/scheduled_messages.h"
#include "data/data_chat_participant_status.h"
#include "data/data_document.h"
#include "data/data_media_types.h"
#include "data/data_messages.h"
#include "data/data_photo.h"
#include "data/data_premium_limits.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_components.h"
#include "history/history_item_helpers.h"
#include "main/main_session.h"
#include "main/session/send_as_peers.h"
#include "rpl/rpl.h"
#include "storage/file_upload.h"
#include "storage/localimageloader.h"
#include "ui/chat/attach/attach_prepare.h"

#include <QtCore/QLocale>
#include <QtCore/QPointer>

namespace HqAi {
namespace {

PeerData *Sender(Main::Session *session, History *history) {
	return session->sendAsPeers().resolveChosen(history->peer).get();
}

QString TimeText(const QDateTime &time) {
	return QLocale(Ayu::UseRussian() ? "ru_RU" : "en_US").toString(time,
		Text("d MMMM 'at' HH:mm", "d MMMM 'в' HH:mm"));
}

ActionResult SendResult(bool sent, TimeId scheduled, bool partial = false) {
	if (!sent) {
		return {false, partial
			? Text("Some messages may have been sent. Check the chat.",
				"Часть сообщений могла уйти. Проверьте в чате.")
			: Text("Could not send", "Не получилось отправить"),
			u"Telegram rejected the message"_q};
	}
	return {true, scheduled
		? Text("Scheduled for ", "Запланировано на ")
			+ TimeText(QDateTime::fromSecsSinceEpoch(scheduled))
		: Text("Sent · ", "Отправлено · ")
			+ QTime::currentTime().toString(u"HH:mm"_q)};
}

bool StillSendable(Main::Session *session, const ActionCard &card) {
	if (card.chats.empty() || !Allowed(card.chats.front())) {
		return false;
	}
	const auto history = card.chats.front();
	const auto peer = history->peer;
	if (&history->session() != session
		|| QString::number(peer->id.value) != card.snapshot["peer"].toString()
		|| peer->starsPerMessageChecked() > 0
		|| peer->slowmodeApplied()
		|| QString::number(Sender(session, history)->id.value) != card.snapshot["sender"].toString()) {
		return false;
	}
	for (const auto &file : card.files) {
		if (file.data.isEmpty() || !Data::CanSend(peer,
			file.photo ? ChatRestriction::SendPhotos : ChatRestriction::SendFiles, false)) {
			return false;
		}
	}
	const auto reply = card.snapshot["reply"].toString().toLongLong();
	if (reply) {
		const auto item = session->data().message(peer, MsgId(reply));
		const auto edited = item ? item->Get<HistoryMessageEdited>() : nullptr;
		if (!item || !Allowed(item)
			|| item->originalText().text != card.snapshot["reply_text"].toString()
			|| QString::number(item->topicRootId().bare) != card.snapshot["topic"].toString()
			|| int(item->date()) != card.snapshot["reply_date"].toInt()
			|| (edited ? int(edited->date) : 0) != card.snapshot["reply_edit"].toInt()) {
			return false;
		}
	}
	const auto text = TextWithTags{card.text};
	return !GetErrorForSending(history, {
		.topicRootId = MsgId(card.snapshot["topic"].toString().toLongLong()),
		.text = &text,
		.messagesCount = 1,
	});
}

class PrepareAttachment final : public Task {
public:
	PrepareAttachment(FileLoadTask::Args args,
			Fn<void(std::shared_ptr<FilePrepareResult>)> done)
	: _task(std::move(args))
	, _done(std::move(done)) {
	}

	void process() override {
		_task.process();
	}

	void finish() override {
		_done(_task.peekResult());
	}

private:
	FileLoadTask _task;
	Fn<void(std::shared_ptr<FilePrepareResult>)> _done;

};

class SendAttachments final : public QObject {
public:
	SendAttachments(Main::Session *session, ActionCard card,
			Api::MessageToSend message, ActionDone done)
	: _session(session)
	, _card(std::move(card))
	, _action(std::move(message.action))
	, _caption(std::move(message.textWithTags))
	, _done(std::move(done)) {
		const auto weak = QPointer<SendAttachments>(this);
		session->lifetime().add([weak] { delete weak.data(); });
		session->data().newItemAdded() | rpl::on_next([=](not_null<HistoryItem*> item) {
			observe(item);
		}, _lifetime);
		session->data().itemIdChanged() | rpl::on_next([=](Data::Session::IdChange change) {
			if (_item && change.newId.peer == _action.history->peer->id
				&& change.oldId == _localId) {
				_item = nullptr;
				_localId = 0;
				++_index;
				_sent = true;
				InvokeQueued(this, [=] { next(); });
			}
		}, _lifetime);
		session->data().itemDataChanges() | rpl::on_next([=](not_null<HistoryItem*> item) {
			if (item == _item && item->hasFailed()) {
				finish(false);
			}
		}, _lifetime);
		rpl::merge(session->uploader().photoFailed(), session->uploader().documentFailed()
		) | rpl::on_next([=](FullMsgId id) {
			if (_item && id.peer == _action.history->peer->id && id.msg == _localId) {
				finish(false);
			}
		}, _lifetime);
		session->data().itemRemoved() | rpl::on_next([=](not_null<const HistoryItem*> item) {
			if (item == _item) {
				_item = nullptr;
				finish(false);
			}
		}, _lifetime);
	}

	void start() {
		if (_caption.text.size() > Data::PremiumLimits(_session).captionLengthCurrent()) {
			auto text = Api::MessageToSend(_action);
			text.textWithTags = std::exchange(_caption, {});
			_session->api().sendMessage(std::move(text), std::nullopt,
				crl::guard(this, [=](bool sent) {
					if (sent) {
						_sent = true;
						next();
					} else {
						finish(false);
					}
				}));
		} else {
			next();
		}
	}

private:
	void observe(not_null<HistoryItem*> item) {
		if (item->history() != _action.history || !item->isSending()) {
			return;
		}
		const auto media = item->media();
		const auto document = media ? media->document() : nullptr;
		const auto photo = media ? media->photo() : nullptr;
		if ((document && document->id == _fileId) || (photo && photo->id == _fileId)) {
			_item = item;
			_localId = item->id;
		}
	}

	void next() {
		if (_finished) {
			return;
		} else if (_index == int(_card.files.size())) {
			finish(true);
			return;
		} else if (!StillSendable(_session, _card)) {
			finish(false);
			return;
		}
		const auto &file = _card.files[_index];
		_fileId = base::RandomValue<uint64>();
		auto options = _action.options;
		const auto peer = _action.history->peer;
		options.groupEphemeralFileReply = (peer->isChat() || peer->isMegagroup())
			&& _session->ephemeralMessages().isEphemeralBotReply(_action.replyTo.messageId);
		_session->api().fileLoader()->addTask(std::make_unique<PrepareAttachment>(FileLoadTask::Args{
			.session = _session,
			.filepath = {},
			.content = file.data,
			.type = file.photo ? SendMediaType::Photo : SendMediaType::File,
			.to = FileLoadTo(peer->id, options, _action.replyTo, MsgId()),
			.caption = std::exchange(_caption, {}),
			.idOverride = _fileId,
			.displayName = file.name,
		}, crl::guard(this, [=](std::shared_ptr<FilePrepareResult> ready) {
			if (!ready || ready->filesize <= 0 || !StillSendable(_session, _card)) {
				finish(false);
				return;
			}
			Api::SendConfirmedFile(_session, ready);
			if (!_item && _action.options.scheduled) {
				for (const auto &id : _session->scheduledMessages().list(_action.history).ids) {
					if (const auto item = _session->data().message(id)) {
						observe(item);
					}
				}
			}
		})));
	}

	void finish(bool sent) {
		if (std::exchange(_finished, true)) {
			return;
		}
		_lifetime.destroy();
		const auto result = SendResult(sent, _action.options.scheduled, _sent);
		const auto done = std::move(_done);
		deleteLater();
		done(result);
	}

	Main::Session *_session;
	ActionCard _card;
	Api::SendAction _action;
	TextWithTags _caption;
	ActionDone _done;
	rpl::lifetime _lifetime;
	HistoryItem *_item = nullptr;
	MsgId _localId = 0;
	uint64 _fileId = 0;
	int _index = 0;
	bool _sent = false;
	bool _finished = false;

};

} // namespace

QString PrepareSend(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	const auto parsed = ParseSendAction(card.name, card.args, QDateTime::currentDateTime());
	if (!parsed.error.isEmpty()) {
		return parsed.error;
	}
	const auto history = parsed.chat == u"me"_q
		? session->data().history(session->user()).get()
		: labels.history(parsed.chat);
	if (!history || &history->session() != session || !Allowed(history)) {
		return u"unknown or unavailable chat"_q;
	}
	const auto peer = history->peer;
	if (const auto error = SelectSendFiles(parsed.attachments, card.files); !error.isEmpty()) {
		return error;
	}
	for (const auto &file : card.files) {
		if (!Data::CanSend(peer,
			file.photo ? ChatRestriction::SendPhotos : ChatRestriction::SendFiles, false)) {
			return u"cannot send attachments to this chat"_q;
		}
	}
	if (peer->starsPerMessageChecked() > 0) {
		return u"paid messages are not allowed"_q;
	} else if (peer->slowmodeApplied()) {
		return u"slow mode is enabled"_q;
	}
	auto reply = static_cast<HistoryItem*>(nullptr);
	if (parsed.reply) {
		const auto id = labels.message(history, parsed.reply);
		reply = id ? session->data().message(peer, MsgId(id)) : nullptr;
		if (!reply || !Allowed(reply)) {
			return u"unknown or unavailable reply"_q;
		}
	}
	const auto text = TextWithTags{parsed.text};
	const auto error = GetErrorForSending(history, {
		.topicRootId = reply ? reply->topicRootId() : MsgId(),
		.text = &text,
		.messagesCount = std::max(int(card.files.size()), 1),
	});
	if (error) {
		return u"cannot write to this chat"_q;
	}
	const auto sender = Sender(session, history);
	card.chats = {history};
	card.text = ToolMessageText(parsed.text);
	if (card.text.isEmpty() && card.files.empty()) {
		return u"empty message"_q;
	}
	card.at = parsed.at;
	card.title = card.name == u"remind"_q
		? Text("Remind me", "Напомнить")
		: Text("Send message", "Отправить сообщение");
	auto details = QStringList();
	if (sender != session->user() || peer->isBroadcast()) {
		details.push_back(Text("From: ", "От имени: ")
			+ ToolMessageText((peer->isBroadcast() && sender == session->user())
				? peer->name() : sender->name()));
	}
	if (reply) {
		details.push_back(Text("Reply to: ", "В ответ на: ")
			+ ToolMessageText(reply->originalText().text));
	}
	card.detail = details.join('\n');
	auto files = QJsonArray();
	for (const auto &file : card.files) {
		files.append(QJsonObject{{"id", file.id}, {"name", file.name}, {"size", file.size}});
	}
	card.snapshot = {
		{"files", files},
		{"peer", QString::number(peer->id.value)},
		{"sender", QString::number(sender->id.value)},
		{"reply", reply ? QString::number(reply->id.bare) : QString()},
		{"topic", reply ? QString::number(reply->topicRootId().bare) : QString()},
		{"reply_text", reply ? reply->originalText().text : QString()},
		{"reply_date", reply ? int(reply->date()) : 0},
		{"reply_edit", reply && reply->Get<HistoryMessageEdited>()
			? int(reply->Get<HistoryMessageEdited>()->date) : 0},
	};
	return {};
}

void SubmitSend(Main::Session *session, ActionCard card, ActionDone done) {
	if (!StillSendable(session, card)) {
		done({false, {}, u"chat unavailable"_q});
		return;
	}
	const auto history = card.chats.front();
	auto message = AssistantMessage(history, card.text,
		card.at.isValid() ? TimeId(card.at.toSecsSinceEpoch()) : 0);
	auto &action = message.action;
	action.options.sendAs = Sender(session, history);
	const auto id = card.snapshot["reply"].toString().toLongLong();
	if (id) {
		action.replyTo.messageId = FullMsgId(history->peer->id, MsgId(id));
		action.replyTo.topicRootId = MsgId(card.snapshot["topic"].toString().toLongLong());
	}
	applyGhostScheduling(action, card.text);
	const auto scheduled = action.options.scheduled;
	if (!card.files.empty()) {
		const auto send = new SendAttachments(session, std::move(card), std::move(message), std::move(done));
		send->start();
		return;
	}
	session->api().sendMessage(std::move(message), std::nullopt,
		[done = std::move(done), scheduled](bool sent) {
			done(SendResult(sent, scheduled));
		});
}

} // namespace HqAi
