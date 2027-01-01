#include "ayu/ai/hq_ai_messages.h"

#include "api/api_transcribes.h"
#include "apiwrap.h"
#include "ayu/hq_lock.h"
#include "ayu/ai/hq_ai_photo.h"
#include "ayu/ai/hq_ai_answer.h"
#include "ayu/ai/hq_ai_client.h"
#include "data/data_forum_topic.h"
#include "data/data_forum.h"
#include "data/data_media_types.h"
#include "data/data_peer.h"
#include "data/data_replies_list.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "history/history_item.h"
#include "main/main_session.h"
#include "mtproto/sender.h"

#include <QtCore/QDateTime>
#include <QtCore/QRegularExpression>
#include <QtCore/QTimer>

#include <set>

namespace HqAi {
namespace {

[[nodiscard]] MessagePolicy Policy(History *history) {
	auto result = MessagePolicy();
	if (!history || history->peer->isSecretChat()) {
		result.foreignChat = true;
		return result;
	}
	const auto peer = history->peer;
	result.locked = AyuLock::Locked(peer);
	result.lockUnavailable = AyuLock::Failed(&history->session());
	// Several people write to the direct messages of a channel. Their
	// messages must not get into an answer to somebody else.
	result.foreignChat = peer->amMonoforumAdmin();
	result.authChat = (peer->id == peerFromUser(UserId(777000)));
	result.peerCopyRestricted = peer->isAyuNoForwards()
		|| !peer->allowsForwarding();
	return result;
}

void RemoveUsernames(QString &text) {
	static const auto expression = QRegularExpression(
		u"(?<![A-Za-z0-9_.+-])@[A-Za-z0-9_]+"_q);
	text.remove(expression);
}

struct UnreadState {
	int count = 0;
	MsgId readTill = 0;
};

[[nodiscard]] UnreadState Unread(History *history, MsgId rootId) {
	if (!rootId) {
		// A group with topics counts unread messages inside each topic.
		return (history->inboxReadTillKnown() && !history->isForum())
			? UnreadState{ history->unreadCount(), history->inboxReadTillId() }
			: UnreadState();
	}
	const auto topic = history->peer->forumTopicFor(rootId);
	const auto replies = topic ? topic->replies() : nullptr;
	return (replies && replies->unreadCountKnown())
		? UnreadState{ replies->unreadCountCurrent(), replies->inboxReadTillId() }
		: UnreadState();
}

[[nodiscard]] QString Author(PeerData *peer, bool russian) {
	const auto fallback = russian ? u"Участник"_q : u"Participant"_q;
	if (!peer) {
		return fallback;
	}
	const auto user = peer->asUser();
	auto result = user
		? (user->firstName + ' ' + user->lastName).trimmed()
		: peer->name();
	RemoveUsernames(result);
	return result.trimmed().isEmpty() ? fallback : result.trimmed();
}

[[nodiscard]] QString Duration(int seconds) {
	return u"%1:%2"_q.arg(seconds / 60).arg(seconds % 60, 2, 10, QChar('0'));
}

struct MediaDescription {
	QString text;
	bool blocked = false;
};

[[nodiscard]] MediaDescription Describe(
		const MTPMessageMedia &media,
		bool russian) {
	if (media.type() == mtpc_messageMediaPaidMedia) {
		return { {}, true };
	} else if (media.type() == mtpc_messageMediaPhoto) {
		const auto &photo = media.c_messageMediaPhoto();
		return { russian ? u"[фото]"_q : u"[photo]"_q,
			photo.vttl_seconds() != nullptr };
	} else if (media.type() == mtpc_messageMediaDocument) {
		const auto &data = media.c_messageMediaDocument();
		if (data.vttl_seconds()) {
			return { {}, true };
		}
		auto label = russian ? u"[файл]"_q : u"[file]"_q;
		if (const auto document = data.vdocument()) {
			if (document->type() == mtpc_document) {
				for (const auto &attribute : document->c_document().vattributes().v) {
					if (attribute.type() == mtpc_documentAttributeAudio) {
						const auto &audio = attribute.c_documentAttributeAudio();
						if (audio.is_voice()) {
							label = (russian ? u"[голосовое, %1]"_q : u"[voice, %1]"_q)
								.arg(Duration(audio.vduration().v));
						} else {
							label = russian ? u"[аудио]"_q : u"[audio]"_q;
						}
					} else if (attribute.type() == mtpc_documentAttributeVideo) {
						label = russian ? u"[видео]"_q : u"[video]"_q;
					} else if (attribute.type() == mtpc_documentAttributeSticker) {
						label = russian ? u"[стикер]"_q : u"[sticker]"_q;
					}
				}
			}
		}
		return { label, false };
	} else if (media.type() == mtpc_messageMediaInvoice) {
		return { russian ? u"[счёт]"_q : u"[invoice]"_q,
			media.c_messageMediaInvoice().vextended_media() != nullptr };
	} else if (media.type() == mtpc_messageMediaEmpty
		|| media.type() == mtpc_messageMediaWebPage) {
		return {};
	} else if (media.type() == mtpc_messageMediaContact) {
		return { russian ? u"[контакт]"_q : u"[contact]"_q, false };
	} else if (media.type() == mtpc_messageMediaGeo
		|| media.type() == mtpc_messageMediaGeoLive
		|| media.type() == mtpc_messageMediaVenue) {
		return { russian ? u"[место]"_q : u"[location]"_q, false };
	}
	return { russian ? u"[медиа]"_q : u"[media]"_q, false };
}

[[nodiscard]] QString MessageText(const MTPDmessage &message) {
	auto text = qs(message.vmessage());
	auto replacements = std::vector<std::pair<int, int>>();
	if (const auto entities = message.ventities()) {
		for (const auto &entity : entities->v) {
			if (entity.type() == mtpc_messageEntityMention) {
				const auto &mention = entity.c_messageEntityMention();
				replacements.emplace_back(mention.voffset().v, mention.vlength().v);
			} else if (entity.type() == mtpc_messageEntityPhone) {
				const auto &phone = entity.c_messageEntityPhone();
				replacements.emplace_back(phone.voffset().v, phone.vlength().v);
			}
		}
	}
	ranges::sort(replacements, std::greater<>());
	for (const auto &[offset, length] : replacements) {
		if (offset >= 0 && length > 0 && offset + length <= text.size()) {
			text.remove(offset, length);
		}
	}
	return text;
}

} // namespace

QString ChatTitle(History *history, bool russian) {
	return Allowed(history) ? Author(history->peer, russian) : QString();
}

MessageSelection Explanation(HistoryItem *item, bool russian) {
	if (!Allowed(item)) {
		return {};
	}
	auto messages = std::vector<Message>();
	const auto append = [&](not_null<HistoryItem*> entry) {
		const auto &original = entry->originalText();
		auto text = original.text;
		for (const auto &entity : ranges::views::reverse(original.entities)) {
			if (entity.type() == EntityType::Phone
				|| entity.type() == EntityType::Mention) {
				text.remove(entity.offset(), entity.length());
			}
		}
		RemoveUsernames(text);
		if (IsPhoto(entry)) {
			text.prepend(russian ? u"[фото] "_q : u"[photo] "_q);
		}
		if (text.trimmed().isEmpty()) {
			return;
		}
		if (IsPhoto(item)) {
			messages.push_back({ entry->id.bare, {}, {}, text.trimmed() });
			return;
		}
		messages.push_back({
			entry->id.bare,
			entry->author()->isSelf()
				? (russian ? u"Я"_q : u"Me"_q)
				: Author(entry->author(), russian),
			QDateTime::fromSecsSinceEpoch(entry->date())
				.toLocalTime().toString(Qt::ISODate),
			text.trimmed(),
		});
	};
	const auto reply = item->replyToFullId();
	if (!IsPhoto(item) && reply && reply.peer == item->history()->peer->id) {
		const auto parent = item->history()->owner().message(reply);
		if (Allowed(parent) && parent->topicRootId() == item->topicRootId()) {
			append(parent);
		}
	}
	append(item);
	return (messages.empty() || messages.back().id != item->id.bare)
		? MessageSelection()
		: SelectMessages(std::move(messages), RequestLimit(int(Instructions(Action::Explain, false).size())));
}

bool Allowed(History *history) {
	return Allowed(Policy(history));
}

bool OnlyCopyForbidden(History *history) {
	return OnlyCopyForbidden(Policy(history));
}

bool HasUnread(History *history, std::int64_t rootId) {
	return Allowed(history) && Unread(history, MsgId(rootId)).count > 0;
}

std::vector<DigestTopic> DigestTopics(History *history, bool unreadOnly, std::int64_t since) {
	auto result = std::vector<DigestTopic>();
	if (!Allowed(history)) return result;
	if (const auto forum = history->peer->forum()) {
		forum->enumerateTopics([&](not_null<Data::ForumTopic*> topic) {
			const auto root = topic->rootId().bare;
			const auto unread = Unread(history, MsgId(root)).count;
			const auto last = topic->chatListMessage();
			if (unreadOnly ? (unread > 0) : (!last || last->date() > since)) {
				result.push_back({root, topic->title(), unread});
			}
		});
	} else if (const auto unread = Unread(history, 0).count; !unreadOnly || unread > 0) {
		result.push_back({0, {}, unread});
	}
	return result;
}

void LoadDigestTopics(QObject *context, History *history, bool unreadOnly, std::int64_t since,
		std::function<void(std::vector<DigestTopic>)> done) {
	const auto forum = history->peer->forum();
	if (Allowed(history) && forum && !forum->topicsList()->loaded()) {
		forum->requestTopics();
		QTimer::singleShot(200, context, [=, done = std::move(done)]() mutable {
			LoadDigestTopics(context, history, unreadOnly, since, std::move(done));
		});
	} else {
		done(DigestTopics(history, unreadOnly, since));
	}
}

bool StillAllowed(History *history, const MessageSelection &selection) {
	if (!Allowed(history)) {
		return false;
	}
	for (const auto &message : selection.messages) {
		const auto source = message.chat ? selection.chats[message.chat - 1] : history;
		if (message.chat && !Allowed(source)) {
			return false;
		}
		const auto item = source->owner().message(source->peer, MsgId(message.id));
		if (item && !Allowed(item)) {
			return false;
		}
	}
	return true;
}

bool Allowed(HistoryItem *item) {
	if (!item) {
		return false;
	}
	auto policy = Policy(item->history());
	if (!Allowed(policy)) {
		return false;
	}
	policy.messageCopyRestricted = item->isAyuNoForwards();
	policy.archivedDeleted = item->isDeleted();
	policy.oldRevision = !item->isRegular();
	policy.disappearing = item->ttlDestroyAt() != 0
		|| item->isEphemeral()
		|| item->isBurnt();
	policy.paidMedia = item->hasUnpaidContent();
	policy.service = item->isService();
	if (const auto media = item->media()) {
		policy.disappearing |= media->ttlSeconds() != 0;
		if (const auto invoice = media->invoice()) {
			policy.paidMedia |= invoice->isPaidMedia
				|| Data::HasExtendedMedia(*invoice);
		}
	}
	return Allowed(policy);
}

class MessageLoader::Impl final {
public:
	explicit Impl(Main::Session *session)
	: _session(session)
	, _api(&session->mtp()) {
	}

