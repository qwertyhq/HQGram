// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#include "ayu/data/messages_storage.h"

#include "ayu/data/ayu_database.h"
#include "ayu/hq_lock.h"
#include "ayu/features/archive/hq_archive_policy.h"
#include "ayu/features/archive/hq_archive_budget.h"
#include "ayu/utils/ayu_mapper.h"
#include "ayu/utils/telegram_helpers.h"
#include "base/unixtime.h"
#include "data/data_document.h"
#include "data/data_document_media.h"
#include "data/data_forum_topic.h"
#include "data/data_media_types.h"
#include "data/data_photo.h"
#include "data/data_photo_media.h"
#include "data/data_session.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_components.h"
#include "history/history_item_edition.h"
#include "main/main_session.h"
#include "storage/cache/storage_cache_database.h"

namespace AyuMessages {
namespace {

template <typename DerivedMessage>
[[nodiscard]] std::vector<AyuMessageBase> ConvertToBase(
		const std::vector<DerivedMessage> &messages) {
	auto based = std::vector<AyuMessageBase>();
	based.reserve(messages.size());
	for (const auto &msg : messages) {
		based.push_back(static_cast<AyuMessageBase>(msg));
	}
	return based;
}

[[nodiscard]] ID SessionUserId(not_null<Main::Session*> session) {
	return ID(session->userId().bare & PeerId::kChatTypeMask);
}

using Ayu::Archive::Attachment;

Fn<QByteArray()> LocalBytes(
		not_null<HistoryItem*> item,
		const Storage::Cache::Key &key,
		QByteArray bytes,
		int64 size) {
	if (!bytes.isEmpty()) {
		return [bytes = std::move(bytes)] { return bytes; };
	} else if (!key) {
		return {};
	}
	const auto ready = std::make_shared<TimedCountDownLatch>(1);
	const auto result = std::make_shared<QByteArray>();
	const auto deadline = crl::now() + 5000;
	item->history()->owner().cache().get(key, [=](QByteArray &&value) {
		if (!value.startsWith("partial:") && (size <= 0 || value.size() == size)) {
			*result = std::move(value);
		}
		ready->countDown();
	});
	// Only the archive queue waits, keeping saves ordered with account clears.
	return [=] {
		return ready->await(std::chrono::milliseconds(deadline - crl::now()))
			? *result
			: QByteArray();
	};
}

Attachment Map(not_null<HistoryItem*> item, AyuMessageBase &message) {
	auto attachment = Attachment();
	const auto userId = SessionUserId(&item->history()->session());

	message.userId = userId;
	message.dialogId = getDialogIdFromPeer(item->history()->peer);
	message.groupedId = item->groupId().raw();
	message.peerId = item->history()->peer->id.value & PeerId::kChatTypeMask;
	message.fromId = item->from()->id.value & PeerId::kChatTypeMask;
	if (item->history()->isForum()) {
		message.topicId = item->topicRootId().bare;
	} else {
		message.topicId = 0;
	}
	message.messageId = item->id.bare;
	message.date = item->date();
	message.flags = AyuMapper::mapItemFlagsToMTPFlags(item);

	if (const auto edited = item->Get<HistoryMessageEdited>()) {
		message.editDate = edited->date;
	} else {
		message.editDate = base::unixtime::now();
	}

	message.views = item->viewsCount();
	message.fwdFlags = 0;
	message.fwdFromId = 0;
	// message.fwdName
	message.fwdDate = 0;
	// message.fwdPostAuthor
	if (const auto msgsigned = item->Get<HistoryMessageSigned>()) {
		message.postAuthor = msgsigned->author.toStdString();
	}
	message.replyFlags = 0;
	message.replyMessageId = 0;
	message.replyPeerId = 0;
	message.replyTopId = 0;
	message.replyForumTopic = false;
	// message.replySerialized
	// message.replyMarkupSerialized
	message.entityCreateDate = base::unixtime::now();

	auto serializedText = AyuMapper::serializeTextWithEntities(item);
	message.text = std::move(serializedText.first);
	message.textEntities = std::move(serializedText.second);

	message.mediaPath.clear();
	if (const auto media = item->media()) {
		if (const auto document = media->document()
			; document && !document->isSecretFile()) {
			message.documentType = int(document->isVideoFile() || document->isVideoMessage()
				? ArchiveMedia::Video
				: ArchiveMedia::File);
			attachment.source = document->filepath();
			attachment.name = Ayu::Archive::Budget::FileName(
				document->id,
				document->filename(),
				false);
			if (attachment.source.isEmpty() || document->saveToCache()) {
				const auto view = document->activeMediaView();
				attachment.read = LocalBytes(
					item,
					document->cacheKey(),
					view ? view->bytes() : QByteArray(),
					document->size);
			}
		} else if (const auto photo = media->photo()
			; photo && !photo->isSecret()) {
			attachment.name = Ayu::Archive::Budget::FileName(photo->id, {}, true);
			message.documentType = int(ArchiveMedia::Photo);
			const auto large = Data::PhotoSize::Large;
			const auto view = photo->activeMediaView();
			attachment.read = LocalBytes(
				item,
				photo->location(large).file().cacheKey(),
				view ? view->imageBytes(large) : QByteArray(),
				photo->imageByteSize(large));
		}
	}
	// message.hqThumbPath
	// message.documentSerialized
	// message.thumbsSerialized
	// message.documentAttributesSerialized
	// message.mimeType
	return attachment;
}

} // namespace

void addEditedMessage(not_null<HistoryItem*> item) {
	if (!Ayu::Archive::ShouldSave(item->history()->peer)) {
		return;
	}
	auto message = EditedMessage();
	const auto attachment = Map(item, message);
	Ayu::Archive::PreserveAttachments(
		message.userId,
		Ayu::Archive::LimitMiB(&item->history()->session()),
		{ attachment },
		[message](std::vector<std::string> paths) mutable {
			message.mediaPath = std::move(paths.front());
			return (!message.text.empty() || message.documentType)
				&& AyuDatabase::addEditedMessage(message);
		});
}

std::vector<AyuMessageBase> getEditedMessages(
		not_null<HistoryItem*> item,
		ID minId,
		ID maxId,
		int totalLimit) {
	if (item->history()->peer->isSecretChat() || AyuLock::Closed(item->history()->peer)) {
		return {};
	}
	const auto userId = SessionUserId(&item->history()->session());
	const auto dialogId = getDialogIdFromPeer(item->history()->peer);
	const auto msgId = item->id.bare;

	return ConvertToBase(AyuDatabase::getEditedMessages(
		userId,
		dialogId,
		msgId,
		minId,
		maxId,
		totalLimit));
}

bool attachmentChanged(
		not_null<HistoryItem*> item,
		const HistoryMessageEdition &edit) {
	const auto media = item->media();
	const auto next = edit.mtpMedia;
	if (!media || media->webpage()) {
		return next && (next->type() == mtpc_messageMediaPhoto
			|| next->type() == mtpc_messageMediaDocument);
	}
	if (const auto photo = media->photo()) {
		if (!next || next->type() != mtpc_messageMediaPhoto) {
			return true;
		}
		const auto data = next->c_messageMediaPhoto().vphoto();
		return !data || data->type() != mtpc_photo
			|| PhotoId(data->c_photo().vid().v) != photo->id;
	} else if (const auto document = media->document()) {
		if (!next || next->type() != mtpc_messageMediaDocument) {
			return true;
		}
		const auto data = next->c_messageMediaDocument().vdocument();
		return !data || data->type() != mtpc_document
			|| DocumentId(data->c_document().vid().v) != document->id;
	}
	return false;
}

void requestRevisions(not_null<HistoryItem*> item, Fn<void(bool)> done) {
	const auto peer = item->history()->peer;
	if (peer->isSecretChat() || AyuLock::Closed(peer)) {
		return;
	}
	const auto userId = SessionUserId(&peer->session());
	const auto dialogId = getDialogIdFromPeer(peer);
	const auto msgId = item->id.bare;
	Ayu::Archive::QueueTask([=] {
		const auto has = AyuDatabase::hasRevisions(userId, dialogId, msgId);
		crl::on_main([=] { done(has); });
	});
}

void removeEditedMessage(ID fakeId) {
	Ayu::Archive::QueueTask([=] { AyuDatabase::removeEditedMessage(fakeId); });
}

void addDeletedMessages(const std::vector<not_null<HistoryItem*>> &items) {
	if (items.empty() || !isMessageSavable(items.front())) {
		return;
	}
	const auto history = items.front()->history();
	const auto userId = SessionUserId(&history->session());
	const auto limit = Ayu::Archive::LimitMiB(&history->session());
	auto batch = std::vector<DeletedMessage>();
	auto files = std::vector<Attachment>();
	const auto flush = [&] {
		if (batch.empty()) {
			return;
		}
		Ayu::Archive::PreserveAttachments(
			userId,
			limit,
			std::move(files),
			[messages = std::move(batch)](std::vector<std::string> paths) mutable {
				for (auto i = size_t(0); i != messages.size(); ++i) {
					messages[i].mediaPath = std::move(paths[i]);
				}
				return AyuDatabase::addDeletedMessages(messages);
			});
		batch.clear();
		files.clear();
	};
	for (const auto item : items) {
		if (item->history() != history || !item->isRegular()
			|| item->isDeleted() || item->isService()) {
			continue;
		}
		auto message = DeletedMessage();
		auto attachment = Map(item, message);
		if (!message.text.empty() || message.documentType) {
			batch.push_back(std::move(message));
			files.push_back(std::move(attachment));
			if (batch.size() == 128) {
				flush();
			}
		}
	}
	flush();
}

void addDeletedMessage(not_null<HistoryItem*> item) {
	if (!Ayu::Archive::ShouldSave(item->history()->peer)) {
		return;
	}
	auto message = DeletedMessage();
	const auto attachment = Map(item, message);
	Ayu::Archive::PreserveAttachments(
		message.userId,
		Ayu::Archive::LimitMiB(&item->history()->session()),
		{ attachment },
		[message](std::vector<std::string> paths) mutable {
			message.mediaPath = std::move(paths.front());
			return (!message.text.empty() || message.documentType)
				&& AyuDatabase::addDeletedMessage(message);
		});
}

std::vector<AyuMessageBase> getDeletedMessages(
		not_null<PeerData*> peer,
		ID topicId,
		ID minId,
		ID maxId,
		int totalLimit,
		const QString &searchQuery) {
	if (peer->isSecretChat() || AyuLock::Closed(peer)) {
		return {};
	}
	const auto userId = SessionUserId(&peer->session());
	return ConvertToBase(AyuDatabase::getDeletedMessages(
		userId,
		getDialogIdFromPeer(peer),
		topicId,
		minId,
		maxId,
		totalLimit,
		searchQuery.toStdString()));
}

bool hasDeletedMessages(not_null<PeerData*> peer, ID topicId) {
	if (peer->isSecretChat() || AyuLock::Closed(peer)) {
		return false;
	}
	const auto userId = SessionUserId(&peer->session());
	return AyuDatabase::hasDeletedMessages(userId, getDialogIdFromPeer(peer), topicId);
}

void removeDeletedMessage(not_null<HistoryItem*> item) {
	removeDeletedMessage(item->history()->peer, item->id.bare);
}

void removeDeletedMessage(not_null<PeerData*> peer, ID messageId) {
	const auto userId = SessionUserId(&peer->session());
	const auto dialogId = getDialogIdFromPeer(peer);
	Ayu::Archive::QueueTask([=] {
		AyuDatabase::removeDeletedMessage(userId, dialogId, messageId);
	});
}

void clearDeletedMessages(not_null<PeerData*> peer, ID topicId) {
	const auto userId = SessionUserId(&peer->session());
	const auto dialogId = getDialogIdFromPeer(peer);
	Ayu::Archive::QueueTask([=] {
		AyuDatabase::clearDeletedMessages(userId, dialogId, topicId);
	});
}

} // namespace AyuMessages
