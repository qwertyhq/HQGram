#pragma once

#include "ayu/features/archive/hq_archive_search.h"
#include "ayu/hq_lock.h"
#include "ayu/hq_locked_export_policy.h"
#include "data/data_peer_id.h"

namespace AyuLock {

[[nodiscard]] inline ExportSnapshot Snapshot(
		not_null<Main::Session*> session) {
	auto result = ExportSnapshot();
	result.failed = Failed(session);
	for (const auto peerId : ClosedIds(session)) {
		result.ids.insert(peerId.value);
	}
	return result;
}

[[nodiscard]] inline Ayu::Archive::Visibility ArchiveVisibility(
		not_null<Main::Session*> session) {
	auto result = Ayu::Archive::Visibility();
	result.failed = Failed(session);
	for (const auto peerId : ClosedIds(session)) {
		if (peerIsSecretChat(peerId)) {
			continue;
		}
		const auto bare = ID(peerId.value & PeerId::kChatTypeMask);
		result.dialogs.insert(peerId.is<UserId>() ? bare : -bare);
	}
	return result;
}

[[nodiscard]] inline bool ArchiveClosed(
		not_null<Main::Session*> session,
		ID dialogId) {
	return ArchiveVisibility(session).closed(dialogId);
}

} // namespace AyuLock
