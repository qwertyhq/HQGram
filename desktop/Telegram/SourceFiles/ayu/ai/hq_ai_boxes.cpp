#include "ayu/ai/hq_ai_boxes.h"

#include "apiwrap.h"
#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_answer.h"
#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_commands.h"
#include "ayu/ai/hq_ai_document.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_messages.h"
#include "ayu/ai/hq_ai_photo.h"
#include "ayu/ai/hq_ai_reminder.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_endpoints.h"
#include "ayu/hq_lang.h"
#include "ayu/hq_lock.h"
#include "base/invoke_queued.h"
#include "crl/crl_on_main.h"
#include "data/data_changes.h"
#include "data/data_media_types.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "history/history_item.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "ui/boxes/confirm_box.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/popup_menu.h"
#include "ui/effects/ripple_animation.h"
#include "ui/painter.h"
#include "window/window_session_controller.h"

#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_menu_icons.h"
#include "styles/style_settings.h"

#include <algorithm>

#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QPointer>
#include <QtGui/QDesktopServices>

namespace HqAi {
namespace {

struct BoxState {
	std::unique_ptr<MessageLoader> loader;
	QPointer<QObject> request;
	MessageSelection selection;
	Ui::VerticalLayout *content = nullptr;
	Fn<void(QString)> notice;
	Fn<void(QString)> status;
	Document *answer = nullptr;
	std::vector<int> references;
	Ui::InputField *intent = nullptr;
	Ui::Checkbox *remember = nullptr;
	QString result;
	QString draft;
	QString refinement;
	Fn<void(QString)> insertReply;
	Fn<bool()> hasDraft;
	FullMsgId target;
	MsgId rootId;
	Action action = Action::Summary;
	Command command;
	bool changed = false;
	QJsonArray previous;
	QString question;
	QString visible;
	QByteArray photo;
	std::function<void()> cancelPhoto;
	PhotoData *sourcePhoto = nullptr;
	bool closed = false;
	bool busy = false;
	bool approved = false;
	bool remembered = false;
};

// A prepared reply: the whole card puts it into the message field.
class ReplyCard final : public Ui::RippleButton {
public:
	ReplyCard(
		QWidget *parent,
		const QString &text,
		std::vector<std::pair<QString, Fn<void()>>> tones)
	: RippleButton(parent, st::hqAiReplyCard)
	, _text(text)
	, _label(this, text, st::hqAiText) {
		setObjectName(u"assistant-reply"_q);
		_label.setAttribute(Qt::WA_TransparentForMouseEvents);
		_label.show();
		for (auto &[title, callback] : tones) {
			const auto tone = Ui::CreateChild<Ui::RoundButton>(
				this,
				rpl::single(title),
				st::hqAiReplyTone);
			tone->setTextTransform(Ui::RoundButtonTextTransform::NoTransform);
			tone->setClickedCallback(std::move(callback));
			tone->show();
			_tones.push_back(tone);
		}
	}

	QString accessibilityName() override {
		return _text;
	}

private:
	int resizeGetHeight(int width) override {
		const auto &padding = st::hqAiReplyPadding;
		const auto right = width - padding.right();
		_label.resizeToWidth(std::max(right - padding.left(), 1));
		_label.moveToLeft(padding.left(), padding.top(), width);
		auto left = padding.left();
		auto top = padding.top() + _label.height() + st::hqAiReplyToneTop;
		for (const auto tone : _tones) {
			if (left > padding.left() && left + tone->width() > right) {
				left = padding.left();
				top += tone->height() + st::hqAiReplyToneSkip;
			}
			tone->moveToLeft(left, top, width);
			left += tone->width() + st::hqAiReplyToneSkip;
		}
		return top + st::hqAiReplyTone.height + padding.bottom();
	}

	void paintEvent(QPaintEvent *e) override {
		auto p = QPainter(this);
		{
			auto hq = PainterHighQualityEnabler(p);
			p.setPen(Qt::NoPen);
			p.setBrush(st::windowBgOver);
			p.drawRoundedRect(
				rect(),
				st::hqAiReplyRadius,
				st::hqAiReplyRadius);
		}
		paintRipple(p, 0, 0);
	}

