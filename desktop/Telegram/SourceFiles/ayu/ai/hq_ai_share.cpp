#include "ayu/ai/hq_ai_share.h"

#include "api/api_common.h"
#include "apiwrap.h"
#include "ayu/ai/hq_ai_messages.h"
#include "boxes/share_box.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "history/history_item_helpers.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "window/window_session_controller.h"

namespace HqAi {

void ShareAnswer(
		not_null<Window::SessionController*> controller,
		TextWithEntities text,
		bool saved) {
	if (text.empty()) {
		return;
	}
	const auto session = &controller->session();
	const auto self = session->data().history(session->user());
	const auto content = TextWithTags{
		text.text,
		TextUtilities::ConvertEntitiesToTextTags(text.entities),
	};
	const auto compose = [=](const TextWithTags &comment) {
		auto result = content;
		if (!comment.empty()) {
			result.text += u"\n\n"_q;
			const auto offset = result.text.size();
			result.text += comment.text;
			for (auto tag : comment.tags) {
				tag.offset += offset;
				result.tags.push_back(std::move(tag));
			}
		}
		return result;
	};
	const auto send = [=](
			not_null<Data::Thread*> thread,
			Api::SendOptions options,
			const TextWithTags &text) {
		if (!Allowed(thread->owningHistory())) {
			return;
		}
		options.skipComposerCleanup = true;
		options.skipAiRewrite = true;
		auto action = Api::SendAction(thread, options);
		action.clearDraft = false;
		auto message = Api::MessageToSend(action);
		message.textWithTags = text;
		session->api().sendMessage(std::move(message));
	};
	if (saved) {
		send(self, {}, content);
		controller->showToast(tr::lng_share_done(tr::now));
		return;
	}
	const auto box = std::make_shared<base::weak_qptr<Ui::BoxContent>>();
	const auto sending = std::make_shared<bool>();
	const auto count = [=](const TextWithTags &comment) {
		const auto text = compose(comment);
		return ComputeSendingMessagesCount(self, { .text = &text });
	};
	*box = controller->show(Box<ShareBox>(ShareBox::Descriptor{
		.session = session,
		.countMessagesCallback = count,
		.submitCallback = [=](
				std::vector<not_null<Data::Thread*>> &&threads,
				Fn<bool()> checkPaid,
				TextWithTags &&comment,
				Api::SendOptions options,
				Data::ForwardOptions) {
			if (*sending || threads.empty()) {
				return;
			}
			const auto text = compose(comment);
			const auto error = GetErrorForSending(threads, {
				.text = &text,
				.messagesCount = count(comment),
			});
			if (error.error) {
				if (const auto strong = *box) {
					strong->getDelegate()->show(MakeSendErrorBox(error, threads.size() > 1));
				}
				return;
			} else if (!checkPaid()) {
				return;
			}
			*sending = true;
			for (const auto thread : threads) {
				send(thread, options, text);
			}
			if (const auto strong = *box) {
				strong->closeBox();
			}
		},
		.filterCallback = [](not_null<Data::Thread*> thread) {
			if (!Allowed(thread->owningHistory())) {
				return false;
			}
			if (const auto user = thread->peer()->asUser()) {
				if (user->canSendIgnoreMoneyRestrictions()) {
					return true;
				}
			}
			return Data::CanSend(thread, ChatRestriction::SendOther);
		},
		.titleOverride = tr::lng_forward_choose(),
		.moneyRestrictionError = ShareMessageMoneyRestrictionError(),
	}), Ui::LayerOption::KeepOther);
}

} // namespace HqAi