	void cancel() {
		if (const auto request = std::exchange(_request, 0)) {
			_api.request(request).cancel();
		}
		_done = {};
		_messages.clear();
		_seen.clear();
		_chats.clear();
		_unreadTotal = _unreadScanned = 0;
	}

	void load(
			History *history,
			std::int64_t rootId,
			MessageRange range,
			bool russian,
			std::function<void(MessageSelection)> done,
			std::int64_t target) {
		cancel();
		_history = history;
		_rootId = int(rootId);
		_russian = russian;
		_done = std::move(done);
		_offset = int(target ? target + 1 : 0);
		_target = target;
		_minimumId = 0;
		_minimumDate = 0;
		_unreadOnly = false;
		_reading = false;
		_searching = false;
		_maximumDate = 0;
		_offsetDate = 0;
		_scam = (range == MessageRange::Scam);
		_digest = (range == MessageRange::Digest);
		_more = false;
		_latestOnly = _scam || (range == MessageRange::Last30)
			|| (range == MessageRange::Last100);
		_pageSize = _scam ? 11 : (range == MessageRange::Last30) ? 30 : 100;
		_limit = (_latestOnly || _digest) ? _pageSize : 501;
		if (!Allowed(history) || &history->session() != _session) {
			finish(u"blocked"_q);
			return;
		}
		if (target) {
			const auto item = _session->data().message(history->peer, MsgId(target));
			if (item && !Allowed(item)) {
				finish(u"blocked"_q);
				return;
			}
		}
		if (_digest || range == MessageRange::Unread) {
			const auto unread = Unread(history, MsgId(rootId));
			if (!unread.count) {
				finish(u"no_messages"_q);
				return;
			}
			_minimumId = int(unread.readTill.bare);
			_remaining = std::min(unread.count, _limit);
			_more = _digest && (unread.count > _limit);
		} else if (range == MessageRange::Today) {
			_minimumDate = QDate::currentDate().startOfDay().toSecsSinceEpoch();
		} else if (range == MessageRange::Week) {
			_minimumDate = QDateTime::currentDateTime().addDays(-7).toSecsSinceEpoch();
		}
		request();
	}

