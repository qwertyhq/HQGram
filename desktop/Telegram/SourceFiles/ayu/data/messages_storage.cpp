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
#include "main/main_session.h"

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

struct Attachment {
	QString source;
	QString name;
	QByteArray bytes;
};

Attachment Map(not_null<HistoryItem*> item, AyuMessageBase &message) {
	auto attachment = Attachment();
	const auto userId = SessionUserId(&item->history()->session());

	message.userId = userId;
	message.dialogId = getDialogIdFromPeer(item->history()->peer);
	message.groupedId = item->groupId().raw();
	message.peerId = item->history()->peer->id.value & PeerId::kChatTypeMask;
	message.fromId = item->from()->id.value & PeerId::kChatTypeMask;
	if (item->topic()) {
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
		if (const auto document = media->document()) {
			attachment.source = document->filepath();
			attachment.name = Ayu::Archive::Budget::FileName(
				document->id,
				document->filename(),
				false);
			if (attachment.source.isEmpty()) {
				if (const auto view = document->activeMediaView()) {
					attachment.bytes = view->bytes();
				}
			}
		} else if (const auto photo = media->photo()) {
			attachment.name = Ayu::Archive::Budget::FileName(photo->id, {}, true);
			if (const auto view = photo->activeMediaView()) {
				attachment.bytes = view->imageBytes(Data::PhotoSize::Large);
			}
		}
	}
	// message.hqThumbPath
	message.documentType = 0; // document type none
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
	Ayu::Archive::PreserveAttachment(
		message.userId,
		Ayu::Archive::LimitMiB(&item->history()->session()),
		attachment.source,
		attachment.name,
		attachment.bytes,
		[message](QString path) mutable {
			message.mediaPath = path.toStdString();
			if (!message.text.empty() || !message.mediaPath.empty()) {
				AyuDatabase::addEditedMessage(message);
			}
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

bool hasRevisions(not_null<HistoryItem*> item) {
	if (item->history()->peer->isSecretChat() || AyuLock::Closed(item->history()->peer)) {
		return false;
	}
	const auto userId = SessionUserId(&item->history()->session());
	const auto dialogId = getDialogIdFromPeer(item->history()->peer);
	const auto msgId = item->id.bare;

	return AyuDatabase::hasRevisions(userId, dialogId, msgId);
}

void removeEditedMessage(ID fakeId) {
	Ayu::Archive::QueueTask([=] { AyuDatabase::removeEditedMessage(fakeId); });
}

void addDeletedMessage(not_null<HistoryItem*> item) {
	if (!Ayu::Archive::ShouldSave(item->history()->peer)) {
		return;
	}
	auto message = DeletedMessage();
	const auto attachment = Map(item, message);
	Ayu::Archive::PreserveAttachment(
		message.userId,
		Ayu::Archive::LimitMiB(&item->history()->session()),
		attachment.source,
		attachment.name,
		attachment.bytes,
		[message](QString path) mutable {
			message.mediaPath = path.toStdString();
			if (!message.text.empty() || !message.mediaPath.empty()) {
				AyuDatabase::addDeletedMessage(message);
			}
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
