#include "ayu/ai/hq_ai_action.h"
#include "ayu/ai/hq_ai_digest.h"

namespace HqAi {

void SubmitAction(Main::Session *session, ActionCard card, ActionDone done) {
	for (const auto history : card.chats) {
		if (!Allowed(history)) {
			done({ false, {}, "unavailable chat" });
			return;
		}
	}
	if (card.name == "organize_chats") {
		SubmitOrganize(session, std::move(card), std::move(done));
	} else if (card.name == "forward_messages" || card.name == "delete_messages"
		|| card.name == "message_action" || card.name == "edit_message") {
		SubmitMessages(session, std::move(card), std::move(done));
	} else if (card.name == "send_message" || card.name == "remind") {
		SubmitSend(session, std::move(card), std::move(done));
	} else if (card.name == "remove_chats") {
		SubmitRemove(session, std::move(card), std::move(done));
	} else if (card.name == "change_setting") {
		SubmitSetting(session, std::move(card), std::move(done));
	} else if (card.name == "open_screen") {
		SubmitScreen(session, std::move(card), std::move(done));
	} else if (card.name == "manage_digest") {
		SubmitDigest(session, std::move(card), std::move(done));
	} else if (card.name == "manage_folder" || card.name == "arrange_folders") {
		SubmitFolder(session, std::move(card), std::move(done));
	} else if (card.name == "create_poll" || card.name == "create_group") {
		SubmitCreate(session, std::move(card), std::move(done));
	} else if (card.name == "cancel_scheduled") {
		SubmitScheduled(session, std::move(card), std::move(done));
	} else if (card.name == "open_chat" || card.name == "save_draft") {
		SubmitLocal(session, std::move(card), std::move(done));
	} else {
		done({ false, {}, "unsupported action" });
	}
}

} // namespace HqAi