	void read(
			History *history,
			MessageReadOptions options,
			bool russian,
			std::function<void(MessageSelection)> done) {
		cancel();
		_history = history;
		_russian = russian;
		_done = std::move(done);
		_reading = true;
		_unreadOnly = options.unreadOnly;
		_waitForFlood = options.waitForFlood;
		_searching = false;
		_digest = _scam = _latestOnly = _more = false;
		_rootId = int(options.rootId);
		_target = 0;
		_limit = options.countLimit();
		_pageSize = std::min(_limit, 100);
		_offset = int(options.before);
		_minimumId = 0;
		_minimumDate = options.from.isValid() ? options.from.toSecsSinceEpoch() : 0;
		_maximumDate = options.to.isValid() ? options.to.toSecsSinceEpoch() : 0;
		_offsetDate = _maximumDate;
		if (!Allowed(history) || &history->session() != _session) {
			finish(u"blocked"_q);
			return;
		}
		if (options.unreadOnly) {
			const auto unread = Unread(history, MsgId(_rootId));
			if (!unread.count) {
				finish(u"no_messages"_q);
				return;
			}
			_minimumId = int(unread.readTill.bare);
			_unreadTotal = unread.count;
		}
		request();
	}

	void search(
			History *history,
			MessageSearchOptions options,
			bool russian,
			std::function<void(MessageSelection)> done) {
		cancel();
		_history = history;
		_russian = russian;
		_done = std::move(done);
		_reading = true;
		_unreadOnly = false;
		_searching = true;
		_digest = _scam = _latestOnly = _more = false;
		_rootId = _offset = _minimumId = 0;
		_target = 0;
		_limit = _pageSize = std::clamp(options.limit, 1, 50);
		_minimumDate = options.from.isValid() ? options.from.toSecsSinceEpoch() : 0;
		_maximumDate = options.to.isValid() ? options.to.toSecsSinceEpoch() : 0;
		_mineOnly = options.mineOnly;
		if (history && (!Allowed(history) || &history->session() != _session)) {
			finish(u"blocked"_q);
			return;
		}
		if (history) {
			using Flag = MTPmessages_Search::Flag;
			send(MTPmessages_Search(
				MTP_flags(options.mineOnly ? Flag::f_from_id : Flag()),
				history->peer->input(),
				MTP_string(options.query),
				options.mineOnly ? _session->user()->input() : MTP_inputPeerEmpty(),
				MTP_inputPeerEmpty(),
				MTP_vector<MTPReaction>(),
				MTP_int(0),
				MTP_inputMessagesFilterEmpty(),
				MTP_int(int(_minimumDate)),
				MTP_int(int(_maximumDate)),
				MTP_int(0),
				MTP_int(0),
				MTP_int(_limit),
				MTP_int(0),
				MTP_int(0),
				MTP_long(0)));
		} else {
			send(MTPmessages_SearchGlobal(
				MTP_flags(0),
				MTP_int(0),
				MTPInputChannel(),
				MTP_string(options.query),
				MTP_inputMessagesFilterEmpty(),
				MTP_int(int(_minimumDate)),
				MTP_int(int(_maximumDate)),
				MTP_int(0),
				MTP_inputPeerEmpty(),
				MTP_int(0),
				MTP_int(_limit)));
		}
	}

private:
	void finish(QString error = {}) {
		auto result = _reading
			? MessageSelection{ std::move(_messages) }
			: SelectMessages(std::move(_messages), RequestLimit(int(Instructions(
				_scam ? Action::Scam : Action::Summary, false).size())));
		result.chats = std::move(_chats);
		result.droppedOlder |= _more;
		result.omitted = (_reading && _unreadOnly && _more)
			? std::max(0, _unreadTotal - _unreadScanned) : 0;
		result.error = std::move(error);
		if (!result.error.isEmpty()) {
			result.messages.clear();
		} else if (_history && !Allowed(_history)) {
			result.messages.clear();
			result.error = u"blocked"_q;
		} else if (result.messages.empty()) {
			result.error = u"no_messages"_q;
		}
		if (const auto done = std::exchange(_done, {})) {
			done(std::move(result));
		}
	}

