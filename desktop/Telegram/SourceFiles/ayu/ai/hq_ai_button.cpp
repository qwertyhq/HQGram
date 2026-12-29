#include "ayu/ai/hq_ai_button.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_answer.h"
#include "ayu/ai/hq_ai_boxes.h"
#include "ayu/ai/hq_ai_chat.h"
#include "ayu/ai/hq_ai_commands.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_messages.h"
#include "ayu/ai/hq_ai_photo.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/hq_lock.h"
#include "base/invoke_queued.h"
#include "base/weak_ptr.h"
#include "crl/crl_on_main.h"
#include "data/data_chat_participant_status.h"
#include "data/data_drafts.h"
#include "data/data_forum_topic.h"
#include "data/data_session.h"
#include "data/data_thread.h"
#include "history/history.h"
#include "history/history_item.h"
#include "main/main_session.h"
#include "storage/storage_account.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/fields/input_field.h"
#include "window/window_session_controller.h"

#include "styles/style_menu_icons.h"
#include "styles/style_boxes.h"
#include "styles/style_settings.h"
#include "styles/style_widgets.h"

namespace HqAi {
namespace {

struct ComposeField {
	base::weak_ptr<Window::SessionController> controller;
	QPointer<Ui::InputField> field;
	std::function<History*()> history;
	std::function<std::int64_t()> rootId;
	std::function<void(HistoryItem*)> reply;
};

std::vector<ComposeField> &Fields() {
	static auto result = std::vector<ComposeField>();
	return result;
}

std::optional<ComposeField> VisibleField(
		Window::SessionController *controller,
		History *history) {
	for (const auto &entry : Fields()) {
		if (entry.controller.get() == controller
			&& entry.field
			&& entry.field->isVisible()
			&& entry.field->isEnabled()
			&& entry.history() == history) {
			return entry;
		}
	}
	return std::nullopt;
}

std::optional<ComposeField> FindField(
		Window::SessionController *controller,
		History *history,
		MsgId rootId,
		FullMsgId target) {
	const auto entry = VisibleField(controller, history);
	const auto shown = entry ? MsgId(entry->rootId()) : MsgId();
	// A forum shown as one chat sends a reply to the topic of its target.
	return (entry && (shown == rootId || (!shown && target)))
		? entry
		: std::nullopt;
}

Data::Thread *ReplyThread(History *history, MsgId rootId) {
	const auto topic = rootId
		? history->peer->forumTopicFor(rootId)
		: nullptr;
	return topic ? static_cast<Data::Thread*>(topic) : history;
}

bool HasDraft(
		Window::SessionController *controller,
		History *history,
		MsgId rootId,
		FullMsgId target) {
	if (const auto entry = FindField(controller, history, rootId, target)) {
		return !entry->field->getLastText().isEmpty();
	}
	history->session().local().readDraftsWithCursors(history);
	const auto thread = ReplyThread(history, rootId);
	const auto draft = history->localDraft(
		thread->topicRootId(),
		thread->monoforumPeerId());
	return draft && (!draft->textWithTags.text.isEmpty() || draft->hasRichMessage());
}

void InsertReply(
		Window::SessionController *controller,
		History *history,
		MsgId rootId,
		FullMsgId target,
		QString text) {
	if (!controller || !Enabled() || !Allowed(history) || text.isEmpty()) {
		return;
	}
	const auto item = target ? history->owner().message(target) : nullptr;
	const auto thread = ReplyThread(history, rootId);
	if ((target && (!item || !Allowed(item))) || !Data::CanSendTexts(thread)) {
		return;
	}
	if (const auto entry = FindField(controller, history, rootId, target)) {
		entry->reply(item);
		entry->field->setTextWithTags({ text, {} });
		entry->field->setFocus();
		return;
	}
	const auto reply = FullReplyTo{
		.messageId = target,
		.topicRootId = thread->topicRootId(),
		.monoforumPeerId = thread->monoforumPeerId(),
	};
	history->setLocalDraft(std::make_unique<Data::Draft>(
		TextWithTags{ text, {} },
		reply,
		SuggestOptions(),
		MessageCursor{ int(text.size()), int(text.size()), Ui::kQFixedMax },
		Data::WebPageDraft()));
	auto params = Window::SectionShow();
	params.reapplyLocalDraft = true;
	controller->showThread(thread, ShowAtTheEndMsgId, params);
}

} // namespace

void RegisterCompose(
		Window::SessionController *controller,
		Ui::InputField *field,
		std::function<History*()> history,
		std::function<std::int64_t()> rootId,
		std::function<void(HistoryItem*)> reply) {
	Fields().push_back({
		base::make_weak(controller),
		field,
		std::move(history),
		std::move(rootId),
		std::move(reply),
	});
	QObject::connect(field, &QObject::destroyed, [] {
		auto &fields = Fields();
		fields.erase(std::remove_if(fields.begin(), fields.end(), [](const auto &entry) {
			return !entry.field || !entry.controller;
		}), fields.end());
	});
}

void ShowReplyForChat(
		Window::SessionController *controller,
		History *history,
		std::int64_t rootId,
		HistoryItem *target) {
	if (!controller || !Enabled() || !Allowed(history)
		|| (target && !Allowed(target))) {
		return;
	}
	const auto id = target ? target->fullId() : FullMsgId();
	if (target && !rootId) {
		const auto shown = VisibleField(controller, history);
		rootId = target->topic()
			? target->topicRootId().bare
			: shown
			? shown->rootId()
			: 0;
	}
	if (history->peer->isBroadcast()
		|| !Data::CanSendTexts(ReplyThread(history, rootId))) {
		return;
	}
	const auto guarded = base::make_weak(controller);
	ShowReply(controller, history, rootId, id, [=](QString text) {
		if (guarded) {
			InsertReply(guarded.get(), history, rootId, id, std::move(text));
		}
	}, [=] {
		return guarded && HasDraft(guarded.get(), history, rootId, id);
	});
}

namespace {

bool CanReply(History *history, MsgId rootId) {
	return !history->peer->isBroadcast()
		&& Data::CanSendTexts(ReplyThread(history, rootId));
}

void ShowActions(
		Window::SessionController *controller,
		History *history,
		MsgId rootId,
		FullMsgId target) {
	if (!controller || !Enabled() || !Allowed(history)) {
		return;
	}
	controller->show(Box<Ui::GenericBox>([=](
			not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("AI assistant", "ИИ-помощник")));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		const auto add = [&](QString title, const style::icon &icon, Fn<void()> callback) {
			AddLine(rows, title, &icon, [=] {
				const auto run = callback;
				box->closeBox();
				run();
			});
		};
		const auto current = [=] {
			return history->owner().message(target);
		};
		const auto item = target ? current() : nullptr;
		const auto text = item && !item->originalText().text.trimmed().isEmpty();
		if (!target) {
			add(Text("Ask in your own words", "Спросить своими словами"), st::menuIconAiPrompt,
				crl::guard(controller, [=] { ShowChat(controller, history); }));
			add(Title(Action::Summary), st::menuIconArticle, crl::guard(controller, [=] {
				ShowSummary(controller, history, rootId);
			}));
			add(Title(Action::Tasks), st::menuIconCreateTodoList, crl::guard(controller, [=] {
				ShowTasks(controller, history, rootId);
			}));
			add(Title(Action::Question), st::menuIconSearch, crl::guard(controller, [=] {
				ShowQuestion(controller, history, rootId);
			}));
		} else if (text || IsPhoto(item)) {
			add(Title(Action::Explain), st::menuIconInfo, crl::guard(controller, [=] {
				if (const auto entry = current()) {
					ShowExplain(controller, entry);
				}
			}));
		}
		if (CanReply(history, rootId)) {
			add(Title(Action::Reply), st::menuIconReply, crl::guard(controller, [=] {
				const auto entry = target ? current() : nullptr;
				if (!target || entry) {
					ShowReplyForChat(controller, history, rootId.bare, entry);
				}
			}));
		}
		if (text) {
			add(Title(Action::Scam), st::menuIconAntispam, crl::guard(controller, [=] {
				if (const auto entry = current()) {
					ShowScam(controller, entry, rootId);
				}
			}));
		}
		for (const auto &command : Commands()) {
			if (command.message == bool(target) && (!target || text)) {
				add(command.title, st::menuIconBotCommands, crl::guard(controller, [=] {
					ShowCommand(controller, history, rootId, command, target);
				}));
			}
		}
		box->addButton(rpl::single(Text("Close", "Закрыть")), [=] {
			box->closeBox();
		});
		AyuLock::Changes(&controller->session()) | rpl::on_next([=] {
			if (!Allowed(history)) {
				box->closeBox();
			}
		}, box->lifetime());
		Changes() | rpl::on_next([=] {
			if (!Enabled() || SigningIn()) {
				box->closeBox();
			}
		}, box->lifetime());
	}));
}

} // namespace

bool HasMessageActions(not_null<HistoryItem*> item) {
	return IsPhoto(item) || !item->originalText().text.trimmed().isEmpty()
		|| CanReply(item->history(), item->topicRootId());
}

void ShowMessageMenu(
		not_null<Window::SessionController*> controller,
		not_null<HistoryItem*> item) {
	if (Allowed(item) && HasMessageActions(item)) {
		const auto history = item->history();
		const auto shown = VisibleField(controller, history);
		const auto root = item->topic() || !shown
			? item->topicRootId()
			: MsgId(shown->rootId());
		ShowActions(controller, history, root, item->fullId());
	}
}

void ShowMenu(
		Window::SessionController *controller,
		History *history,
		std::int64_t rootId) {
	ShowActions(controller, history, MsgId(rootId), {});
}

} // namespace HqAi
