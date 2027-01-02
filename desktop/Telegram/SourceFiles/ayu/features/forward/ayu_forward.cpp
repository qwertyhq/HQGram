// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#include "ayu/features/forward/ayu_forward.h"

#include "apiwrap.h"
#include "ayu/features/forward/ayu_forward_rich.h"
#include "ayu/features/forward/ayu_sync.h"
#include "ayu/utils/telegram_helpers.h"
#include "base/random.h"
#include "base/unixtime.h"
#include "core/application.h"
#include "data/data_changes.h"
#include "data/data_document.h"
#include "data/data_peer.h"
#include "data/data_photo.h"
#include "data/data_session.h"
#include "history/history_item.h"
#include "lang_auto.h"
#include "storage/localimageloader.h"
#include "storage/storage_account.h"
#include "storage/storage_media_prepare.h"
#include "ui/chat/attach/attach_prepare.h"
#include "ui/text/text_utilities.h"

#include "styles/style_boxes.h"

namespace AyuForward {

std::unordered_map<PeerId, std::shared_ptr<ForwardState>> forwardStates;

bool isForwarding(const PeerId &id) {
	const auto fwState = forwardStates.find(id);
	if (id.value && fwState != forwardStates.end()) {
		const auto &state = *fwState->second;

		return state.state != ForwardState::State::Finished
			&& state.currentChunk < state.totalChunks
			&& !state.stopRequested
			&& ((state.totalChunks && state.totalMessages)
				|| state.state == ForwardState::State::Downloading);
	}
	return false;
}

void cancelForward(const PeerId &id, const Main::Session &session) {
	const auto fwState = forwardStates.find(id);
	if (fwState != forwardStates.end()) {
		fwState->second->stopRequested = true;
		fwState->second->updateBottomBar(
			base::make_weak(&session),
			id,
			ForwardState::State::Finished);
	}
}

std::pair<QString, QString> stateName(const PeerId &id) {
	const auto fwState = forwardStates.find(id);
	if (fwState == forwardStates.end()) {
		return std::make_pair(QString(), QString());
	}

	const auto state = fwState->second;
	if (state->state == ForwardState::State::Downloading) {
		return std::make_pair(
			tr::ayu_AyuForwardStatusLoadingMedia(tr::now),
			QString());
	}

	const auto messagesString = tr::ayu_AyuForwardStatusSentCount(
		tr::now,
		lt_count1,
		QString::number(state->sentMessages.load()),
		lt_count2,
		QString::number(state->totalMessages.load()));
	const auto chunkString = tr::ayu_AyuForwardStatusChunkCount(
		tr::now,
		lt_count1,
		QString::number(state->currentChunk.load() + 1),
		lt_count2,
		QString::number(state->totalChunks.load()));
	const auto partString = (state->totalChunks <= 1)
		? messagesString
		: (messagesString + u" • "_q + chunkString);

	auto status = QString();
	if (state->state == ForwardState::State::Preparing) {
		status = tr::ayu_AyuForwardStatusPreparing(tr::now);
	} else if (state->state == ForwardState::State::Sending) {
		status = tr::ayu_AyuForwardStatusForwarding(tr::now);
	} else {
		// ForwardState::State::Finished
		status = tr::ayu_AyuForwardStatusFinished(tr::now);
	}
	return std::make_pair(status, partString);
}

void ForwardState::updateBottomBar(
		base::weak_ptr<const Main::Session> session,
		PeerId peerId,
		State st) {
	state = st;
	crl::on_main([=] {
		if (const auto strong = session.get()) {
			strong->changes().peerUpdated(
				strong->data().peer(peerId),
				Data::PeerUpdate::Flag::Rights);
		}
	});
}

bool isAyuForwardNeeded(const std::vector<not_null<HistoryItem*>> &items) {
	const auto needAyuForward = [&](const auto &item)
	{
		return isAyuForwardNeeded(item);
	};
	return std::ranges::any_of(items, needAyuForward);
}

bool isAyuForwardNeeded(not_null<HistoryItem*> item) {
	return !item->history()->peer->isSecretChat()
		&& (item->isDeleted()
			|| item->isAyuNoForwards()
			|| (item->media() && item->media()->ttlSeconds()));
}

bool isFullAyuForwardNeeded(not_null<HistoryItem*> item) {
	return !item->history()->peer->isSecretChat()
		&& (item->from()->isAyuNoForwards()
			|| item->history()->peer->isAyuNoForwards());
}

namespace {

// The worker thread does not look inside 'document' and 'photo',
// the session that owns them may be destroyed meanwhile.
struct ForwardItem
{
	FullMsgId id;
	MessageGroupId groupId;
	TextWithTags text;
	DocumentData *document = nullptr;
	PhotoData *photo = nullptr;
	QString filename;
	SendMediaType mediaType = SendMediaType::Photo;
	crl::time duration = 0;
	bool sticker = false;
	bool ayuForwardNeeded = false;
	bool downloadable = false;
	bool richPage = false;
	bool invertMedia = false;
};

struct ForwardChunk
{
	bool isAyuForwardNeeded = false;
	std::vector<ForwardItem> items;
};

[[nodiscard]] SendMediaType ResolveMediaType(DocumentData *document) {
	if (!document) {
		return SendMediaType::Photo;
	} else if (document->isVoiceMessage()) {
		return SendMediaType::Audio;
	} else if (document->isVideoMessage()) {
		return SendMediaType::Round;
	} else if (document->isVideoFile() || document->isGifv()) {
		// to send video as video need to pass it as 'photo'
		// ref: `void HistoryWidget::sendingFilesConfirmed`
		return SendMediaType::Photo;
	}
	return SendMediaType::File;
}

[[nodiscard]] std::vector<ForwardItem> SnapshotItems(
		const HistoryItemsList &items,
		const std::vector<Api::SendAction> &actions) {
	if (std::ranges::any_of(actions, [](const auto &action) {
		return action.history->peer->isSecretChat();
	})) {
		return {};
	}
	auto result = std::vector<ForwardItem>();
	result.reserve(items.size());
	for (const auto &item : items) {
		if (item->history()->peer->isSecretChat()) {
			return {};
		}
		const auto media = item->media();
		const auto document = media ? media->document() : nullptr;
		result.push_back({
			.id = item->fullId(),
			.groupId = item->groupId(),
			.text = extractText(item),
			.document = document,
			.photo = media ? media->photo() : nullptr,
			.filename = (document
				? AyuSync::documentFileName(document)
				: QString()),
			.mediaType = ResolveMediaType(document),
			.duration = document ? document->duration() : 0,
			.sticker = (document && document->sticker()),
			.ayuForwardNeeded = isAyuForwardNeeded(item),
			.downloadable = mediaDownloadable(media),
			.richPage = (item->richPage() != nullptr),
			.invertMedia = item->invertMedia(),
		});
	}
	return result;
}

Ui::PreparedList prepareMedia(
		const std::vector<ForwardItem> &items,
		int &i,
		std::vector<const ForwardItem*> &groupMedia,
		const AyuSync::LoadedPaths &loadedPaths) {
	auto list = Ui::PreparedList();
	const auto append = [&](const ForwardItem &item)
	{
		// not finished files are not in the list
		const auto j = loadedPaths.find(item.id);
		if (j == loadedPaths.end()) {
			return;
		}
		auto prepared = Ui::PreparedFile(j->second);
		if (item.document) {
			prepared.displayName = item.filename;
		}
		Storage::PrepareDetails(prepared, st::sendMediaPreviewSize, PhotoSideLimit());
		groupMedia.emplace_back(&item);
		list.files.emplace_back(std::move(prepared));
	};

	const auto &startItem = items[i];
	const auto groupId = startItem.groupId;

	append(startItem);

	if (!groupId.value) {
		return list;
	}

	for (auto k = i + 1; k < items.size(); ++k) {
		const auto &nextItem = items[k];
		if (nextItem.groupId != groupId) {
			break;
		}
		if (nextItem.document || nextItem.photo) {
			append(nextItem);
			i = k;
		}
	}
	return list;
}

void sendMedia(
	const base::weak_ptr<Main::Session> &session,
	const std::shared_ptr<Ui::PreparedBundle> &bundle,
	const ForwardItem &item,
	Api::MessageToSend &&message,
	bool sendImagesAsPhotos,
	const Fn<bool()> &cancelled) {
	if (item.sticker) {
		AyuSync::sendStickerSync(
			session,
			std::move(message),
			item.document,
			cancelled);
		return;
	}

	auto mediaType = item.mediaType;
	if (mediaType == SendMediaType::Round || mediaType == SendMediaType::Audio) {
		const auto path = bundle->groups.front().list.files.front().path;

		auto file = QFile(path);
		auto failed = false;
		if (!file.open(QIODevice::ReadOnly)) {
			LOG(("failed to open file for forward with reason: %1").arg(file.errorString()));
			failed = true;
		}
		auto data = file.readAll();

		if (!failed && data.size()) {
			file.close();
			AyuSync::sendVoiceSync(
				session,
				data,
				item.duration,
				mediaType == SendMediaType::Round,
				std::move(message),
				cancelled);
			return;
		}
		// at least try to send it as squared-video
	}

	// workaround for media albums consisting of video and photos
	if (sendImagesAsPhotos) {
		mediaType = SendMediaType::Photo;
	}

	for (auto &group : bundle->groups) {
		AyuSync::sendDocumentSync(
			session,
			group,
			mediaType,
			message.action,
			cancelled);
	}
}

void forwardMessagesInner(
		const base::weak_ptr<Main::Session> &session,
		const Api::SendAction &action,
		bool forwardState,
		const std::vector<ForwardItem> &items,
		Data::ForwardOptions options) {
	const auto dropCaptions
		= (options == Data::ForwardOptions::NoNamesAndCaptions);

	auto peerId = PeerId();
	auto slowmode = false;
	auto state = std::shared_ptr<ForwardState>();
	const auto alive = AyuSync::withSession(session, [&](
			not_null<Main::Session*>) {
		const auto peer = action.history->peer;
		peerId = peer->id;
		slowmode = peer->slowmodeApplied();
		auto &current = forwardStates[peerId];
		if (!forwardState || !current) {
			current = std::make_shared<ForwardState>(1);
		}
		state = current;
	});
	if (!alive) {
		return;
	}
	const auto cancelled = Fn<bool()>([=] {
		return state->stopRequested.load() || session.empty();
	});

	auto toBeDownloaded = std::vector<AyuSync::MediaToLoad>();
	for (const auto &item : items) {
		if (item.downloadable) {
			toBeDownloaded.push_back({
				.origin = item.id,
				.document = item.document,
				.photo = item.photo,
			});
		}
	}
	state->totalMessages = items.size();
	auto loadedPaths = AyuSync::LoadedPaths();
	if (!toBeDownloaded.empty()) {
		state->updateBottomBar(session, peerId, ForwardState::State::Downloading);
		loadedPaths = AyuSync::loadMedia(
			session,
			toBeDownloaded,
			cancelled);
	}
	if (cancelled()) {
		state->updateBottomBar(session, peerId, ForwardState::State::Finished);
		return;
	}

	state->sentMessages = 0;
	state->updateBottomBar(session, peerId, ForwardState::State::Sending);

	for (auto i = 0; i < items.size(); ++i) {
		const auto &item = items[i];

		if (cancelled()) {
			state->updateBottomBar(session, peerId, ForwardState::State::Finished);
			return;
		}
		const auto updateProgress = gsl::finally([&] {
			if (cancelled()) {
				return;
			}
			state->sentMessages = i + 1;
			state->updateBottomBar(
				session,
				peerId,
				ForwardState::State::Sending);
		});

		if (item.richPage) {
			state->updateBottomBar(session, peerId, ForwardState::State::Downloading);

			const auto sent = forwardRichMessage(
				session,
				item.id,
				action,
				cancelled);

			if (cancelled()) {
				state->updateBottomBar(session, peerId, ForwardState::State::Finished);
				return;
			}

			state->updateBottomBar(session, peerId, ForwardState::State::Sending);

			if (sent) {
				continue;
			}
		}

		if (item.text.empty() && !item.downloadable) {
			continue;
		}

		auto message = Api::MessageToSend(action);
		message.action.options.invertCaption = item.invertMedia;
		message.action.options.suggest = {};
		message.action.options.effectId = 0;
		message.action.replaceMediaOf = 0;

		if (!dropCaptions || !item.downloadable) {
			message.textWithTags = item.text;
		}

		if (!item.downloadable) {
			AyuSync::sendMessageSync(session, std::move(message), cancelled);
			continue;
		}

		auto groupMedia = std::vector<const ForwardItem*>();
		auto preparedMedia = prepareMedia(
			items,
			i,
			groupMedia,
			loadedPaths);

		if (preparedMedia.files.empty()) {
			if (!message.textWithTags.empty()) {
				AyuSync::sendMessageSync(
					session,
					std::move(message),
					cancelled);
			}
			continue;
		}

		if (!dropCaptions) {
			for (auto j = 0; j != int(groupMedia.size()); ++j) {
				preparedMedia.files[j].caption = groupMedia[j]->text;
			}
			auto &caption = preparedMedia.files.front().caption;
			if (caption.empty()) {
				caption = message.textWithTags;
			}
		}

		auto way = Ui::SendFilesWay();
		way.setGroupFiles(true);
		way.setSendImagesAsPhotos(false);
		for (const auto &groupItem : groupMedia) {
			if (groupItem->photo) {
				way.setSendImagesAsPhotos(true);
				break;
			}
		}

		auto groups = Ui::DivideByGroups(
			std::move(preparedMedia),
			way,
			slowmode);

		auto bundle = Ui::PrepareFilesBundle(
			std::move(groups),
			way,
			false);
		sendMedia(
			session,
			bundle,
			*groupMedia.front(),
			std::move(message),
			way.sendImagesAsPhotos(),
			cancelled);
		// if there are grouped messages
		// "i" is incremented in prepareMedia
	}
	state->updateBottomBar(session, peerId, ForwardState::State::Finished);
}

void intelligentForwardInner(
		const base::weak_ptr<Main::Session> &session,
		const Api::SendAction &action,
		const std::vector<ForwardItem> &items,
		Data::ForwardOptions options) {
	auto chunks = std::vector<ForwardChunk>();
	for (const auto &item : items) {
		if (chunks.empty()
			|| chunks.back().isAyuForwardNeeded != item.ayuForwardNeeded) {
			chunks.push_back({ .isAyuForwardNeeded = item.ayuForwardNeeded });
		}
		chunks.back().items.push_back(item);
	}

	const auto state = std::make_shared<ForwardState>(chunks.size());
	auto peerId = PeerId();
	const auto alive = AyuSync::withSession(session, [&](
			not_null<Main::Session*>) {
		peerId = action.history->peer->id;
		forwardStates[peerId] = state;
	});
	if (!alive) {
		return;
	}
	const auto cancelled = Fn<bool()>([=] {
		return state->stopRequested.load() || session.empty();
	});

	for (const auto &chunk : chunks) {
		if (cancelled()) {
			break;
		}
		if (chunk.isAyuForwardNeeded) {
			forwardMessagesInner(
				session,
				action,
				true,
				chunk.items,
				options);
		} else {
			state->totalMessages = chunk.items.size();
			state->sentMessages = 0;
			state->updateBottomBar(session, peerId, ForwardState::State::Sending);

			auto ids = std::vector<FullMsgId>();
			ids.reserve(chunk.items.size());
			for (const auto &item : chunk.items) {
				ids.push_back(item.id);
			}
			AyuSync::forwardMessagesSync(
				session,
				ids,
				action,
				options,
				cancelled);

			state->sentMessages = state->totalMessages.load();

			state->updateBottomBar(session, peerId, ForwardState::State::Finished);
		}
		state->currentChunk++;
	}

	state->updateBottomBar(session, peerId, ForwardState::State::Finished);
}

} // namespace

void intelligentForward(
		not_null<Main::Session*> session,
		std::vector<Api::SendAction> actions,
		const Data::ResolvedForwardDraft &draft) {
	auto items = SnapshotItems(draft.items, actions);
	if (items.empty() || actions.empty()) {
		return;
	}
	for (const auto &action : actions) {
		action.history->setForwardDraft(
			action.replyTo.topicRootId,
			action.replyTo.monoforumPeerId,
			{});
	}
	const auto options = draft.options;
	const auto weak = base::make_weak(session);
	crl::async([=, items = std::move(items), actions = std::move(actions)] {
		for (const auto &action : actions) {
			intelligentForwardInner(weak, action, items, options);
		}
	});
}

void forwardMessages(
		not_null<Main::Session*> session,
		std::vector<Api::SendAction> actions,
		const Data::ResolvedForwardDraft &draft) {
	auto items = SnapshotItems(draft.items, actions);
	if (items.empty() || actions.empty()) {
		return;
	}
	for (const auto &action : actions) {
		action.history->setForwardDraft(
			action.replyTo.topicRootId,
			action.replyTo.monoforumPeerId,
			{});
	}
	const auto options = draft.options;
	const auto weak = base::make_weak(session);
	crl::async([=, items = std::move(items), actions = std::move(actions)] {
		for (const auto &action : actions) {
			forwardMessagesInner(weak, action, false, items, options);
		}
	});
}

} // namespace AyuForward
