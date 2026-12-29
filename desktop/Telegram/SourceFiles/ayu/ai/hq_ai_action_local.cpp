#include "ayu/ai/hq_ai_action.h"

#include "ayu/ai/hq_ai_tools.h"
#include "ayu/ai/hq_ai_text.h"
#include "data/data_changes.h"
#include "data/data_chat_participant_status.h"
#include "data/data_drafts.h"
#include "data/data_session.h"
#include "history/history.h"
#include "history/history_item.h"
#include "main/main_session.h"
#include "storage/storage_account.h"

namespace HqAi {

QString PrepareLocal(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	const auto history = labels.history(card.args["chat"].toString());
	if (card.args.size() != 2 || !Allowed(history) || &history->session() != session) {
		return u"unknown chat"_q;
	}
	card.chats = { history };
	card.detail = ChatTitle(history, Ayu::UseRussian());
	card.snapshot["title"] = card.detail;
	if (card.name == u"open_chat"_q) {
		card.title = Text("Open chat", "Открыть чат");
		const auto number = card.args["message"];
		if (!number.isNull()) {
			const auto id = labels.message(history, number.toInt());
			const auto item = id ? session->data().message(history->peer, MsgId(id)) : nullptr;
			if (!item || !Allowed(item)) {
				return u"unknown message"_q;
			}
			card.snapshot["message"] = QString::number(id);
			card.lines.push_back(item->originalText().text);
			card.snapshot["original"] = card.lines.front();
		}
		return {};
	}
	card.text = ToolMessageText(card.args["text"].toString());
	if (card.name != u"save_draft"_q || card.text.isEmpty() || card.text.size() > 4096
		|| history->asForum() || history->peer->monoforum() || !Data::CanSendTexts(history)) {
		return u"cannot save draft"_q;
	}
	session->local().readDraftsWithCursors(history);
	const auto previous = history->localDraft({}, {});
	if (history->localEditDraft({}, {}) || (previous && previous->hasRichMessage())) {
		return u"finish editing first"_q;
	}
	card.title = Text("Save draft", "Сохранить черновик");
	if (!Data::DraftIsNull(previous)) {
		const auto text = previous->textWithTags.text;
		card.lines.push_back(text.isEmpty() ? Text("Reply", "Ответ") : text);
		card.snapshot["draft"] = text;
		card.snapshot["date"] = previous->date;
		card.snapshot["reply"] = QString::number(previous->reply.messageId.msg.bare);
	}
	return {};
}

void SubmitLocal(Main::Session *session, ActionCard card, ActionDone done) {
	if (card.name == u"open_chat"_q) {
		done({ true, Text("Opened", "Открыто") });
		return;
	}
	const auto history = card.chats.front();
	const auto previous = history->localDraft({}, {});
	const auto size = int(card.text.size());
	history->setLocalDraft(std::make_unique<Data::Draft>(
		TextWithTags{ card.text },
		previous ? previous->reply : FullReplyTo(),
		previous ? previous->suggest : SuggestOptions(),
		MessageCursor{ size, size, Ui::kQFixedMax },
		Data::WebPageDraft()));
	session->local().writeDrafts(history);
	session->changes().entryUpdated(history, Data::EntryUpdate::Flag::LocalDraftSet);
	done({ true, Text("Draft saved", "Черновик сохранён") });
}

} // namespace HqAi
