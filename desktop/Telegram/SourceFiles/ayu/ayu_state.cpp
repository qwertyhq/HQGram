// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#include "ayu/ayu_state.h"

#include "main/main_session.h"

#include <unordered_map>
#include <unordered_set>

namespace AyuState {
namespace {

using HiddenMessages = std::unordered_map<
	PeerId,
	std::unordered_set<MsgId>>;

// Message ids in private chats and groups are different for each account.
std::unordered_map<uint64, HiddenMessages> hiddenMessages;

} // namespace

void hide(not_null<HistoryItem*> item) {
	const auto peerId = item->history()->peer->id;
	if (!peerIsSecretChat(peerId)) {
		const auto accountId = item->history()->session().uniqueId();
		hiddenMessages[accountId][peerId].insert(item->id);
	}
}

bool isHidden(not_null<HistoryItem*> item) {
	if (hiddenMessages.empty()) {
		return false;
	}
	const auto account = hiddenMessages.find(
		item->history()->session().uniqueId());
	if (account == hiddenMessages.end()) {
		return false;
	}
	const auto it = account->second.find(item->history()->peer->id);
	return (it != account->second.end()) && it->second.contains(item->id);
}

} // namespace AyuState