	void request() {
		if (!Allowed(_history)) {
			finish(u"blocked"_q);
			return;
		}
		if (_rootId) {
			// Only this topic or these comments, not the whole group.
			send(MTPmessages_GetReplies(
				_history->peer->input(),
				MTP_int(_rootId),
				MTP_int(_offset),
				MTP_int(int(_offsetDate)),
				MTP_int(0),
				MTP_int(_pageSize),
				MTP_int(0),
				MTP_int(_minimumId),
				MTP_long(0)));
		} else {
			send(MTPmessages_GetHistory(
				_history->peer->input(),
				MTP_int(_offset),
				MTP_int(int(_offsetDate)),
				MTP_int(0),
				MTP_int(_pageSize),
				MTP_int(0),
				MTP_int(_minimumId),
				MTP_long(0)));
		}
	}

	template <typename Request>
	void send(Request &&request) {
		auto builder = _api.request(std::forward<Request>(request));
		auto &ready = builder.done([=](const MTPmessages_Messages &result) {
			_request = 0;
			received(result);
		}).fail([=](const MTP::Error &error) {
			_request = 0;
			finish(MTP::IsFloodError(error)
				? u"flood"_q
				: u"history_unavailable"_q);
		});
		_request = (_reading && !_searching && _waitForFlood)
			? ready.send() : ready.handleFloodErrors().send();
	}

