/*
This file is part of Telegram Desktop,
the official desktop application for the Telegram messaging service.

For license and copyright information please follow this link:
https://github.com/telegramdesktop/tdesktop/blob/master/LEGAL
*/
#include "api/api_send_progress.h"

#include "apiwrap.h"
#include "base/unixtime.h"
#include "data/data_peer.h"
#include "data/data_peer_values.h"
#include "data/data_secret_chat.h"
#include "data/data_user.h"
#include "history/history.h"
#include "main/main_session.h"
#include "secret_chats/secret_chats_instance.h"

// AyuGram includes
#include "ayu/ayu_settings.h"
#include "ayu/hq_ghost.h"
#include "ayu/hq_typing.h"


namespace Api {
namespace {

constexpr auto kCancelTypingActionTimeout = crl::time(5000);
constexpr auto kSendMySpeakingInterval = 3 * crl::time(1000);
constexpr auto kSendMyTypingInterval = 5 * crl::time(1000);
constexpr auto kSendTypingsToOfflineFor = TimeId(30);

} // namespace

SendProgressManager::SendProgressManager(not_null<Main::Session*> session)
: _session(session)
, _stopTypingTimer([=] {
	const auto history = base::take(_stopTypingHistory);
	if (history->peer->isSecretChat()) {
		update(history, SendProgressType::Typing, -1);
	} else {
		cancelTyping(history);
	}
}) {
}

void SendProgressManager::cancel(
		not_null<History*> history,
		SendProgressType type) {
	cancel(history, 0, type);
}

void SendProgressManager::cancel(
		not_null<History*> history,
		MsgId topMsgId,
		SendProgressType type) {
	const auto i = _requests.find(Key{ history, topMsgId, type });
	if (i != _requests.end()) {
		_session->api().request(i->second).cancel();
		_requests.erase(i);
	}
}

void SendProgressManager::cancelTyping(not_null<History*> history) {
	_stopTypingTimer.cancel();
	cancel(history, SendProgressType::Typing);
}

void SendProgressManager::update(
		not_null<History*> history,
		SendProgressType type,
		int progress) {
	update(history, 0, type, progress);
}

void SendProgressManager::update(
		not_null<History*> history,
		MsgId topMsgId,
		SendProgressType type,
		int progress) {
	const auto peer = history->peer;
	const auto secret = peer->asSecretChat();
	const auto doing = (progress >= 0);
	const auto key = Key{ history, topMsgId, type };
	if (secret) {
		if (type != SendProgressType::Typing) {
			return;
		}
		if (doing) {
			_stopTypingHistory = history;
			_stopTypingTimer.callOnce(kCancelTypingActionTimeout);
		}
		if (updated(key, doing)) {
			secret->session().secretChats().sendTyping(secret, doing);
		}
		return;
	} else if (AyuTyping::Active(peer)
		|| peer->isSelf()
		|| (peer->isChannel()
			&& !peer->isMegagroup()
			&& type != SendProgressType::Speaking)) {
		return;
	}
	if (updated(key, doing)) {
		cancel(history, topMsgId, type);
		if (doing) {
			send(key, progress);
		}
	}
}

bool SendProgressManager::updated(const Key &key, bool doing) {
	const auto now = crl::now();
	const auto i = _updated.find(key);
	if (doing) {
		const auto sendEach = (key.type == SendProgressType::Speaking)
			? kSendMySpeakingInterval
			: kSendMyTypingInterval;
		if (i == end(_updated)) {
			_updated.emplace(key, now + 2 * sendEach);
		} else if (i->second > now + sendEach) {
			return false;
		} else {
			i->second = now + 2 * sendEach;
		}
	} else {
		if (i == end(_updated)) {
			return false;
		} else if (i->second <= now) {
			return false;
		} else {
			_updated.erase(i);
		}
	}
	return true;
}

void SendProgressManager::updatePersistent(
		not_null<History*> history,
		SendProgressType type) {
	if (history->peer->isSecretChat() || !AyuTyping::Active(history->peer)) {
		return;
	}
	if (_stopTypingHistory == history) {
		cancelTyping(history);
	}
	cancel(history, type);
	send(Key{ history, 0, type }, 0, true);
}

void SendProgressManager::send(
		const Key &key,
		int progress,
		bool persistent) {
	if (!persistent && skipRequest(key)) {
		return;
	} else if (persistent) {
		// Nobody sees the activity while the other person is away.
		const auto user = key.history->peer->asUser();
		const auto till = user ? user->lastseen().onlineTill() : TimeId();
		if (till && till < base::unixtime::now() - kSendTypingsToOfflineFor) {
			return;
		}
	}

	// AyuGram sendUploadProgress
	if (!persistent && AyuGhost::hideTyping(key.history->peer)) {
		DEBUG_LOG(("[AyuGram] Don't send upload progress"));
		return;
	}

	const auto now = crl::now();
	const auto previous = _lastActionSent.find(key.history);
	if (persistent && previous != _lastActionSent.end()
		&& now < previous->second + kSendMyTypingInterval) {
		return;
	}

	using Type = SendProgressType;
	const auto action = [&]() -> MTPsendMessageAction {
		const auto p = MTP_int(progress);
		switch (key.type) {
		case Type::Typing: return MTP_sendMessageTypingAction();
		case Type::RecordVideo: return MTP_sendMessageRecordVideoAction();
		case Type::UploadVideo: return MTP_sendMessageUploadVideoAction(p);
		case Type::RecordVoice: return MTP_sendMessageRecordAudioAction();
		case Type::UploadVoice: return MTP_sendMessageUploadAudioAction(p);
		case Type::RecordRound: return MTP_sendMessageRecordRoundAction();
		case Type::UploadRound: return MTP_sendMessageUploadRoundAction(p);
		case Type::UploadPhoto: return MTP_sendMessageUploadPhotoAction(p);
		case Type::UploadFile: return MTP_sendMessageUploadDocumentAction(p);
		case Type::ChooseLocation: return MTP_sendMessageGeoLocationAction();
		case Type::ChooseContact: return MTP_sendMessageChooseContactAction();
		case Type::PlayGame: return MTP_sendMessageGamePlayAction();
		case Type::Speaking: return MTP_speakingInGroupCallAction();
		case Type::ChooseSticker: return MTP_sendMessageChooseStickerAction();
		default: return MTP_sendMessageTypingAction();
		}
	}();
	auto request = _session->api().request(MTPmessages_SetTyping(
		MTP_flags(key.topMsgId
			? MTPmessages_SetTyping::Flag::f_top_msg_id
			: MTPmessages_SetTyping::Flag(0)),
		key.history->peer->input(),
		MTP_int(key.topMsgId),
		action
	));
	const auto requestId = (persistent
		? request.handleFloodErrors()
		: request
	).done([=](const MTPBool &result, mtpRequestId requestId) {
		done(requestId);
	}).fail([=](const MTP::Error &error, mtpRequestId requestId) {
		done(requestId);
		if (persistent) {
			if (MTP::IsFloodError(error)) {
				AyuTyping::StopSession(_session);
			} else if (error.code() == 400 || error.code() == 403) {
				AyuTyping::Stop(key.history->peer);
			}
		}
	}).send();
	_requests.emplace(key, requestId);
	_lastActionSent[key.history] = now;

	if (!persistent && key.type == Type::Typing) {
		_stopTypingHistory = key.history;
		_stopTypingTimer.callOnce(kCancelTypingActionTimeout);
	}
}

bool SendProgressManager::skipRequest(const Key &key) const {
	const auto user = key.history->peer->asUser();
	if (!user) {
		return false;
	} else if (user->isSelf()) {
		return true;
	} else if (user->isBot() && !user->isSupport()) {
		return true;
	}
	const auto recently = base::unixtime::now() - kSendTypingsToOfflineFor;
	const auto lastseen = user->lastseen();
	if (lastseen.isRecently()) {
		return false;
	} else if (const auto value = lastseen.onlineTill()) {
		return (value < recently);
	}
	return true;
}

void SendProgressManager::done(mtpRequestId requestId) {
	for (auto i = _requests.begin(), e = _requests.end(); i != e; ++i) {
		if (i->second == requestId) {
			_requests.erase(i);
			break;
		}
	}
}

} // namespace Api