	QImage prepareRippleMask() const override {
		return Ui::RippleAnimation::RoundRectMask(
			size(),
			st::hqAiReplyRadius);
	}

	const QString _text;
	Ui::FlatLabel _label;
	std::vector<not_null<Ui::RoundButton*>> _tones;

};

enum class Buttons {
	Close,
	Send,
	Finished,
	Limit,
};

void OpenUsage() {
	QDesktopServices::openUrl(
		QUrl(u"https://chatgpt.com/settings/usage"_q));
}

void RefreshButtons(
	not_null<Ui::GenericBox*> box,
	not_null<Window::SessionController*> controller,
	not_null<History*> history,
	not_null<BoxState*> state,
	Buttons buttons);

void Cancel(not_null<BoxState*> state) {
	state->loader->cancel();
	if (const auto cancel = std::exchange(state->cancelPhoto, {})) {
		cancel();
	}
	if (state->request) {
		delete state->request.data();
	}
	state->busy = false;
}

void GenerateAnswer(
	not_null<Ui::GenericBox*> box,
	not_null<Window::SessionController*> controller,
	not_null<History*> history,
	not_null<BoxState*> state);

void InsertReply(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		QString text) {
	if (!state->insertReply) {
		return;
	}
	const auto insert = crl::guard(box, [=] {
		// Opening the chat destroys this box together with its state.
		const auto callback = state->insertReply;
		const auto reply = text;
		box->closeBox();
		callback(reply);
	});
	if (state->hasDraft && state->hasDraft()) {
		controller->show(Ui::MakeConfirmBox({
			.text = Text("Replace the text in the message field?",
				"Заменить текст в поле сообщения?"),
			.confirmed = insert,
			.confirmText = Text("Replace", "Заменить"),
			.cancelText = Text("Cancel", "Отмена"),
		}));
	} else {
		insert();
	}
}

void RenderReplyOptions(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		not_null<BoxState*> state) {
	const auto options = ReplyOptions(state->result);
	if (options.empty()) {
		state->status(Text(
			"Could not prepare three replies. Try again.",
			"Не удалось подготовить три ответа. Попробуйте ещё раз."));
		return;
	}
	state->answer = nullptr;
	state->content->clear();
	AddHeader(state->content, Text("Choose a reply", "Выберите ответ"));
	for (const auto &option : options) {
		auto tones = std::vector<std::pair<QString, Fn<void()>>>();
		for (const auto &[title, instruction] : std::array{
			std::pair(Text("Shorter", "Короче"),
				Text("Make the selected draft shorter.",
					"Сделай выбранный вариант короче.")),
			std::pair(Text("Warmer", "Теплее"),
				Text("Make the selected draft warmer.",
					"Сделай выбранный вариант теплее.")),
			std::pair(Text("More formal", "Официальнее"),
				Text("Make the selected draft more formal.",
					"Сделай выбранный вариант официальнее.")),
		}) {
			const auto refine = [=, draft = option, change = instruction] {
				if (!state->busy) {
					state->draft = draft;
					state->refinement = change;
					GenerateAnswer(box, controller, history, state);
				}
			};
			// The answer clears the cards, they must not die in the click.
			tones.emplace_back(title, [=] {
				InvokeQueued(state->content, refine);
			});
		}
		AddWide(
			state->content,
			object_ptr<ReplyCard>(state->content, option, std::move(tones)),
			st::hqAiReplyMargin
		)->setClickedCallback([=] {
			InvokeQueued(state->content, [=] {
				InsertReply(box, controller, state, option);
			});
		});
	}
}

// The answer looks the same as in the chat with the assistant.
void RenderAnswer(not_null<BoxState*> state) {
	if (state->action == Action::Reply) {
		// The replies are shown as cards when all of them are ready.
		return;
	}
	auto raw = (state->action == Action::Tasks)
		? TaskText(state->result)
		: state->result.trimmed();
	if (state->action == Action::Scam && !raw.startsWith('#')) {
		raw = u"### "_q + raw.remove(u"**"_q);
	}
	auto answer = PrepareAnswer(raw, state->selection);
	state->visible = answer.text;
	state->references = std::move(answer.references);
	if (!state->visible.isEmpty()) {
		state->status(QString());
	}
	state->answer->setData({
		.text = state->visible,
		.messageCount = int(state->references.size()),
		.streaming = state->busy,
	});
	state->answer->setVisible(!state->visible.isEmpty());
}

void AddAnswer(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		not_null<BoxState*> state) {
	const auto answer = AddWide(
		state->content,
		object_ptr<Document>(state->content),
		st::hqAiAnswerPadding).get();
	state->answer = answer;
	answer->hide();
	answer->setLinkCallback(crl::guard(box, [=](QString url) {
		const auto index = url.startsWith(u"hq-ai-message:"_q)
			? url.section(':', 1).toInt()
			: 0;
		if (index <= 0 || index > int(state->references.size())) {
			return;
		}
		const auto number = state->references[index - 1];
		const auto id = MsgId(state->selection.messages[number - 1].id);
		InvokeQueued(box, [=] {
			const auto window = controller;
			const auto peer = history->peer;
			box->closeBox();
			window->showPeerHistory(
				peer,
				Window::SectionShow::Way::Forward,
				id);
		});
	}));
	answer->setMenuCallback([=](not_null<Ui::PopupMenu*> menu) {
		menu->addAction(
			Text("Select", "Выделить"),
			crl::guard(answer, [=] { answer->selectAll(); }),
			&st::menuIconSelect);
		if (!answer->formattedText().empty()) {
			menu->addAction(
				Text("Copy", "Копировать"),
				crl::guard(answer, [=] { answer->copy(); }),
				&st::menuIconCopy);
		}
	});
}

void GenerateAnswer(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		not_null<BoxState*> state) {
	if (state->closed || state->busy || !state->approved) {
		return;
	}
	const auto item = state->target
		? history->owner().message(state->target)
		: nullptr;
	if (!Enabled() || SigningIn() || !StillAllowed(history, state->selection)
		|| (state->target && !Allowed(item))
		|| (state->changed && (state->target || !state->draft.isEmpty()))) {
		state->status(Text("Messages have changed. Start again.",
			"Сообщения изменились. Начните заново."));
		return;
	}
	if (state->action == Action::Explain || state->command.message) {
		const auto photo = IsPhoto(item) && !state->command.message
			? item->media()->photo()
			: nullptr;
		if (state->sourcePhoto != photo
			|| Explanation(item, Ayu::UseRussian()).json() != state->selection.json()) {
			state->status(Text("Message has changed. Start again.",
				"Сообщение изменилось. Начните заново."));
			return;
		}
	}
	if (state->action == Action::Question) {
		state->question = state->intent->getLastText().trimmed();
		if (state->question.isEmpty()) {
			state->intent->showError();
			return;
		}
		state->intent->setDisabled(true);
		state->changed = false;
	}
	state->busy = true;
	state->visible.clear();
	state->result.clear();
	state->content->clear();
	if (state->action == Action::Question) {
		// The field is cleared for the next question.
		AddHeader(state->content, state->question);
	}
	AddAnswer(box, controller, history, state);
	state->status(state->action == Action::Reply
		? Text("Preparing three replies…", "Готовлю три варианта ответа…")
		: Text("Preparing the answer…", "Готовлю ответ…"));
	RefreshButtons(box, controller, history, state, Buttons::Close);
	auto data = QJsonObject{
		{ u"messages"_q, state->selection.json() },
	};
	if (state->action == Action::Question) {
		data.insert(u"question"_q, state->question);
		data.insert(u"previous"_q, state->previous);
	} else if (state->intent && !state->intent->getLastText().trimmed().isEmpty()) {
		data.insert(u"user_intent"_q, state->intent->getLastText());
	}
	if (!state->draft.isEmpty()) {
		data.insert(u"selected_draft"_q, state->draft);
		data.insert(u"requested_refinement"_q, state->refinement);
	}
	auto instructions = Instructions(state->action, state->sourcePhoto != nullptr);
	if (state->action == Action::Reply) {
		if (const auto style = ReplyStyle().trimmed()
			; !style.isEmpty()) {
			data.insert(u"reply_style"_q, style);
			instructions += Text(" Follow the user's reply_style.",
				" Учитывай пожелания пользователя из reply_style.");
		}
		if (WriteLikeMe() && state->selection.hasStyleExamples()) {
			instructions += Text(
				" Match the user's writing style from the messages by Me.",
				" Возьми манеру письма из сообщений с именем «Я».");
		}
	} else if (state->action == Action::Command) {
		instructions += '\n' + state->command.prompt;
	} else if (state->action == Action::Scam) {
		const auto sender = item->from()->asUser();
		data.insert(u"sender_in_contacts"_q, sender && sender->isContact());
	} else if (state->action == Action::Tasks) {
		instructions += ReminderInstructions();
	}
	const auto input = AssistantInput(data, state->photo);
	if (state->sourcePhoto) {
		state->approved = false;
	}
	state->request = Generate(box, input, instructions, [=](QString text) {
		state->result = std::move(text);
		RenderAnswer(state);
	}, [=](Failure failure) {
		state->busy = false;
		if (state->intent) {
			state->intent->setEnabled(true);
		}
		state->status(failure.code == u"sort_changed"_q
			? Text("Messages have changed. Start again.",
				"Сообщения изменились. Начните заново.")
			: ErrorText(failure));
		RefreshButtons(
			box,
			controller,
			history,
			state,
			failure.limit() ? Buttons::Limit : Buttons::Finished);
	}, [=] {
		state->busy = false;
		if (state->action == Action::Question) {
			if (!state->changed) {
				RememberQuestion(state->previous, state->question, state->result);
			}
			state->intent->clear();
			state->intent->setEnabled(true);
			state->intent->setFocus();
		}
		state->status(QString());
		if (state->action == Action::Reply) {
			RenderReplyOptions(box, controller, history, state);
		} else {
			RenderAnswer(state);
			if (state->visible.trimmed().isEmpty()) {
				state->status(Text("Could not read the answer. Try again.",
					"Не удалось прочитать ответ. Попробуйте ещё раз."));
			}
		}
		if (state->action == Action::Tasks) {
			AddReminder(state->content, controller, history, state->result,
				crl::guard(box, [=] {
					return !state->closed && !state->changed
						&& StillAllowed(history, state->selection);
				}));
		}
		RefreshButtons(box, controller, history, state, Buttons::Finished);
	}, [=, messages = data.value(u"messages"_q).toArray()] {
		return !state->closed && StillAllowed(history, state->selection)
			&& (!state->changed || messages == state->selection.json())
			&& (!state->target || Allowed(history->owner().message(state->target)))
			&& (!state->remembered || Permitted(
				history->session().uniqueId(), history->peer->id.value));
	});
}

void ConfirmSend(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		not_null<BoxState*> state) {
	if (!Enabled() || !Allowed(history) || state->busy || state->closed) {
		return;
	}
	if (state->action == Action::Question
		&& state->intent->getLastText().trimmed().isEmpty()) {
		state->intent->showError();
		return;
	}
	state->approved = true;
	const auto selfId = controller->session().uniqueId();
	const auto peerId = history->peer->id.value;
	if (state->remember && state->remember->checked()) {
		Permit(selfId, peerId);
		state->remembered = true;
	}
	state->remember = nullptr;
	GenerateAnswer(box, controller, history, state);
}

void Prepared(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		not_null<BoxState*> state,
		MessageSelection selection) {
	state->busy = false;
	if (!Allowed(history) || !Enabled()) {
		box->closeBox();
		return;
	}
	state->selection = std::move(selection);
	if (!state->selection.error.isEmpty()
		&& state->selection.error != u"no_messages"_q) {
		if (state->selection.error == u"flood"_q) {
			state->status(Text("Telegram asks you to wait. Try again later.",
				"Telegram просит подождать. Попробуйте позже."));
			return;
		}
		state->status(Text(
			"Could not load messages. Please try again.",
			"Не удалось загрузить сообщения. Попробуйте ещё раз."));
		return;
	}
	if (state->selection.messages.empty()) {
		state->status(Text(
			"There are no messages that can be shared in this range.",
			"В этом периоде нет сообщений, которые можно отправить."));
		return;
	}
	const auto count = int(state->selection.messages.size());
	state->notice(state->selection.droppedOlder
		? Text("Only the latest %1 fit in. The older ones are not included.",
			"Вошло последних: %1. Более старые не вошли.").arg(
				MessageCount(count, Ayu::UseRussian()))
		: QString());
	const auto canRemember = !state->sourcePhoto;
	const auto permitted = canRemember && Permitted(
		controller->session().uniqueId(),
		history->peer->id.value);
	state->content->clear();
	state->approved = permitted;
	state->remembered = permitted;
	if (permitted && state->action != Action::Reply
		&& state->action != Action::Question) {
		GenerateAnswer(box, controller, history, state);
		return;
	}
	AddParagraph(state->content, state->sourcePhoto
		? Text("Send this photo and its caption to %1?",
			"Отправить это фото и подпись к нему в %1?").arg(Recipient(ActiveProvider()))
		: permitted
		? MessageCount(count, Ayu::UseRussian())
		: Consent(count, 0, Ayu::UseRussian(), Recipient(ActiveProvider())));
	if (state->action == Action::Scam) {
		AddParagraph(state->content,
			Text("Link destinations and whether the sender is in your contacts are also shared.",
				"Также уйдут адреса ссылок и отметка о том, есть ли отправитель в контактах."));
	}
	if (canRemember && !permitted) {
		state->remember = state->content->add(object_ptr<Ui::Checkbox>(
			state->content,
			rpl::single(Text("Do not ask again for this chat",
				"Больше не спрашивать для этого чата")),
			false,
			st::defaultBoxCheckbox),
			st::hqAiParagraphPadding,
			style::al_justify);
		state->remember->setAllowTextLines(0);
	}
	state->status(QString());
	RefreshButtons(box, controller, history, state, Buttons::Send);
}

void Load(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		not_null<BoxState*> state,
		MessageRange range) {
	Cancel(state);
	state->busy = true;
	state->approved = false;
	state->result.clear();
	state->content->clear();
	state->remember = nullptr;
	state->answer = nullptr;
	RefreshButtons(box, controller, history, state, Buttons::Close);
	state->notice(QString());
	state->status(Text("Loading messages…", "Загружаем сообщения…"));
	state->loader->load(history, state->rootId.bare, range, Ayu::UseRussian(), [=](
			MessageSelection selection) {
		Prepared(box, controller, history, state, std::move(selection));
	}, state->target.msg.bare);
}

void RefreshButtons(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		not_null<BoxState*> state,
		Buttons buttons) {
	box->clearButtons();
	if (buttons == Buttons::Send) {
		box->addButton(rpl::single(state->action == Action::Question && state->approved
			? Text("Ask", "Спросить")
			: state->approved
			? Text("Prepare replies", "Подготовить ответы")
			: Text("Send to %1", "Отправить в %1").arg(Recipient(ActiveProvider()))), [=] {
			InvokeQueued(box, [=] {
				ConfirmSend(box, controller, history, state);
			});
		});
	} else if (buttons == Buttons::Limit) {
		box->addButton(
			rpl::single(Text("Manage usage", "Управлять расходом")),
			OpenUsage);
	}
	box->addButton(rpl::single(Text("Close", "Закрыть")), [=] {
		box->closeBox();
	});
	if (buttons != Buttons::Finished) {
		return;
	}
	box->addButton(rpl::single(state->action == Action::Question
		? Text("Ask", "Спросить")
		: Text("Try again", "Ещё раз")), [=] {
		InvokeQueued(box, [=] {
			if (state->sourcePhoto) {
				Prepared(box, controller, history, state, std::move(state->selection));
			} else {
				GenerateAnswer(box, controller, history, state);
			}
		});
	});
	if (state->action != Action::Reply && !state->visible.isEmpty()) {
		box->addLeftButton(rpl::single(Text("Copy", "Копировать")), [=] {
			state->answer->copy();
			controller->showToast(Text("Copied", "Скопировано"));
		});
	}
}

void FillAssistant(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		Action action,
		MsgId rootId,
		FullMsgId target,
		Fn<void(QString)> insertReply,
		Fn<bool()> hasDraft,
		Command command) {
	const auto state = box->lifetime().make_state<BoxState>();
	state->loader = std::make_unique<MessageLoader>(&controller->session());
	state->action = action;
	state->target = target;
	state->rootId = rootId;
	state->insertReply = std::move(insertReply);
	state->hasDraft = std::move(hasDraft);
	state->command = std::move(command);
	const auto heading = (action == Action::Command)
		? state->command.title
		: Title(action);
	box->setTitle(rpl::single(heading));
	box->setWidth(st::boxWideWidth);
	const auto rows = AddRows(box);
	if (action == Action::Reply || action == Action::Question) {
		state->intent = rows->add(object_ptr<Ui::InputField>(
			rows,
			st::defaultInputField,
			rpl::single(action == Action::Question
				? Text("What would you like to know?", "Что хотите узнать?")
				: Text("What I want to say (optional)",
					"Что хочу сказать (необязательно)"))),
			st::hqAiFieldPadding,
			style::al_justify);
	}
	if (action == Action::Reply) {
		AddSwitch(
			rows,
			Text("Write like me", "Писать как я"),
			nullptr,
			WriteLikeMe(),
			SetWriteLikeMe);
	}
	if (action == Action::Summary || action == Action::Tasks
		|| action == Action::Question || (action == Action::Command && !target)) {
		const auto choice = AddWide(rows, object_ptr<Ui::VerticalLayout>(rows));
		for (const auto &[range, title, icon] : std::array{
			std::tuple(MessageRange::Unread,
				Text("Unread", "Непрочитанные"), &st::menuIconMarkUnread),
			std::tuple(MessageRange::Last100,
				Text("Last 100", "Последние 100"), &st::menuIconChatBubble),
			std::tuple(MessageRange::Today,
				Text("Today", "За сегодня"), &st::menuIconSchedule),
			std::tuple(MessageRange::Week,
				Text("Past week", "За неделю"), &st::menuIconOrderDate),
		}) {
			if (range == MessageRange::Unread
				&& !HasUnread(history, rootId.bare)) {
				continue;
			}
			AddLine(choice, title, icon, [=, title = title, range = range] {
				choice->clear();
				box->setTitle(rpl::single(
					heading
						+ u" · "_q
						+ title.toLower()));
				Load(box, controller, history, state, range);
			});
		}
	}
	state->status = AddNotice(rows);
	state->content = AddWide(rows, object_ptr<Ui::VerticalLayout>(rows));
	state->notice = AddNotice(rows);
	const auto provider = ActiveProvider();
	auto about = QStringList{
		(action == Action::Scam)
			? Text("This is guidance, not a guarantee. Do not send money or codes.",
				"Это подсказка, а не гарантия. Не отправляйте деньги и коды.")
			: QString(),
		provider.local ? Disclosure(provider) : QString(),
	};
	about.removeAll(QString());
	if (!about.isEmpty()) {
		AddQuiet(rows, about.join(' '));
	}
	RefreshButtons(box, controller, history, state, Buttons::Close);
	box->boxClosing() | rpl::on_next([=] {
		state->closed = true;
		Cancel(state);
	}, box->lifetime());
	AyuLock::Changes(&controller->session()) | rpl::on_next([=] {
		if (!Allowed(history)) {
			box->closeBox();
		}
	}, box->lifetime());
	controller->session().changes().messageUpdates(
		Data::MessageUpdate::Flag::Edited | Data::MessageUpdate::Flag::Destroyed
	) | rpl::on_next([=](const Data::MessageUpdate &update) {
		// The next request must not repeat what was deleted or corrected.
		const auto item = update.item;
		for (auto &message : state->selection.messages) {
			if (item->history() == history && message.id == item->id.bare) {
				state->changed = true;
				state->previous = {};
				message.links = {};
				message.mine = false;
				message.author.clear();
				message.text = Text("[changed or deleted]",
					"[изменено или удалено]");
			}
		}
	}, box->lifetime());
	ProviderChanges() | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
	Changes() | rpl::on_next([=] {
		if (!Enabled() || SigningIn()) {
			box->closeBox();
		}
	}, box->lifetime());
	if (action == Action::Reply) {
		Load(box, controller, history, state, MessageRange::Last30);
	} else if (action == Action::Scam) {
		Load(box, controller, history, state, MessageRange::Scam);
	} else if (action == Action::Explain || state->command.message) {
		const auto item = history->owner().message(target);
		if (!Allowed(item)) {
			box->closeBox();
			return;
		}
		state->busy = true;
		const auto ready = crl::guard(box, [=] {
			if (!state->closed) {
				Prepared(box, controller, history, state, Explanation(
					history->owner().message(target), Ayu::UseRussian()));
			}
		});
		const auto reply = item->replyToFullId();
		if (action == Action::Explain && IsPhoto(item)) {
			state->sourcePhoto = item->media()->photo();
			state->status(Text("Loading photo…", "Загружаем фото…"));
			state->cancelPhoto = LoadPhoto(box, item, [=](QByteArray bytes) {
				if (state->closed) {
					return;
				}
				if (bytes.isEmpty()) {
					state->status(Text("Could not prepare the photo. Try again.",
						"Не удалось подготовить фото. Попробуйте ещё раз."));
					return;
				}
				state->photo = std::move(bytes);
				ready();
			});
		} else if (reply && reply.peer == history->peer->id
			&& !history->owner().message(reply)) {
			state->status(Text("Loading messages…", "Загружаем сообщения…"));
			controller->session().api().requestMessageData(history->peer, reply.msg, ready);
		} else {
			ready();
		}
	}
}

void Open(
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		Action action,
		MsgId rootId,
		FullMsgId target = {},
		Command command = {}) {
	if (Enabled() && Allowed(history)) {
		controller->show(Box<Ui::GenericBox>(
			FillAssistant,
			controller,
			history,
			action,
			rootId,
			target,
			Fn<void(QString)>(),
			Fn<bool()>(),
			std::move(command)));
	}
}

} // namespace

void ShowCommand(
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		MsgId rootId,
		Command command,
		FullMsgId target) {
	if (command.message == bool(target)
		&& (!target || (target.peer == history->peer->id
			&& Allowed(history->owner().message(target))))) {
		Open(controller, history, Action::Command, rootId, target,
			std::move(command));
	}
}

void ShowScam(
		not_null<Window::SessionController*> controller,
		not_null<HistoryItem*> item,
		MsgId rootId) {
	if (Allowed(item) && !item->originalText().text.trimmed().isEmpty()) {
		Open(controller, item->history(), Action::Scam,
			rootId ? rootId : item->topicRootId(), item->fullId());
	}
}

void ShowExplain(
		not_null<Window::SessionController*> controller,
		not_null<HistoryItem*> item) {
	if (Allowed(item)) {
		Open(controller, item->history(), Action::Explain, item->topicRootId(),
			item->fullId());
	}
}

void ShowSummary(
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		MsgId rootId) {
	Open(controller, history, Action::Summary, rootId);
}

void ShowTasks(
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		MsgId rootId) {
	Open(controller, history, Action::Tasks, rootId);
}

void ShowQuestion(
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		MsgId rootId) {
	Open(controller, history, Action::Question, rootId);
}

void ShowReply(
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		MsgId rootId,
		FullMsgId target,
		Fn<void(QString)> insertReply,
		Fn<bool()> hasDraft) {
	if (Enabled() && Allowed(history)) {
		controller->show(Box<Ui::GenericBox>(
			FillAssistant,
			controller,
			history,
			Action::Reply,
			rootId,
			target,
			std::move(insertReply),
			std::move(hasDraft),
			Command()));
	}
}

} // namespace HqAi