	void received(const MTPmessages_Messages &result) {
		auto finished = true;
		auto next = _offset;
		result.match([&](const MTPDmessages_messagesNotModified &) {
		}, [&](const auto &data) {
			_session->data().processUsers(data.vusers());
			_session->data().processChats(data.vchats());
			finished = _searching || _latestOnly || data.vmessages().v.isEmpty();
			_more |= _searching && (data.vmessages().v.size() >= _limit);
			for (const auto &message : data.vmessages().v) {
				const auto id = int(IdFromMessage(message).bare);
				if (id > 0 && (!next || id < next)) {
					next = id;
				}
				if (id <= _minimumId && id > 0) {
					finished = true;
				}
				if (message.type() != mtpc_message) {
					continue;
				}
				const auto &entry = message.c_message();
				if (entry.vdate().v < _minimumDate || id <= _minimumId) {
					finished = true;
					continue;
				}
				if (_digest && entry.is_out()) {
					continue;
				}
				if (_maximumDate && entry.vdate().v >= _maximumDate) {
					continue;
				}
				append(entry);
				if (_reading && _messages.size() >= _limit) {
					_more = !_unreadOnly || _unreadTotal > _unreadScanned;
					finished = true;
					break;
				}
				if (_digest && !--_remaining) {
					finished = true;
					break;
				}
			}
		});
		if (!finished && next != _offset && _messages.size() < _limit) {
			_offset = next;
			request();
			return;
		}
		if (_searching) {
			ranges::sort(_messages, {}, &Message::time);
		} else {
			ranges::sort(_messages, {}, &Message::id);
		}
		if (_messages.size() > _limit) {
			_messages.erase(_messages.begin(), _messages.end() - _limit);
		}
		if (_target && (_messages.empty() || _messages.back().id != _target)) {
			finish(u"no_messages"_q);
		} else {
			finish();
		}
	}

