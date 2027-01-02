// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#pragma once

#include "ayu/data/entities.h"

struct HistoryMessageEdition;

namespace AyuMessages {

void addEditedMessage(not_null<HistoryItem*> item);
[[nodiscard]] std::vector<AyuMessageBase> getEditedMessages(
	not_null<HistoryItem*> item,
	ID minId,
	ID maxId,
	int totalLimit);
void requestRevisions(not_null<HistoryItem*> item, Fn<void(bool)> done);
[[nodiscard]] bool attachmentChanged(
	not_null<HistoryItem*> item,
	const HistoryMessageEdition &edit);
void removeEditedMessage(ID fakeId);

void addDeletedMessages(const std::vector<not_null<HistoryItem*>> &items);
void addDeletedMessage(not_null<HistoryItem*> item);
[[nodiscard]] std::vector<AyuMessageBase> getDeletedMessages(
	not_null<PeerData*> peer,
	ID topicId,
	ID minId,
	ID maxId,
	int totalLimit,
	const QString &searchQuery = QString());
[[nodiscard]] bool hasDeletedMessages(not_null<PeerData*> peer, ID topicId);
void removeDeletedMessage(not_null<HistoryItem*> item);
void removeDeletedMessage(not_null<PeerData*> peer, ID messageId);
void clearDeletedMessages(not_null<PeerData*> peer, ID topicId);

} // namespace AyuMessages
