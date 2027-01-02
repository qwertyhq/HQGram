#include "ayu/ai/hq_ai_chat.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_boxes.h"
#include "ayu/ai/hq_ai_cards.h"
#include "ayu/ai/hq_ai_commands.h"
#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_digest.h"
#include "ayu/ai/hq_ai_digest_notify.h"
#include "ayu/ai/hq_ai_file_strip.h"
#include "ayu/ai/hq_ai_files.h"
#include "core/file_utilities.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_mascot.h"
#include "ayu/ai/hq_ai_settings.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_endpoints.h"
#include "ayu/ai/hq_ai_voice.h"
#include "ayu/ai/hq_ai_voice_logic.h"
#include "ayu/hq_lock.h"
#include "base/invoke_queued.h"
#include "base/timer.h"
#include "api/api_send_progress.h"
#include "ayu/ai/hq_ai_chat_row.h"
#include "ui/controls/userpic_button.h"
#include "ui/effects/animations.h"
#include "ui/effects/send_action_animations.h"
#include "data/data_peer.h"
#include "history/history.h"
#include "history/view/controls/history_view_voice_record_bar.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "ui/boxes/confirm_box.h"
#include "ui/controls/jump_down_button.h"
#include "ui/controls/send_button.h"
#include "ui/layers/generic_box.h"
#include "ui/painter.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/popup_menu.h"
#include "ui/widgets/scroll_area.h"
#include "ui/widgets/tooltip.h"
#include "ui/wrap/vertical_layout.h"
#include "ui/wrap/slide_wrap.h"
#include "window/section_memento.h"
#include "window/section_widget.h"
#include "window/window_session_controller.h"

#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_chat.h"
#include "styles/style_chat_helpers.h"
#include "styles/style_info.h"
#include "styles/style_menu_icons.h"
#include "styles/style_settings.h"
#include "styles/style_widgets.h"

#include <QtCore/QPointer>
#include <QtCore/QFileInfo>
#include <QtCore/QMimeData>
#include <QtGui/QDragEnterEvent>
#include <QtGui/QDropEvent>
#include <QtCore/QRegularExpression>
#include <QtGui/QDesktopServices>

#include <map>

namespace HqAi {
namespace {

constexpr auto kNewsNames = 5;

QString Clean(QString text) {
	static const auto hidden = QRegularExpression(u"[\\p{Cf}\\p{Cc}]"_q);
	return text.replace(hidden, u" "_q).simplified();
}

QString Name(History *history) {
	return Allowed(history)
		? Clean(ChatTitle(history, Ayu::UseRussian()))
		: Text("Unavailable chat", "Чат недоступен");
}

void AddButton(
		not_null<Ui::VerticalLayout*> layout,
		QString text,
		const style::RoundButton &st,
		QString name,
		Fn<void()> callback) {
	const auto button = layout->add(
		object_ptr<Ui::RoundButton>(layout, rpl::single(std::move(text)), st),
		QMargins(0, st::hqAiButtonSkip, 0, 0),
		style::al_justify);
	button->setTextTransform(Ui::RoundButtonTextTransform::NoTransform);
	button->setObjectName(name);
	button->setClickedCallback([=] {
		// The callbacks rebuild the chat together with this button.
		InvokeQueued(button, callback);
	});
	layout->widthValue() | rpl::on_next([=] {
		// A checkbox makes its layout wider than the rows.
		button->setFullWidth(std::max(layout->widthNoMargins(), 1));
	}, button->lifetime());
}

std::map<QWidget*, Main::Session*> OpenChats;

class ChatMemento final : public Window::SectionMemento {
public:
	rpl::producer<> removeRequests() const override {
		return Changes() | rpl::filter([] { return !Enabled() || SigningIn(); });
	}
	object_ptr<Window::SectionWidget> createWidget(
		QWidget *parent,
		not_null<Window::SessionController*> controller,
		Window::Column column,
		const QRect &geometry) override;
};

class Chat final : public Window::SectionWidget {
public:
	Chat(QWidget *parent, not_null<Window::SessionController*> controller);
	~Chat();

private:
	QRect floatPlayerAvailableRect() override {
		return mapToGlobal(_scroll.geometry());
	}
	bool floatPlayerHandleWheelEvent(QEvent *event) override {
		return _scroll.viewportEvent(event);
	}
	bool showInternal(
		not_null<Window::SectionMemento*> memento,
		const Window::SectionShow &) override {
		return dynamic_cast<ChatMemento*>(memento.get()) != nullptr;
	}
	std::shared_ptr<Window::SectionMemento> createMemento() override {
		return std::make_shared<ChatMemento>();
	}
	void doSetInnerFocus() override {
		if (_dictating) {
			setFocus();
		} else {
			_field.setFocus();
		}
	}
	QPixmap grabForShowAnimation(
			const Window::SectionSlideParams &params) override {
		// The opening picture must not have the voice bar and other hidden parts.
		hideVoice();
		refresh();
		layoutChat();
		return Window::SectionWidget::grabForShowAnimation(params);
	}
	void showFinishedHook() override {
		// Showing a section shows everything in it, the hidden parts too.
		hideVoice();
		refresh();
		layoutChat();
	}
	void resizeEvent(QResizeEvent *) override {
		layoutChat();
	}
	void paintEvent(QPaintEvent *event) override;
	void keyPressEvent(QKeyEvent *event) override;
	void layoutChat();
	void refresh(bool force = false);
	void showMenu();
	void showAttachments();
	void pickFiles(bool photo);
	void processFile(AttachmentResult result);
	bool acceptMime(const QMimeData *data, bool insert);
	void dragEnterEvent(QDragEnterEvent *event) override;
	void dropEvent(QDropEvent *event) override;
	void showConversations();
	void submit();
	void updateSend();
	void updateDown();
	void updateVoice();
	void hideVoice();
	void append(const QString &text);
	void updateCards();
	void updateWaiting();
	void returnUnsent();
	void addWelcome();
	void updateVisible();
	void scheduleVisible();
	void addReads();
	void action(QString text, Fn<void()> callback);
	not_null<Ui::VerticalLayout*> block(int width, style::align align);
	not_null<Ui::VerticalLayout*> bubble(style::align align);
	void notice(QString text);

