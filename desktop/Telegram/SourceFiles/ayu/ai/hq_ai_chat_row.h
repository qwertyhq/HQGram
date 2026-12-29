#pragma once

#include "ui/rp_widget.h"

#include <QtCore/QDateTime>

namespace Window { class SessionController; }
namespace Ui {
class FlatLabel;
class IconButton;
} // namespace Ui

namespace HqAi {

class Dialog;
class Document;
class FileStrip;
struct DialogEntry;

void PaintChatBubble(
	QPainter &p,
	not_null<Window::SessionController*> controller,
	QRect rect,
	int width,
	bool mine = false);

class ChatRow final : public Ui::RpWidget {
public:
	ChatRow(
		QWidget *parent,
		not_null<Window::SessionController*> controller,
		Dialog *dialog,
		int index,
		Fn<void(QString)> edit,
		bool queued = false);

	void display(bool visible, bool refresh);
	bool matches() const;

private:
	void visibleTopBottomUpdated(int top, int bottom) override;
	void paintEvent(QPaintEvent *) override;
	int resizeGetHeight(int width) override;
	const DialogEntry &entry() const;
	void addNote();
	void open(QString url);
	void render();

	const not_null<Window::SessionController*> _controller;
	Dialog *const _dialog;
	const int _index;
	const bool _queued;
	int _fileCount;
	const bool _mine;
	const QDateTime _time;
	const bool _date;
	const Fn<void(QString)> _edit;
	Ui::FlatLabel *_label = nullptr;
	Document *_document = nullptr;
	FileStrip *_files = nullptr;
	Ui::FlatLabel *_note = nullptr;
	Ui::IconButton *_remove = nullptr;
	int _cached = 0;
	QRect _bubble;
	QRect _noteRect;
};

} // namespace HqAi
