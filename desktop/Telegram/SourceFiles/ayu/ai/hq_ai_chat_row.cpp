#include "ayu/ai/hq_ai_chat_row.h"

#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_document.h"
#include "ayu/ai/hq_ai_file_strip.h"
#include "ayu/ai/hq_ai_markdown.h"
#include "ayu/ai/hq_ai_share.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/invoke_queued.h"
#include "core/click_handler_types.h"
#include "history/history.h"
#include "history/view/history_view_service_message.h"
#include "ui/chat/message_bubble.h"
#include "ui/painter.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/popup_menu.h"
#include "window/window_session_controller.h"
#include "styles/style_ayu_styles.h"
#include "styles/style_chat.h"
#include "styles/style_iv.h"
#include "styles/style_menu_icons.h"
#include "styles/style_widgets.h"

#include <QtGui/QClipboard>
#include <QtGui/QGuiApplication>

#include <set>

namespace HqAi {
namespace {

const DialogEntry &Entry(Dialog *dialog, int index, bool queued) {
	return queued ? dialog->queued()[index].entry : dialog->entries()[index];
}

bool NewDate(Dialog *dialog, int index, bool queued) {
	const auto sent = int(dialog->entries().size());
	if (!index && (!queued || !sent)) {
		return true;
	}
	const auto &previous = index
		? Entry(dialog, index - 1, queued)
		: Entry(dialog, sent - 1, false);
	return previous.time.date() != Entry(dialog, index, queued).time.date();
}

} // namespace

void PaintChatBubble(
		QPainter &p,
		not_null<Window::SessionController*> controller,
		QRect rect,
		int width,
		bool mine) {
	using R = Ui::BubbleCornerRounding;
	Ui::PaintBubble(p, Ui::SimpleBubble{
		.st = controller->chatStyle(),
		.geometry = rect,
		.outerWidth = width,
		.outbg = mine,
		.rounding = { R::Large, R::Large, mine ? R::Large : R::Tail,
			mine ? R::Tail : R::Large },
	});
}

ChatRow::ChatRow(
	QWidget *parent,
	not_null<Window::SessionController*> controller,
	Dialog *dialog,
	int index,
	Fn<void(QString)> edit,
	bool queued)
: RpWidget(parent)
, _controller(controller)
, _dialog(dialog)
, _index(index)
, _queued(queued)
, _fileCount(int(entry().files.size()))
, _mine(entry().mine)
, _time(entry().time)
, _date(NewDate(dialog, index, queued))
, _edit(std::move(edit)) {
	if (_queued) {
		setObjectName(u"assistant-queued"_q);
	}
}

const DialogEntry &ChatRow::entry() const {
	return Entry(_dialog, _index, _queued);
}

bool ChatRow::matches() const {
	if (_queued) {
		const auto &queued = _dialog->queued();
		return _index < int(queued.size()) && queued[_index].entry.time == _time;
	}
	const auto &entries = _dialog->entries();
	return _index < int(entries.size()) && entries[_index].time == _time
		&& entries[_index].mine == _mine;
}

void ChatRow::display(bool visible, bool refresh) {
	if (!visible || !matches()) {
		delete base::take(_label);
		delete base::take(_document);
		delete base::take(_files);
		return;
	}
	if (_queued) {
		addNote();
	}
	const auto count = int(entry().files.size());
	if (_fileCount != count) {
		_fileCount = count;
		delete base::take(_label);
		delete base::take(_files);
	}
	if (_mine && !_label) {
		_label = Ui::CreateChild<Ui::FlatLabel>(this,
			entry().text, st::hqAiText, st::popupMenuWithIcons);
		_label->setSelectable(true);
		_label->setContextCopyText(Text("Copy", "Копировать"));
		_label->setTextColorOverride(st::historyTextOutFg->c);
		if (!_fileCount) {
			_label->setSkipBlock(st::msgDateFont->width(_time.toString(u"HH:mm"_q))
				+ st::msgDateSpace, st::msgDateFont->height);
		}
		_label->setContextMenuHook([=](Ui::FlatLabel::ContextMenuRequest request) {
			const auto &selection = request.selection;
			const auto part = request.uponSelection && !request.fullSelection
				&& !selection.empty();
			const auto full = _label->accessibilityName();
			const auto text = part
				? full.mid(selection.from, selection.to - selection.from) : full;
			request.menu->addAction(part
				? Text("Copy selected", "Копировать выделенное")
				: Text("Copy", "Копировать"), [=] {
					QGuiApplication::clipboard()->setText(text);
				}, &st::menuIconCopy);
			if (!_queued && _dialog->editable()) {
				request.menu->addAction(Text("Edit", "Изменить"), crl::guard(this, [=] {
					if (matches() && _dialog->editable()) {
						_edit(_dialog->edit(_index));
					}
				}), &st::menuIconEdit);
			}
		});
		_label->setVisible(!entry().text.isEmpty());
		if (_fileCount) {
			_files = Ui::CreateChild<FileStrip>(this, true);
			_files->setFiles(entry().files, [=](QString id) {
				_dialog->removeFile(std::move(id));
			});
			_files->show();
		}
	} else if (!_mine && !_document) {
		_document = Ui::CreateChild<Document>(this);
		_document->setLinkCallback([=](QString url) { open(url); });
		_document->setMenuCallback([=](not_null<Ui::PopupMenu*> menu) {
			const auto doc = _document;
			const auto add = [&](QString title, Fn<void()> action, const style::icon &icon) {
				menu->addAction(title, crl::guard(doc, std::move(action)), &icon);
			};
			if (doc->formattedText().empty()) {
				add(Text("Select", "Выделить"), [=] { doc->selectAll(); }, st::menuIconSelect);
				return;
			}
			add(Text("Copy", "Копировать"), [=] { doc->copy(); }, st::menuIconCopy);
			add(Text("Select", "Выделить"), [=] { doc->selectAll(); }, st::menuIconSelect);
			add(Text("Forward", "Переслать"), [=] {
				ShareAnswer(_controller, doc->formattedText(), false);
			}, st::menuIconForward);
			add(Text("Save to Saved Messages", "В Избранное"), [=] {
				ShareAnswer(_controller, doc->formattedText(), true);
			}, st::menuIconSavedMessages);
			if (_dialog->editable()) {
				add(Text("Try again", "Ещё раз"), [=] {
					if (matches() && _dialog->editable()) {
						_dialog->regenerate(_index);
					}
				}, st::menuIconRestore);
			}
		});
		_document->heightValue() | rpl::skip(1) | rpl::on_next([=] {
			InvokeQueued(this, [=] { resizeToWidth(width()); });
		}, _document->lifetime());
		_document->show();
		render();
	} else {
		if (_document && refresh) {
			render();
		}
		return;
	}
	resizeToWidth(width());
	update();
}

void ChatRow::addNote() {
	if (!_note) {
		_note = Ui::CreateChild<Ui::FlatLabel>(this, QString(), st::hqAiQueuedNote);
		_remove = Ui::CreateChild<Ui::IconButton>(this, st::hqAiQueuedRemove);
		_remove->setObjectName(u"assistant-queued-remove"_q);
		_remove->setAccessibleName(Text("Do not send this message", "Не отправлять это сообщение"));
		_remove->setClickedCallback([=] {
			InvokeQueued(this, [=] {
				if (matches()) {
					_dialog->removeQueued(_index);
				}
			});
		});
		_note->show();
		_remove->show();
	}
	const auto text = _dialog->busy()
		? Text("Will use it at the next step", "Учту на следующем шаге")
		: Text("Will send it when you press “Retry”", "Отправлю, когда нажмёте «Повторить»");
	if (_note->accessibilityName() != text) {
		_note->setText(text);
		update();
	}
}

void ChatRow::visibleTopBottomUpdated(int top, int bottom) {
	setChildVisibleTopBottom(_document, top, bottom);
}

void ChatRow::open(QString url) {
	if (!matches()) {
		return;
	}
	const auto &labels = _dialog->labels();
	auto history = static_cast<History*>(nullptr);
	auto id = MsgId(ShowAtUnreadMsgId);
	if (url.startsWith(u"hq-ai-message:"_q)) {
		const auto n = url.section(':', 1).toInt();
		if (n > 0 && n <= int(labels.messages.size())) {
			history = labels.messages[n - 1].first;
			id = MsgId(labels.messages[n - 1].second);
		}
	} else if (url.startsWith(u"hq-ai-chat:c"_q)) {
		history = labels.history(url.section(':', 1));
	} else if (_dialog->allowedUrls().contains(url)) {
		HiddenUrlClickHandler::Open(url);
		return;
	}
	if (history && Allowed(history)) {
		_controller->showPeerHistory(history->peer, Window::SectionShow::Way::Forward, id);
	}
}

void ChatRow::render() {
	const auto &entry = _dialog->entries()[_index];
	const auto &labels = _dialog->labels();
	auto data = MarkdownInput();
	data.text = entry.text;
	data.timeline = entry.timeline;
	data.streaming = _dialog->answering(_index);
	data.thinking = data.streaming && data.text.trimmed().isEmpty();
	data.allowedUrls = _dialog->allowedUrls();
	data.messageCount = int(labels.messages.size());
	for (const auto history : labels.chats) {
		data.chatNames.push_back(Allowed(history)
			? ChatTitle(history, Ayu::UseRussian()) : QString());
	}
	if (data.thinking) {
		data.heading = _dialog->progress();
		if (data.heading.isEmpty() || data.heading == Text("Thinking…", "Думаю…")) {
			data.heading = Text("Reasoning", "Размышления");
		}
	} else if (!data.timeline.empty()) {
		data.heading = entry.seconds
			? (entry.seconds < 60)
			? Text("Thought for %1 s", "Думал %1 с").arg(entry.seconds)
			: Text("Thought for %1 min %2 s", "Думал %1 мин %2 с").arg(
				entry.seconds / 60).arg(entry.seconds % 60)
			: Text("Reasoning", "Размышления");
		auto chats = std::set<History*>();
		auto total = 0;
		for (const auto &step : _dialog->steps()) {
			if (step.entry == _index - 1) {
				chats.insert(step.history);
				total += step.count;
			}
		}
		if (const auto n = int(chats.size())) {
			const auto few = n % 10 >= 2 && n % 10 <= 4 && n / 10 % 10 != 1;
			const auto one = n % 10 == 1 && n / 10 % 10 != 1;
			data.heading += u" · "_q + (Ayu::UseRussian()
				? (one ? u"%1 чат"_q : few ? u"%1 чата"_q : u"%1 чатов"_q)
				: (n == 1 ? u"%1 chat"_q : u"%1 chats"_q)).arg(n)
				+ u" · "_q + MessageCount(total, Ayu::UseRussian());
		}
	}
	_document->setData(std::move(data));
}

int ChatRow::resizeGetHeight(int width) {
	if (_mine && matches()) {
		const auto &entry = this->entry();
		if (entry.text.isEmpty() && entry.files.empty()) {
			return 0;
		}
	}
	if (!_mine && matches() && !_dialog->answering(_index)) {
		const auto &entry = this->entry();
		if (entry.text.isEmpty() && entry.timeline.empty()) {
			return 0;
		}
	}
	const auto &p = st::msgPadding;
	if (!_label && !_document) {
		return _cached ? _cached : (p.top() + p.bottom() + st::normalFont->height)
			* (_mine ? 1 : 3);
	}
	const auto top = _date ? st::msgServiceFont->height
		+ st::msgServicePadding.top() + st::msgServicePadding.bottom()
		+ st::msgServiceMargin.top() + st::msgServiceMargin.bottom() : 0;
	const auto side = st::msgMargin.left();
	const auto available = std::max(width - 2 * side, 1);
	const auto w = _files ? std::min(available, st::msgMaxWidth)
		: _label ? std::min({ available, st::msgMaxWidth,
			_label->textMaxWidth() + p.left() + p.right() })
		: std::min(available,
			st::hqAiMarkdown.pageMaxWidth + p.left() + p.right());
	const auto x = _mine ? width - side - w : side;
	const auto content = _label ? static_cast<Ui::RpWidget*>(_label) : _document;
	content->resizeToWidth(std::max(1, w - p.left() - p.right()));
	content->move(x + p.left(), top + p.top());
	auto contentHeight = content->isHidden() ? 0 : content->height();
	if (_files) {
		const auto skip = contentHeight ? st::msgPadding.top() : 0;
		_files->resizeToWidth(std::max(1, w - p.left() - p.right()));
		_files->move(x + p.left(), top + p.top() + contentHeight + skip);
		contentHeight += skip + _files->height();
	}
	_bubble = QRect(x, top, w, contentHeight + p.top() + p.bottom()
		+ (_mine && !_files ? 0 : st::msgDateFont->height));
	_cached = top + _bubble.height() + st::msgShadow;
	if (_note) {
		const auto &note = st::msgServicePadding;
		_note->resizeToWidth(std::min(_note->textMaxWidth(),
			std::max(available - note.left() - _remove->width(), 1)));
		const auto noteWidth = note.left() + _note->width() + _remove->width();
		_noteRect = QRect(width - side - noteWidth, _cached + st::hqAiQueuedSkip, noteWidth,
			std::max(note.top() + _note->height() + note.bottom(), _remove->height()));
		_note->move(_noteRect.x() + note.left(),
			_noteRect.y() + (_noteRect.height() - _note->height()) / 2);
		_remove->move(_noteRect.x() + noteWidth - _remove->width(),
			_noteRect.y() + (_noteRect.height() - _remove->height()) / 2);
		_cached += st::hqAiQueuedSkip + _noteRect.height();
	}
	return _cached;
}

void ChatRow::paintEvent(QPaintEvent *) {
	if (!_label && !_document) {
		return;
	}
	auto p = QPainter(this);
	if (_date) {
		HistoryView::ServiceMessagePainter::PaintDate(
			p, _controller->chatStyle(), _time, 0, width(), false);
	}
	if (_note) {
		HistoryView::ServiceMessagePainter::PaintBubble(
			p, _controller->chatStyle(), _noteRect);
	}
	PaintChatBubble(p, _controller, _bubble, width(), _mine);
	p.setPen(_mine ? st::msgOutDateFg : st::msgInDateFg);
	p.setFont(st::msgDateFont);
	p.drawText(_bubble.marginsRemoved(st::msgPadding),
		Qt::AlignRight | Qt::AlignBottom, _time.toString(u"HH:mm"_q));
}

} // namespace HqAi