	Dialog *const _dialog;
	Ui::ScrollArea _scroll;
	Ui::VerticalLayout *const _rows;
	Ui::IconButton _back;
	Ui::IconButton _menu;
	Ui::AbstractButton _model{ this };
	Ui::IconButton _attach;
	Ui::ScrollArea _fileScroll{ this, st::historyScroll };
	FileStrip *const _files = _fileScroll.setOwnedWidget(object_ptr<FileStrip>(this));
	Ui::InputField _field;
	Ui::IconButton _mic{ this, st::historyAddMedia };
	Ui::IconButton _discard{ this, st::historyReplyCancel };
	Ui::FlatLabel _speech{ this, st::hqAiSubText };
	QString _speechStatus;
	const std::shared_ptr<Ui::SendButton> _send;
	HistoryView::Controls::VoiceRecordBar _voiceBar;
	Voice _voice;
	base::Timer _micHold;
	bool _dictating = false;
	Ui::JumpDownButton _down;
	std::vector<Ui::RoundButton*> _chips;
	std::vector<History*> _attached;
	bool _limitShown = false;
	Ui::VerticalLayout *const _messages;
	Ui::VerticalLayout *const _waiting; // Always the last one in the rows.
	std::vector<ChatRow*> _items;
	std::vector<ChatRow*> _waitingItems;
	struct CardRow {
		QString id;
		ActionState state;
		bool available = false;
		Ui::VerticalLayout *layout = nullptr;
	};
	std::vector<CardRow> _cards;
	QPointer<ChatRow> _anchor;
	int _anchorOffset = 0;
	Ui::RpWidget *const _avatar = CreateMascotHeader(&_model, _dialog);
	Ui::SendActionAnimation _typing;
	Ui::Animations::Basic _repaint;
	Ui::Animations::Simple _jump;
	QString _current;
	bool _scheduled = false;
	bool _working = false;
	bool _queued = false;
	bool _recap = false;
	bool _layout = false;
	bool _follow = true;
};

Chat::Chat(QWidget *parent, not_null<Window::SessionController*> controller)
: SectionWidget(parent, controller)
, _dialog(AssistantDialog(&controller->session()))
, _scroll(this, st::historyScroll)
, _rows(_scroll.setOwnedWidget(object_ptr<Ui::VerticalLayout>(this)))
, _back(this, st::backButton)
, _menu(this, st::topBarMenuToggle)
, _attach(this, st::historyAddMedia)
, _field(this, st::historyComposeField, Ui::InputField::Mode::MultiLine,
	rpl::single(Text("Ask the assistant…", "Спросить помощника…")))
, _send(std::make_shared<Ui::SendButton>(this, st::historySend))
, _voiceBar(this, HistoryView::Controls::VoiceRecordBarDescriptor{
	.outerContainer = this,
	.show = controller->uiShow(),
	.send = _send,
	.recorderHeight = st::historySendSize.height(),
	.textOnly = true,
})
, _voice(controller, &_voiceBar, this)
, _micHold([=] {
	if (_voice.ready()) {
		_voice.start();
	}
})
, _down(&_scroll, st::historyToDown)
, _messages(_rows->add(object_ptr<Ui::VerticalLayout>(_rows), style::al_justify))
, _waiting(_rows->add(object_ptr<Ui::VerticalLayout>(_rows), style::al_justify)) {
	OpenChats.emplace(this, &controller->session());
	lifetime().add([=] { OpenChats.erase(this); });
	events() | rpl::on_next([=](not_null<QEvent*> event) {
		if (event->type() == QEvent::Show || event->type() == QEvent::WindowActivate
			|| event->type() == QEvent::WindowStateChange) {
			InvokeQueued(this, [=] {
				if (ChatInFocus(&session())) {
					ClearDialogNotification(&session(), _dialog->conversationId());
					refresh();
				}
			});
		}
	}, lifetime());
	_repaint.init([=] {
		const auto left = _back.width() + _avatar->width();
		update(left, 0, st::msgPadding.left() + _typing.width(), st::topBarHeight);
	});
	_messages->heightValue() | rpl::skip(1) | rpl::on_next([=] {
		scheduleVisible();
	}, lifetime());
	_field.setObjectName(u"assistant-input"_q);
	_send->setObjectName(u"assistant-send"_q);
	_menu.setObjectName(u"assistant-menu"_q);
	_attach.setObjectName(u"assistant-attach"_q);
	_attach.setIconOverride(&st::menuIconAdd, &st::menuIconAdd);
	_field.setMinHeight(st::normalFont->height);
	_field.setMaxHeight(6 * st::normalFont->height);
	_mic.setIconOverride(&st::settingsIconDictation, &st::settingsIconDictation);
	_mic.setObjectName(u"assistant-mic"_q);
	_mic.setAccessibleName(Text("Dictate", "Продиктовать"));
	Ui::InstallTooltip(&_mic, [] { return Text("Dictate", "Продиктовать"); });
	_mic.setClickedCallback([=] { _voice.start(); });
	_mic.events() | rpl::on_next([=](not_null<QEvent*> event) {
		if (event->type() == QEvent::MouseButtonPress) {
			_micHold.callOnce(st::universalDuration);
		} else if (event->type() == QEvent::MouseButtonRelease) {
			_micHold.cancel();
		}
	}, lifetime());
	_discard.setObjectName(u"assistant-voice-close"_q);
	_discard.setAccessibleName(Text("Close", "Закрыть"));
	_discard.setClickedCallback([=] { _voice.cancel(); });
	_voiceBar.setObjectName(u"assistant-voice"_q);
	_voice.updates() | rpl::on_next([=] { updateVoice(); }, lifetime());
	_voice.texts() | rpl::on_next([=](const VoiceText &value) {
		append(value.text);
		if (value.send) {
			submit();
		}
	}, lifetime());
	_voiceBar.updateSendButtonTypeRequests() | rpl::on_next([=] {
		updateSend();
	}, lifetime());
	_voiceBar.lockShowStarts() | rpl::on_next([=] { updateDown(); }, lifetime());
	_voiceBar.lockViewportEvents() | rpl::on_next([=](not_null<QEvent*> event) {
		_scroll.viewportEvent(event);
	}, lifetime());
	_field.changes() | rpl::on_next([=] { updateSend(); }, lifetime());
	_field.submits() | rpl::on_next([=] { submit(); }, lifetime());
	_field.heightChanges() | rpl::on_next([=] { layoutChat(); }, lifetime());
	_send->setClickedCallback([=] {
		if (_dictating) {
			_voiceBar.requestToSendWithOptions({});
		} else if (!_dialog->pendingFiles().empty()
			|| !_field.getTextWithTags().text.trimmed().isEmpty()) {
			submit();
		} else if (_dialog->busy()) {
			_dialog->stop();
		} else if (_voice.available()) {
			_voice.start();
		}
	});
	_attach.setClickedCallback([=] { showAttachments(); });
	setAcceptDrops(true);
	_field.setMimeDataHook([=](not_null<const QMimeData*> data, Ui::InputField::MimeAction action) {
		return acceptMime(data, action == Ui::InputField::MimeAction::Insert);
	});
	_menu.setClickedCallback([=] { showMenu(); });
	_model.setObjectName(u"assistant-model"_q);
	_model.setPointerCursor(true);
	_model.setClickedCallback([=] { ShowEffort(controller); });
	Models(this, crl::guard(this, [=](std::vector<Model> models, Failure) {
		if (!models.empty() && Enabled() && !SigningIn()) {
			if (ModelSlug().isEmpty()) {
				SetModel(models.front().slug);
			}
			update();
		}
	}));
	EffortRejected() | rpl::on_next([=] {
		controller->showToast(Text("The model rejected this reasoning level.",
			"Модель не приняла этот уровень"));
	}, lifetime());
	_back.setClickedCallback([=] { controller->showBackFromStack(); });
	_down.setClickedCallback([=] {
		const auto start = _scroll.scrollTop();
		_jump.start([=](float64 value) {
			_scroll.scrollToY(anim::interpolate(start, _scroll.scrollTopMax(), value));
		}, 0., 1., st::historyDateFadeDuration, anim::easeOutCirc);
	});
	_scroll.scrolls() | rpl::on_next([=] {
		if (!_layout) {
			_anchor = nullptr;
			_follow = (_scroll.scrollTop() >= _scroll.scrollTopMax());
			updateDown();
			scheduleVisible();
		}
	}, lifetime());
	ProviderChanges() | rpl::on_next([=] { _voice.interrupt(); }, lifetime());
	MascotChanges() | rpl::map([] {
		return MascotEnabled();
	}) | rpl::combine_previous(MascotEnabled()) | rpl::on_next([=](bool was, bool now) {
		if (was != now && (_dialog->entries().empty() || _dialog->failed())) {
			refresh();
		}
	}, lifetime());
	_dialog->changed() | rpl::on_next([=] {
		if (!std::exchange(_queued, true)) {
			InvokeQueued(this, [=] {
				_queued = false;
				if (isVisible() && !window()->isMinimized()) {
					refresh();
				}
			});
		}
	}, lifetime());
	AyuLock::Changes(&session()) | rpl::on_next([=] {
		refresh(true);
	}, lifetime());
	Changes() | rpl::on_next([=] {
		InvokeQueued(this, [=] {
			if (!Enabled() || SigningIn()) {
				controller->showBackFromStack();
			} else {
				refresh();
			}
		});
	}, lifetime());
	_send->raise();
	refresh(true);
}

Chat::~Chat() {
	auto text = _field.getLastText();
	text += VoiceAddition(text, _voiceBar.liveText());
	if (!text.trimmed().isEmpty() && Enabled() && !SigningIn()) {
		_dialog->keepUnsent(text);
	}
}

void Chat::submit() {
	const auto text = _field.getTextWithTags().text.trimmed();
	if ((text.isEmpty() && _dialog->pendingFiles().empty())
		|| !ChatIntroduced(session().uniqueId())) {
		return;
	} else if (_dialog->send(text)) {
		_field.clear();
		_follow = true;
	} else if (_dialog->queued().size() >= kDialogQueueLimit) {
		controller()->showToast(Text("Up to %1 messages can wait.",
			"В очереди может быть до %1 сообщений.").arg(kDialogQueueLimit));
	} else if (_dialog->busy()) {
		controller()->showToast(Text("The message is too long.",
			"Сообщение слишком длинное."));
	}
}

void Chat::paintEvent(QPaintEvent *event) {
	if (animatingShow()) {
		SectionWidget::paintEvent(event);
		return;
	}
	const auto clip = event->rect().intersected(_scroll.geometry());
	if (!clip.isEmpty()) {
		PaintBackground(controller(), controller()->defaultChatTheme().get(), this, clip);
	}
	auto p = QPainter(this);
	p.fillRect(0, 0, width(), st::topBarHeight, st::windowBg);
	p.fillRect(0, _scroll.geometry().bottom() + 1, width(),
		height() - _scroll.geometry().bottom(), st::historyComposeAreaBg);
	const auto x = _back.width() + _avatar->width() - 1 + st::msgPadding.left();
	p.setPen(st::windowBoldFg);
	p.setFont(st::semiboldFont);
	Ui::DrawTextLeft(p, x, st::topBarArrowPadding.top(), width(),
		st::semiboldFont->elided(Text("AI assistant", "ИИ-помощник"),
			width() - x - _menu.width()));
	p.setPen(st::windowSubTextFg);
	p.setFont(st::normalFont);
	auto status = ModelTitle();
	if (const auto level = EffortTitle(); !level.isEmpty() && !status.isEmpty()) {
		status += u" · "_q + level;
	}
	const auto y = st::topBarHeight - st::topBarArrowPadding.bottom()
		- st::normalFont->height;
	auto left = x;
	if (_working) {
		status = _dialog->progress();
		if (status.isEmpty() || status == Text("Thinking…", "Думаю…")) {
			const auto &entries = _dialog->entries();
			status = (!entries.empty() && !entries.back().mine
				&& !entries.back().text.isEmpty())
				? Text("writing…", "пишет…")
				: Text("thinking…", "думает…");
		} else if (status.startsWith(u"Читаю «"_q)) {
			status = u"читает «"_q + status.mid(7).section(u'»', 0, 0) + u"»…"_q;
		}
		_typing.paint(p, st::windowActiveTextFg, x, y + st::normalFont->ascent,
			width(), crl::now());
		left += _typing.width();
		p.setPen(st::windowActiveTextFg);
	}
	Ui::DrawTextLeft(p, left, y, width(), st::normalFont->elided(
		status.isEmpty() ? ActiveProvider().name : status, width() - left - _menu.width()));
	p.fillRect(0, st::topBarHeight, width(), st::lineWidth, st::shadowFg);
	p.fillRect(0, _scroll.geometry().bottom(), width(), st::lineWidth, st::shadowFg);
}

void Chat::keyPressEvent(QKeyEvent *event) {
	if (_dictating && event->key() == Qt::Key_Escape) {
		_voice.cancel();
	} else {
		SectionWidget::keyPressEvent(event);
	}
}

void Chat::layoutChat() {
	if (_layout || width() < st::msgMinWidth || !height()) {
		return;
	}
	_layout = true;
	const auto pad = st::msgMargin.left();
	_back.move(0, (st::topBarHeight - _back.height()) / 2);
	_menu.moveToRight(0, 0);
	_model.setGeometry(_back.width(), 0, width() - _back.width() - _menu.width(),
		st::topBarHeight);
	_avatar->moveToLeft(0, (st::topBarHeight - _avatar->height()) / 2);
	const auto mic = _mic.isHidden() ? 0 : _mic.width();
	_field.resizeToWidth(width() - _attach.width() - _send->width() - mic);
	const auto fieldHeight = _field.height() + 2 * st::historySendPadding;
	const auto h = _dictating ? _voiceBar.height() : std::max(_send->height(), fieldHeight);
	const auto y = height() - h;
	_attach.move(0, y + h - _attach.height());
	_send->moveToRight(0, y + h - _send->height());
	_mic.moveToRight(_send->width(), y + h - _mic.height());
	_field.move(_attach.width(), y + (h - _field.height()) / 2);
	// A field in one line stays under the native bar while it fades.
	_field.setVisible(!_dictating || fieldHeight <= h);
	_voiceBar.resizeToWidth(width());
	_voiceBar.moveToLeft(0, y + h - _voiceBar.height());
	auto composeTop = y;
	if (!_speech.isHidden()) {
		_speech.resizeToWidth(width() - _discard.width() - 2 * pad);
		composeTop -= std::max(_discard.height(), _speech.height() + st::boxLittleSkip);
		_discard.moveToRight(0, composeTop);
		_speech.move(pad, composeTop + (_discard.height() - _speech.height()) / 2);
	}
	// While dictating the panel with the words floats in the place of the chips.
	const auto files = !_dictating && !_dialog->pendingFiles().empty();
	_fileScroll.setVisible(files);
	if (files) {
		const auto w = std::min(st::msgMaxWidth, width() - 2 * pad);
		_files->resizeToWidth(w);
		const auto h = std::min(_files->height(), height() / 3);
		composeTop -= h;
		_fileScroll.setGeometry(pad, composeTop, w, h);
	}
	auto x = pad;
	auto bottom = 0;
	for (const auto chip : _chips) {
		if (x > pad && x + chip->width() > width() - pad) {
			x = pad;
			bottom += chip->height() + st::boxLittleSkip;
		}
		chip->move(x, bottom);
		x += chip->width() + st::boxLittleSkip;
	}
	const auto top = composeTop - ((_dictating || _chips.empty()) ? 0
		: bottom + _chips.front()->height() + st::boxLittleSkip);
	for (const auto chip : _chips) {
		chip->move(chip->x(), top + st::boxLittleSkip + chip->y());
		chip->setVisible(!_dictating);
	}
	_scroll.setGeometry(0, st::topBarHeight + st::lineWidth,
		width(), std::max(0, top - st::topBarHeight - 2 * st::lineWidth));
	_rows->resizeToWidth(width());
	if (_items.empty() && _rows->count() == 3 && _rows->height() < _scroll.height()) {
		_rows->setVerticalShift(1, (_scroll.height() - _rows->height()) / 2);
		_rows->resize(width(), _scroll.height());
	} else if (_items.empty() && _rows->count() == 3) {
		_rows->setVerticalShift(1, 0);
	}
	if (_follow) {
		_scroll.scrollToY(_dialog->entries().empty() && _dialog->queued().empty()
			? 0 : _scroll.scrollTopMax());
	}
	_down.moveToRight(st::historyToDownPosition.x(),
		_scroll.height() - _down.height() - st::historyToDownPosition.y());
	updateDown();
	_down.raise();
	_layout = false;
	scheduleVisible();
	update();
}

not_null<Ui::VerticalLayout*> Chat::block(int width, style::align align) {
	const auto result = _rows->insert(_rows->count() - 1,
		object_ptr<Ui::VerticalLayout>(_rows), st::msgPadding, align);
	result->setNaturalWidth(width);
	return result;
}

not_null<Ui::VerticalLayout*> Chat::bubble(style::align align) {
	const auto card = block(st::hqAiBlockWidth, align);
	card->paintRequest() | rpl::on_next([=] {
		auto p = QPainter(card);
		PaintChatBubble(p, controller(), card->rect(), card->width());
	}, card->lifetime());
	return card->add(object_ptr<Ui::VerticalLayout>(card),
		st::msgPadding, style::al_justify);
}

void Chat::action(QString text, Fn<void()> callback) {
	AddButton(block(st::hqAiBlockWidth, style::al_left),
		std::move(text), st::hqAiLightButton, {}, std::move(callback));
}

void Chat::notice(QString text) {
	if (!text.isEmpty()) {
		const auto list = bubble(style::al_left);
		list->add(object_ptr<Ui::FlatLabel>(list, text, st::hqAiSubText),
			style::margins(), style::al_justify);
	}
}

void Chat::addWelcome() {
	const auto list = bubble(style::al_top);
	const auto label = [&](const QString &text, const style::FlatLabel &st) {
		list->add(object_ptr<Ui::FlatLabel>(list, text, st),
			QMargins(0, st::boxLittleSkip, 0, st::hqAiButtonSkip),
			style::al_justify);
	};
	if (MascotEnabled()) {
		AddWelcomeMascot(list, this, controller());
	}
	label(Text("How can I help?", "Чем помочь?"), st::hqAiTitle);
	const auto provider = ActiveProvider();
	if (!provider.tools) {
		label(Text("This model only sees what you attach. It cannot search chats or perform actions.",
			"Эта модель видит только прикреплённое. Она не может искать чаты и выполнять действия."),
			st::hqAiCaption);
	}
	if (provider.local && provider.context < 16000) {
		label(Text("Long chats may not fit. Increase the context size in %1.",
			"Длинные чаты могут не поместиться. Увеличьте размер контекста в %1.")
			.arg(provider.name), st::hqAiCaption);
	}
	if (!ChatIntroduced(session().uniqueId())) {
		label(Text("The model receives your request, attached photos and files, names of chats found "
			"and messages you allow it to read. ",
			"Модель получит вашу просьбу, прикреплённые фото и файлы, названия найденных "
			"чатов и сообщения, которые вы разрешили прочитать. ") + Disclosure(provider), st::hqAiCaption);
		AddButton(list, Text("Continue", "Продолжить"), st::hqAiButton,
			u"assistant-welcome"_q, [=] {
			AcceptChat(session().uniqueId());
			refresh(true);
			_field.setFocus();
		});
		return;
	}
	if (!provider.tools) {
		return;
	}
	for (const auto &text : {
			Text("What did I miss today?", "Что я пропустил сегодня?"),
			Text("Who haven't I replied to?", "Кому я не ответил?"),
			Text("Sort my chats into folders", "Разложи мои чаты по папкам"),
			Text("What's new in news channels?", "Что нового в новостных каналах?"),
			Text("What do I need to do this week?", "Что мне надо сделать на этой неделе?"),
			Text("Find where we agreed to meet", "Найди, где мы договаривались о встрече") }) {
		AddButton(list, text, st::hqAiLightButton, {}, [=] { _dialog->send(text); });
	}
	const auto commands = Commands();
	if (!commands.empty()) {
		label(Text("My commands", "Свои команды"), st::hqAiCaption);
		for (const auto &command : commands) {
			AddButton(list, command.title, st::hqAiLightButton, {},
				[=, prompt = command.prompt] { _dialog->send(prompt); });
		}
	}
}

void Chat::addReads() {
	// One question per chat, however many reads of it are waiting.
	struct Group {
		History *history = nullptr;
		std::shared_ptr<rpl::variable<bool>> selected;
		QStringList queries;
		QStringList details;
		bool read = false;
	};
	const auto reads = _dialog->pendingReads();
	if (reads.empty()) {
		return;
	}
	const auto preview = reads.front().preview;
	const auto sortCount = reads.front().sortCount;
	auto groups = std::vector<Group>();
	for (const auto &read : reads) {
		auto i = ranges::find(groups, read.history, &Group::history);
		if (i == end(groups)) {
			i = groups.insert(end(groups), Group{ read.history, read.selected });
		}
		if (preview || sortCount >= 0 || read.news) {
			continue;
		}
		const auto period = [](const QString &value) {
			const auto date = QDateTime::fromString(value, Qt::ISODate);
			return date.toString(date.time() == QTime(0, 0)
				? u"dd.MM.yyyy"_q : u"dd.MM.yyyy HH:mm"_q);
		};
		if (read.query.isEmpty()) {
			i->read = true;
		} else {
			i->queries.push_back(Text("“%1”", "«%1»").arg(Clean(read.query)));
		}
		if (read.scheduled) {
			i->details.push_back(Text("Scheduled messages", "Отложенные сообщения"));
			continue;
		}
		auto parts = QStringList();
		if (read.unreadOnly) {
			parts.push_back(Text("unread", "непрочитанные"));
		} else if (read.mineOnly) {
			parts.push_back(Text("my messages", "мои сообщения"));
		}
		if (!read.from.isEmpty()) {
			parts.push_back(Text("since %1", "с %1").arg(period(read.from)));
		}
		if (!read.to.isEmpty()) {
			parts.push_back(Text("until %1", "до %1").arg(period(read.to)));
		}
		parts.push_back(Text("up to %1 messages", "до %1 сообщений").arg(read.limit));
		const auto line = parts.join(u" · "_q);
		if (!i->details.contains(line)) {
			i->details.push_back(line);
		}
	}
	const auto card = block(st::msgMaxWidth, style::al_left);
	card->setObjectName(sortCount >= 0 ? u"assistant-sort"_q
		: preview ? u"assistant-preview"_q : u"assistant-permission"_q);
	card->paintRequest() | rpl::on_next([=] {
		auto p = QPainter(card);
		PaintChatBubble(p, controller(), card->rect(), card->width());
	}, card->lifetime());
	const auto inner = card->add(
		object_ptr<Ui::VerticalLayout>(card),
		st::msgPadding + QMargins(0, 0, 0, st::hqAiButtonSkip / 2),
		style::al_justify);
	const auto label = [](Ui::VerticalLayout *layout, TextWithEntities text,
			bool small, int skip = 0) {
		return layout->add(object_ptr<Ui::FlatLabel>(layout,
			rpl::single(std::move(text)), small ? st::hqAiSubText : st::hqAiText),
			QMargins(skip, st::hqAiButtonSkip / 2, 0, 0), style::al_justify);
	};
	if (reads.front().news) {
		const auto &closed = reads.front().newsPrivate;
		const auto first = closed.empty();
		const auto asking = !first || !_dialog->newsPrivateDecided();
		label(inner, tr::bold(first
			? Text("Read the News tab?", "Читать вкладку «Новости»?")
			: Text("Add private channels?", "Добавить закрытые каналы?")), false);
		if (!first) {
			auto names = QStringList();
			for (const auto history : closed) {
				if (names.size() == kNewsNames) {
					break;
				}
				names.push_back(Name(history));
			}
			auto text = reads.front().newsPublic
				? Text("Channels already read: %1.\n", "Уже прочитано каналов: %1.\n")
					.arg(reads.front().newsPublic) : QString();
			text += Text("Private (%1): ", "Закрытые (%1): ")
				.arg(closed.size()) + names.join(u", "_q);
			if (const auto more = int(closed.size()) - int(names.size())) {
				text += Text(" and %1 more", " и ещё %1").arg(more);
			}
			label(inner, { text }, false);
		}
		const auto provider = ActiveProvider();
		label(inner, tr::marked(Disclosure(provider)), true);
		const auto remember = inner->add(object_ptr<Ui::Checkbox>(inner,
			rpl::single(Text("Don’t ask again", "Больше не спрашивать")), false),
			QMargins(0, st::boxLittleSkip, 0, 0), style::al_justify);
		const auto answer = [=](bool accept, bool withPrivate) {
			if (reads == _dialog->pendingReads() && ActiveProvider().id == provider.id) {
				_dialog->approveNews(accept, withPrivate, remember->checked());
			}
		};
		AddButton(inner, !first ? Text("Add", "Добавить")
			: asking ? Text("All channels", "Все каналы")
			: Text("Allow", "Разрешить"), st::hqAiButton,
			u"assistant-allow"_q, [=] { answer(true, true); });
		if (asking) {
			AddButton(inner, Text("Public only", "Только открытые"), st::hqAiLightButton,
				u"assistant-news-public"_q, [=] { answer(true, false); });
		}
		if (first) {
			AddButton(inner, Text("No", "Нет"), st::hqAiLightButton,
				u"assistant-deny"_q, [=] { answer(false, false); });
		}
		return;
	}
	if (sortCount >= 0) {
		const auto one = sortCount % 10 == 1 && sortCount % 100 != 11;
		const auto chats = (Ayu::UseRussian()
			? (one ? u"%1 чате"_q : u"%1 чатах"_q)
			: (sortCount == 1 ? u"%1 chat"_q : u"%1 chats"_q)).arg(sortCount);
		label(inner, tr::bold(Text("Look at the latest messages in %1?",
			"Посмотреть последние сообщения в %1?").arg(chats)), false);
		const auto provider = ActiveProvider();
		label(inner, tr::marked(Disclosure(provider)), true);
		const auto answer = [=](bool accept, bool inside) {
			if (reads == _dialog->pendingReads() && ActiveProvider().id == provider.id) {
				_dialog->approveSort(accept, inside);
			}
		};
		AddButton(inner, Text("Allow", "Разрешить"), st::hqAiButton,
			u"assistant-allow"_q, [=] { answer(true, true); });
		AddButton(inner, Text("Titles only", "Только по названиям"), st::hqAiLightButton,
			u"assistant-sort-titles"_q, [=] { answer(true, false); });
		AddButton(inner, Text("No thanks", "Не надо"), st::hqAiLightButton,
			u"assistant-deny"_q, [=] { answer(false, false); });
		return;
	}
	const auto many = groups.size() > 1;
	const auto choosing = preview || many;
	const auto global = ranges::contains(groups, nullptr, &Group::history);
	const auto allPublic = !global && std::all_of(groups.begin(), groups.end(), [](const Group &group) {
		return PublicChannel(group.history) && Allowed(group.history);
	});
	auto list = inner;
	if (preview) {
		const auto n = int(groups.size());
		const auto one = n % 10 == 1 && n % 100 != 11;
		const auto chats = (Ayu::UseRussian() ? one ? u"%1 чате"_q : u"%1 чатах"_q
			: n == 1 ? u"%1 chat"_q : u"%1 chats"_q).arg(n);
		const auto count = std::max_element(reads.begin(), reads.end(), [](const auto &a, const auto &b) {
			return a.limit < b.limit;
		})->limit;
		const auto varied = std::any_of(reads.begin(), reads.end(), [=](const auto &read) {
			return read.limit != count;
		});
		const auto title = varied
			? Text("Look at up to %1 recent messages in %2?",
				"Посмотреть до %1 последних сообщений в %2?").arg(count).arg(chats)
			: count == 1
			? Text("Look at the last message in %1?", "Посмотреть последнее сообщение в %1?")
				.arg(chats)
			: Text("Look at the last %1 messages in %2?", count < 5
				? "Посмотреть последние %1 сообщения в %2?"
				: "Посмотреть последние %1 сообщений в %2?").arg(count).arg(chats);
		label(inner, tr::bold(title), false);
		const auto wrap = inner->add(object_ptr<Ui::SlideWrap<Ui::VerticalLayout>>(
			inner, object_ptr<Ui::VerticalLayout>(inner)), style::al_justify);
		list = wrap->entity();
		wrap->toggle(false, anim::type::instant);
		AddButton(inner, Text("Show chats", "Показать чаты"), st::hqAiLightButton,
			u"assistant-preview-chats"_q, [=] {
				wrap->toggle(!wrap->toggled(), anim::type::normal);
			});
	} else if (many) {
		label(inner, tr::bold(Text("What can I read?", "Что можно прочитать?")), false);
	}
	for (const auto &group : groups) {
		const auto queries = group.queries.join(u", "_q);
		const auto title = preview ? Name(group.history)
			: !group.history
			? Text("Search all chats for %1?", "Искать %1 во всех чатах?").arg(queries)
			: group.read
			? Text("Read “%1”?", "Прочитать «%1»?").arg(Name(group.history))
			: Text("Search for %1 in “%2”?", "Искать %1 в «%2»?").arg(queries, Name(group.history));
		const auto photo = group.history && Allowed(group.history)
			? Ui::CreateChild<Ui::UserpicButton>(list, group.history->peer, st::previewUserpic)
			: nullptr;
		const auto inset = photo ? photo->width() + st::boxLittleSkip : 0;
		auto row = static_cast<Ui::RpWidget*>(nullptr);
		if (choosing) {
			const auto selected = group.selected;
			const auto check = list->add(object_ptr<Ui::Checkbox>(list,
				rpl::single(title), selected->current()), QMargins(inset, st::boxLittleSkip, 0, 0),
				style::al_justify);
			check->checkedChanges() | rpl::on_next([=](bool value) {
				*selected = value;
			}, check->lifetime());
			selected->changes() | rpl::on_next([=](bool value) {
				check->setChecked(value, Ui::Checkbox::NotifyAboutChange::DontNotify);
			}, check->lifetime());
			check->setAllowTextLines(0);
			check->setObjectName(preview ? u"assistant-preview-chat"_q : u"assistant-read-chat"_q);
			row = check;
		} else {
			row = label(list, tr::bold(title), false, inset);
		}
		if (!preview) {
			label(list, { group.details.join('\n') }, true, inset + (choosing
				? st::defaultCheckbox.textPosition.x() + st::defaultCheck.diameter : 0));
		}
		if (photo) {
			row->setMinimumHeight(photo->height());
			photo->setAttribute(Qt::WA_TransparentForMouseEvents);
			photo->show();
			photo->raise();
			row->geometryValue() | rpl::on_next([=](QRect rect) {
				photo->move(0, rect.y());
			}, photo->lifetime());
		}
	}
	label(inner, { preview
		? Text("Permission is only for this preview. Reading a chat asks separately.",
			"Разрешение только на этот просмотр. Для чтения чата спрошу отдельно.")
		: global
		? Text("Only matching messages are shared. Access lasts until the end of this conversation.",
			"Уйдут только найденные сообщения. Разрешение действует до конца этого разговора.")
		: Text("Access lasts until the end of this conversation.",
			"Разрешение действует до конца этого разговора.") }, true);
	const auto allow = [=](bool remember, bool alwaysPublic = false) {
		auto chosen = std::vector<History*>();
		for (const auto &group : groups) {
			if (group.selected->current()) {
				chosen.push_back(group.history);
			}
		}
		if (reads != _dialog->pendingReads()) {
			return;
		} else if (chosen.empty()) {
			controller()->showToast(Text("Select at least one chat.", "Выберите хотя бы один чат."));
			return;
		}
		_dialog->approve(chosen, remember, alwaysPublic);
	};
	AddButton(inner, Text("Allow", "Разрешить"), st::hqAiButton,
		u"assistant-allow"_q, [=] { allow(false); });
	if (!preview && (many || !global)) {
		AddButton(inner, many
			? Text("Always for selected chats", "Всегда для выбранных чатов")
			: Text("Always for this chat", "Всегда для этого чата"),
			st::hqAiLightButton, u"assistant-always"_q, [=] { allow(true); });
	}
	if (allPublic) {
		AddButton(inner, Text("Always for public channels", "Всегда для открытых каналов"),
			st::hqAiLightButton, u"assistant-public-channels"_q, [=] { allow(false, true); });
	}
	AddButton(inner, Text("No", "Нет"), st::hqAiLightButton,
		u"assistant-deny"_q, [=] {
			if (reads == _dialog->pendingReads()) {
				_dialog->approve({});
			}
		});
}

void Chat::scheduleVisible() {
	if (std::exchange(_scheduled, true)) {
		return;
	}
	InvokeQueued(this, [=] {
		_scheduled = false;
		updateVisible();
	});
}

void Chat::updateVisible() {
	if (_layout || !_scroll.height() || _items.empty()) {
		return;
	}
	_layout = true;
	const auto top = (!_follow && _anchor)
		? _anchor->y() + _anchorOffset
		: _scroll.scrollTop();
	const auto h = _scroll.height();
	if (!_follow && !_anchor) {
		for (const auto item : _items) {
			if (item->y() + item->height() > top) {
				_anchor = item;
				_anchorOffset = top - item->y();
				break;
			}
		}
	}
	for (const auto item : _items) {
		item->display(item->y() < top + 2 * h && item->y() + item->height() > top - h,
			false);
	}
	if (_follow) {
		_scroll.scrollToY(_scroll.scrollTopMax());
	} else if (_anchor) {
		_scroll.scrollToY(_anchor->y() + _anchorOffset);
	}
	_messages->setVisibleTopBottom(_scroll.scrollTop(), _scroll.scrollTop() + h);
	_layout = false;
	updateDown();
}

void Chat::updateDown() {
	_down.setVisible(!_voiceBar.isLockPresent()
		&& _scroll.scrollTop() < _scroll.scrollTopMax());
}

void Chat::updateVoice() {
	const auto dictating = !_voiceBar.isHidden();
	const auto status = _voice.status();
	const auto switched = (std::exchange(_dictating, dictating) != dictating);
	if (std::exchange(_speechStatus, status) != status
		|| _speech.isHidden() != status.isEmpty()
		|| _discard.isHidden() != (status.isEmpty() || dictating)
		|| switched) {
		_speech.setText(status);
		_speech.setVisible(!status.isEmpty());
		_discard.setVisible(!status.isEmpty() && !dictating);
		layoutChat();
	}
	updateSend();
	if (switched) {
		const auto focused = window()->focusWidget();
		if (dictating || !focused || Ui::InFocusChain(this)) {
			setInnerFocus();
		}
		_field.setEnabled(!dictating && ChatIntroduced(session().uniqueId()) && Enabled());
	}
	returnUnsent();
}

void Chat::hideVoice() {
	if (_voiceBar.isActive() || !_voiceBar.liveText().isEmpty()) {
		_voice.interrupt(); // The section is leaving, not opening.
		return;
	}
	_voiceBar.dismiss();
	_voiceBar.hideFast();
}

void Chat::append(const QString &text) {
	auto cursor = _field.textCursor();
	cursor.movePosition(QTextCursor::End);
	cursor.insertText(VoiceAddition(_field.getLastText(), text));
	_field.setTextCursor(cursor);
}

void Chat::returnUnsent() {
	// While dictating the field waits for the recognized text,
	// and on sign-out this chat closes together with the field.
	if (_dictating || !Enabled() || SigningIn()
		|| !ChatIntroduced(session().uniqueId())) {
		return;
	}
	auto text = _dialog->takeUnsent();
	if (text.isEmpty()) {
		return;
	}
	if (const auto typed = _field.getTextWithTags().text; !typed.trimmed().isEmpty()) {
		text += '\n' + typed;
	}
	_field.setText(text);
	auto cursor = _field.textCursor();
	cursor.movePosition(QTextCursor::End);
	_field.setTextCursor(cursor);
}

void Chat::updateSend() {
	const auto buttons = ChooseVoiceButtons({
		.content = !_field.getTextWithTags().text.trimmed().isEmpty()
			|| !_dialog->pendingFiles().empty(),
		.busy = _dialog->busy(),
		.available = _voice.available() && _send->isEnabled(),
		.dictating = _dictating,
		.paused = _voiceBar.isListenState(),
	});
	if (_mic.isHidden() == buttons.microphone) {
		_mic.setVisible(buttons.microphone);
		layoutChat();
	}
	using Type = Ui::SendButton::Type;
	_send->setState({ .type = (buttons.send == VoiceSend::Record)
		? Type::Record
		: (buttons.send == VoiceSend::Stop)
		? Type::Stop
		: Type::Send });
}

void Chat::updateCards() {
	const auto &cards = _dialog->cards();
	for (auto i = 0; i < int(cards.size()); ++i) {
		const auto &card = cards[i];
		const auto allowed = [](History *history) { return Allowed(history); };
		const auto available = std::all_of(card.chats.begin(), card.chats.end(), allowed)
			&& std::all_of(card.sources.begin(), card.sources.end(), allowed);
		if (i < int(_cards.size()) && _cards[i].id == card.id
			&& _cards[i].state == card.state && _cards[i].available == available) {
			continue;
		}
		if (i < int(_cards.size())) {
			delete _cards[i].layout;
		} else {
			_cards.emplace_back();
		}
		const auto index = std::clamp(card.entry + 1 + i, 0, _messages->count());
		const auto layout = _messages->insert(index,
			object_ptr<Ui::VerticalLayout>(_messages), style::al_justify);
		_cards[i] = { card.id, card.state, available, layout };
		if (available) {
			AddCard(layout, controller(), _dialog, card);
		} else {
			auto hidden = card;
			hidden.detail.clear();
			hidden.text.clear();
			hidden.lines.clear();
			hidden.files.clear();
			hidden.undo = {};
			hidden.args = {};
			hidden.snapshot = {};
			if (hidden.state == ActionState::Waiting) {
				hidden.state = ActionState::Expired;
			}
			AddCard(layout, controller(), _dialog, hidden);
		}
		layout->show();
	}
	while (_cards.size() > cards.size()) {
		delete _cards.back().layout;
		_cards.pop_back();
	}
}

void Chat::updateWaiting() {
	while (!_waitingItems.empty() && !_waitingItems.back()->matches()) {
		delete _waitingItems.back();
		_waitingItems.pop_back();
	}
	for (auto i = int(_waitingItems.size()); i < int(_dialog->queued().size()); ++i) {
		const auto margin = QMargins(0, st::msgMargin.top(), 0, st::msgMargin.bottom());
		_waitingItems.push_back(_waiting->add(object_ptr<ChatRow>(
			_waiting, controller(), _dialog, i, nullptr, true), margin, style::al_justify));
	}
	for (const auto item : _waitingItems) {
		item->display(true, true);
	}
}

void Chat::refresh(bool force) {
	const auto &entries = _dialog->entries();
	const auto changed = (_current != _dialog->conversationId());
	const auto recap = std::exchange(_recap, _dialog->recap());
	// A finished recap opens by itself, it must not take the dictation away.
	if (!Enabled() || SigningIn()) {
		_voice.cancel();
	} else if (changed && (!recap || _recap)) {
		_voice.interrupt();
	}
	if (changed || force) {
		_jump.stop();
		_current = _dialog->conversationId();
		if (ChatInFocus(&session())) {
			ClearDialogNotification(&session(), _current);
		}
		_items.clear();
		_cards.clear();
		_messages->clear();
		_waitingItems.clear();
		_waiting->clear();
		_follow |= changed;
	}
	const auto follow = _follow;
	const auto position = _scroll.scrollTop();
	const auto busy = _dialog->busy();
	const auto progress = _dialog->progress();
	if (std::exchange(_working, busy) != busy) {
		if (busy) {
			_typing.start(Api::SendProgressType::Typing);
			_repaint.start();
		} else {
			_repaint.stop();
		}
	}
	while (_rows->count() > 2) {
		delete _rows->widgetAt(1).get();
	}
	while (!_items.empty() && !_items.back()->matches()) {
		delete _items.back();
		_items.pop_back();
	}
	if (entries.empty() && _dialog->queued().empty() && Enabled()) {
		addWelcome();
	}
	if (!_items.empty() && _items.size() < entries.size()
		&& !entries[_items.size() - 1].mine) {
		_items.back()->display(true, true);
		_items.back()->resizeToWidth(_messages->width());
	}
	for (auto i = int(_items.size()); i < int(entries.size()); ++i) {
		const auto margin = QMargins(0, st::msgMargin.top(), 0, st::msgMargin.bottom());
		_items.push_back(_messages->add(object_ptr<ChatRow>(
			_messages, controller(), _dialog, i, [=](QString text) {
				_field.setText(text);
				_field.setFocus();
				_follow = true;
			}), margin, style::al_justify));
	}
	updateCards();
	updateWaiting();
	if (!_items.empty() && (follow
		|| _items.back()->y() < position + 2 * _scroll.height())) {
		_items.back()->display(true, true);
	}
	if (!_dialog->pendingReads().empty()) {
		addReads();
	} else if (!busy) {
		if (_dialog->failed()) {
			auto text = ErrorText(_dialog->failure());
			if (const auto code = ErrorCode(_dialog->failure()); !code.isEmpty()) {
				text += '\n' + Text("Code: %1", "Код: %1").arg(code);
			}
			if (MascotEnabled()) {
				AddMascotError(bubble(style::al_left), text);
			} else {
				notice(text);
			}
			action(Text("Retry", "Повторить"), [=] { _dialog->retry(); });
		} else if (_dialog->canContinue()) {
			notice(progress);
			action(Text("Continue", "Продолжить"), [=] { _dialog->continueRun(); });
			action(Text("Stop", "Остановить"), [=] { _dialog->stop(); });
		} else if (_dialog->unanswered()) {
			notice(progress.isEmpty() ? Text("Stopped", "Остановлено") : progress);
			action(Text("Retry", "Повторить"), [=] { _dialog->continueRun(); });
		} else {
			notice(progress);
		}
	}
	const auto ready = ChatIntroduced(session().uniqueId()) && Enabled();
	_field.setEnabled(ready && !_dictating);
	_menu.setEnabled(Enabled() && !SigningIn());
	_send->setEnabled(ready);
	updateVoice();
	_attach.setEnabled(ready);
	_files->setFiles(_dialog->pendingFiles(), [=](QString id) {
		_dialog->removeFile(id);
	});
	if (!busy || force || changed || _attached != _dialog->attachments()) {
		_attached = _dialog->attachments();
		for (const auto chip : base::take(_chips)) {
			delete chip;
		}
		for (const auto history : _attached) {
			const auto text = st::normalFont->elided(Name(history), st::msgMinWidth);
			const auto chip = Ui::CreateChild<Ui::RoundButton>(this,
				rpl::single(text + u"  ×"_q), st::defaultTableSmallButton);
			chip->setTextTransform(Ui::RoundButtonTextTransform::NoTransform);
			chip->setClickedCallback([=] {
				InvokeQueued(this, [=] { _dialog->detach(history); });
			});
			_chips.push_back(chip);
		}
	}
	for (auto i = 0; i != int(_chips.size()); ++i) {
		_chips[i]->setEnabled(_dialog->canDetach(_attached[i]));
	}
	const auto limited = _dialog->failed() && _dialog->failure().limit();
	if (!std::exchange(_limitShown, limited) && limited) {
		InvokeQueued(this, [=] {
			if (_dialog->failure().limit()) {
				ShowFailure(controller(), _dialog->failure());
			}
		});
	}
	_follow = follow;
	layoutChat();
	if (!follow) {
		_scroll.scrollToY(position);
	}
}

void Chat::showAttachments() {
	const auto menu = Ui::CreateChild<Ui::PopupMenu>(this, st::popupMenuWithIcons);
	menu->addAction(Text("Chat", "Чат"), crl::guard(this, [=] {
		ShowAttachments(controller());
	}), &st::menuIconChats);
	menu->addAction(Text("Photo", "Фото"), crl::guard(this, [=] {
		pickFiles(true);
	}), &st::menuIconPhoto);
	menu->addAction(Text("File", "Файл"), crl::guard(this, [=] {
		pickFiles(false);
	}), &st::menuIconFile);
	menu->popup(_attach.mapToGlobal(QPoint()));
}

void Chat::pickFiles(bool photo) {
	FileDialog::GetOpenPaths(this, tr::lng_choose_files(tr::now),
		photo ? FileDialog::ImagesFilter() : FileDialog::AllFilesFilter(),
		crl::guard(this, [=](FileDialog::OpenResult &&result) {
			if (!result.remoteContent.isEmpty()) {
				processFile(BytesAttachment(result.paths.value(0), std::move(result.remoteContent),
					photo, _dialog->activeFiles()));
			} else {
				for (const auto &path : result.paths) {
					processFile(LoadAttachment(path, photo, _dialog->activeFiles()));
				}
			}
		}));
}

void Chat::processFile(AttachmentResult result) {
	if (result.error.isEmpty()) {
		_dialog->addFile(std::move(result.value));
		_field.setFocus();
		return;
	}
	controller()->showToast(result.error == u"too_many_files"_q
		? Text("Attach up to 5 files.", "Можно прикрепить до 5 файлов.")
		: result.error == u"file_too_large"_q || result.error == u"total_too_large"_q
		? Text("Up to 10 MB per file and 20 MB in total.",
			"До 10 МБ на файл и до 20 МБ в сумме.")
		: result.error == u"file_unavailable"_q
		? Text("Could not open the file.", "Не удалось открыть файл.")
		: Text("The assistant cannot read this kind of file.",
			"Такой файл помощник прочитать не сможет"));
}

bool Chat::acceptMime(const QMimeData *data, bool insert) {
	if (!_attach.isEnabled()) {
		return false;
	}
	auto local = false;
	for (const auto &url : data->urls()) {
		if (!url.isLocalFile()) {
			continue;
		}
		local = true;
		if (insert) {
			const auto path = url.toLocalFile();
			const auto suffix = QFileInfo(path).suffix().toLower();
			const auto photo = QStringList{ u"jpg"_q, u"jpeg"_q, u"png"_q, u"webp"_q,
				u"heic"_q, u"bmp"_q, u"gif"_q }.contains(suffix);
			processFile(LoadAttachment(path, photo, _dialog->activeFiles()));
		}
	}
	if (!local && data->hasImage() && insert) {
		processFile(ImageAttachment(qvariant_cast<QImage>(data->imageData()),
			_dialog->activeFiles()));
	}
	return local || data->hasImage();
}

void Chat::dragEnterEvent(QDragEnterEvent *event) {
	if (acceptMime(event->mimeData(), false)) {
		event->setDropAction(Qt::CopyAction);
		event->accept();
	}
}

void Chat::dropEvent(QDropEvent *event) {
	if (acceptMime(event->mimeData(), true)) {
		event->setDropAction(Qt::CopyAction);
		event->accept();
	}
}

void Chat::showMenu() {
	const auto menu = Ui::CreateChild<Ui::PopupMenu>(this, st::popupMenuWithIcons);
	menu->addAction(Text("New conversation", "Новый разговор"), crl::guard(this, [=] {
		_dialog->newConversation();
	}), &st::menuIconEdit);
	menu->addAction(Text("Conversations", "Разговоры"), crl::guard(this, [=] {
		showConversations();
	}), &st::menuIconChats);
	menu->addAction(Text("Digests", "Сводки"), crl::guard(this, [=] {
		ShowDigests(controller());
	}), &st::menuIconSchedule);
	menu->addAction(Text("Permissions", "Разрешения"), crl::guard(this, [=] {
		ShowPermissions(controller());
	}), &st::menuIconPermissions);
	menu->addAction(Text("Mascot", "Маскот"), crl::guard(this, [=] {
		ShowMascots(controller());
	}), &st::menuIconEmoji);
	menu->addAction(Text("Model and reasoning", "Модель и размышления"), crl::guard(this, [=] {
		ShowEffort(controller());
	}), &st::menuIconAiPrompt);
	menu->addAction(Text("Settings", "Настройки"), crl::guard(this, [=] {
		ShowSettings(controller());
	}), &st::menuIconSettings);
	menu->popup(mapToGlobal(QPoint(width() - st::msgMargin.left(),
		st::topBarMenuPosition.y())));
}

void Chat::showConversations() {
	const auto dialog = _dialog;
	const auto window = controller();
	window->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Conversations", "Разговоры")));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		const auto list = dialog->conversations();
		if (list.empty()) {
			AddParagraph(rows, Text("No conversations yet", "Пока нет разговоров"));
		}
		for (const auto &item : list) {
			const auto id = item.id;
			AddLine(rows, {
				.title = item.title,
				.detail = item.time.isValid()
					? langDateTime(item.time) : QString(),
				.icon = &st::menuIconChatBubble,
				.action = &st::menuIconDelete,
				.actionName = Text("Delete", "Удалить"),
				.onAction = [=](not_null<Ui::RpWidget*>) {
					dialog->removeConversation(id);
					box->closeBox();
				},
			}, [=] {
				dialog->selectConversation(id);
				box->closeBox();
			});
		}
		ProviderChanges() | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
		Changes() | rpl::on_next([=] {
			if (!Enabled() || SigningIn()) {
				box->closeBox();
			}
		}, box->lifetime());
		if (!list.empty()) {
			box->addLeftButton(rpl::single(Text("Delete all", "Удалить все")), [=] {
				window->show(Ui::MakeConfirmBox({
					.text = Text("Delete all conversations?", "Удалить все разговоры?"),
					.confirmed = crl::guard(dialog, [=] { dialog->clearConversations(); }),
					.confirmText = Text("Delete", "Удалить"),
				}));
			});
		}
		box->addButton(rpl::single(Text("Close", "Закрыть")), [=] {
			box->closeBox();
		});
	}));
}