	void append(const MTPDmessage &entry) {
		const auto id = entry.vid().v;
		const auto peer = peerFromMTP(entry.vpeer_id());
		if (!_history && !_session->data().peerLoaded(peer)) {
			return;
		}
		const auto history = _history ? _history
			: _session->data().history(peer).get();
		auto policy = Policy(history);
		policy.foreignChat |= (peer != history->peer->id);
		if (!Allowed(policy) || (_searching && _mineOnly && !entry.is_out())) {
			return;
		}
		if (_unreadOnly) {
			if (entry.is_out()) {
				return;
			}
			if (history->isForum()) {
				auto root = MsgId(Data::ForumTopic::kGeneralId);
				if (const auto reply = entry.vreply_to()) {
					if (reply->type() == mtpc_messageReplyHeader) {
						const auto &header = reply->c_messageReplyHeader();
						if (header.is_forum_topic()) {
							root = MsgId(header.vreply_to_top_id().value_or(
								header.vreply_to_msg_id().value_or_empty()));
						}
					}
				}
				const auto unread = Unread(history, root);
				if ((_rootId && root != MsgId(_rootId))
					|| !unread.count || id <= unread.readTill.bare) {
					return;
				}
			}
		}
		if (!_seen.emplace(history, id).second) {
			return;
		}
		if (_unreadOnly) ++_unreadScanned;
		policy.messageCopyRestricted = (entry.vflags().v
			& MTPDmessage::Flag::f_noforwards);
		policy.disappearing = entry.vttl_period() != nullptr;
		const auto media = entry.vmedia()
			? Describe(*entry.vmedia(), _russian)
			: MediaDescription();
		policy.paidMedia = media.blocked;
		const auto loaded = _session->data().message(history->peer, MsgId(id));
		if (!Allowed(policy) || (loaded && !Allowed(loaded))) {
			return;
		}
		// The owner may look for a number or an address, so read them whole.
		auto text = _reading ? qs(entry.vmessage()) : MessageText(entry);
		if (!media.text.isEmpty()) {
			text = media.text + (text.isEmpty() ? QString() : '\n' + text);
		}
		if (!_scam && loaded && loaded->mainView()) {
			const auto &transcription = _session->api().transcribes().entry(loaded);
			if (transcription.shown && !transcription.pending && !transcription.failed
				&& !transcription.result.isEmpty()) {
				text += '\n' + transcription.result;
			}
		}
		if (!_reading) {
			RemoveUsernames(text);
		}
		if (text.trimmed().isEmpty()) {
			return;
		}
		const auto sender = entry.vfrom_id()
			? _session->data().peer(peerFromMTP(*entry.vfrom_id())).get()
			: (entry.is_out() && !history->peer->isBroadcast())
			? static_cast<PeerData*>(_session->user().get())
			: history->peer.get();
		const auto mine = (sender == _session->user().get());
		auto message = Message{
			id,
			mine
				? (_russian ? u"Я"_q : u"Me"_q)
				: Author(sender, _russian),
			QDateTime::fromSecsSinceEpoch(entry.vdate().v)
				.toLocalTime().toString(Qt::ISODate),
			std::move(text),
			0,
			mine,
		};
		if (_scam && entry.ventities()) {
			const auto source = qs(entry.vmessage());
			for (const auto &entity : entry.ventities()->v) {
				if (entity.type() == mtpc_messageEntityTextUrl) {
					const auto &link = entity.c_messageEntityTextUrl();
					message.addLink(source, link.voffset().v, link.vlength().v,
						qs(link.vurl()));
				}
			}
		}
		if (!_history) {
			const auto found = ranges::find(_chats, history);
			if (found == _chats.end()) {
				_chats.push_back(history);
				message.chat = int(_chats.size());
			} else {
				message.chat = int(found - _chats.begin() + 1);
			}
		}
		_messages.push_back(std::move(message));
	}

	Main::Session *_session = nullptr;
	MTP::Sender _api;
	mtpRequestId _request = 0;
	History *_history = nullptr;
	bool _russian = false;
	bool _unreadOnly = false;
	bool _reading = false;
	bool _waitForFlood = false;
	bool _searching = false;
	bool _mineOnly = false;
	bool _latestOnly = false;
	bool _digest = false;
	bool _scam = false;
	bool _more = false;
	int _unreadTotal = 0;
	int _unreadScanned = 0;
	int _remaining = 0;
	int _rootId = 0;
	int _pageSize = 100;
	int _offset = 0;
	int _minimumId = 0;
	int _limit = 0;
	std::int64_t _target = 0;
	qint64 _minimumDate = 0;
	qint64 _maximumDate = 0;
	qint64 _offsetDate = 0;
	std::function<void(MessageSelection)> _done;
	std::vector<Message> _messages;
	std::set<std::pair<History*, int>> _seen;
	std::vector<History*> _chats;

};

MessageLoader::MessageLoader(Main::Session *session)
: _impl(std::make_unique<Impl>(session)) {
}

MessageLoader::~MessageLoader() = default;

void MessageLoader::load(
		History *history,
		std::int64_t rootId,
		MessageRange range,
		bool russian,
		std::function<void(MessageSelection)> done,
		std::int64_t target) {
	_impl->load(history, rootId, range, russian, std::move(done), target);
}

void MessageLoader::read(
		History *history,
		MessageReadOptions options,
		bool russian,
		std::function<void(MessageSelection)> done) {
	_impl->read(history, options, russian, std::move(done));
}

void MessageLoader::search(
		History *history,
		MessageSearchOptions options,
		bool russian,
		std::function<void(MessageSelection)> done) {
	_impl->search(history, std::move(options), russian, std::move(done));
}

void MessageLoader::cancel() {
	_impl->cancel();
}

} // namespace HqAi