object_ptr<Window::SectionWidget> ChatMemento::createWidget(
		QWidget *parent,
		not_null<Window::SessionController*> controller,
		Window::Column column,
		const QRect &geometry) {
	if (column == Window::Column::Third) {
		return nullptr;
	}
	auto result = object_ptr<Chat>(parent, controller);
	result->setGeometry(geometry);
	if (!Enabled() || SigningIn()) {
		InvokeQueued(result.data(), [=] { controller->showBackFromStack(); });
	}
	return result;
}

} // namespace

void ShowChat(not_null<Window::SessionController*> controller, History *attach) {
	if (Enabled() && !SigningIn() && (!attach || Allowed(attach))) {
		if (attach) {
			const auto dialog = AssistantDialog(&controller->session());
			dialog->attach(attach);
			if (!ranges::contains(dialog->attachments(), attach)) {
				controller->showToast(
					Text("Attach up to 10 chats.", "Можно прикрепить до 10 чатов."));
			}
		}
		controller->showSection(std::make_shared<ChatMemento>());
	}
}

bool ChatInFocus(not_null<Main::Session*> session) {
	return ranges::any_of(OpenChats, [&](const auto &entry) {
		const auto &[widget, owner] = entry;
		return (owner == session)
			&& widget->isVisible()
			&& !widget->window()->isMinimized()
			&& widget->window()->isActiveWindow();
	});
}

} // namespace HqAi
