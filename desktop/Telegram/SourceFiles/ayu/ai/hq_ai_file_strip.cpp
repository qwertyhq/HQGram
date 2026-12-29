#include "ayu/ai/hq_ai_file_strip.h"

#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_endpoints.h"
#include "base/invoke_queued.h"
#include "ui/painter.h"
#include "ui/text/format_values.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/labels.h"
#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_chat.h"
#include "styles/style_chat_helpers.h"
#include "styles/style_menu_icons.h"

#include <QtGui/QImage>

namespace HqAi {

FileStrip::FileStrip(QWidget *parent, bool sent)
: RpWidget(parent)
, _notice(Ui::CreateChild<Ui::FlatLabel>(this,
	QString(),
	st::hqAiSubText))
, _sent(sent) {
	setObjectName(u"assistant-files"_q);
	_notice->hide();
	if (_sent) {
		_notice->setTextColorOverride(st::msgOutDateFg->c);
	}
}

void FileStrip::setFiles(
		const std::vector<FileAttachment> &files,
		Fn<void(QString)> remove) {
	_remove = std::move(remove);
	_notice->setText(Text("Files are sent to %1 with every question in this conversation.",
		"Файл уходит в %1 с каждым вопросом этого разговора").arg(Recipient(ActiveProvider())));
	const auto same = files.size() == _rows.size()
		&& std::equal(files.begin(), files.end(), _rows.begin(), [](
				const FileAttachment &file,
				const Row &row) {
			return file.id == row.id && (!file.data.isEmpty() == row.available);
		});
	if (same) {
		return;
	}
	for (const auto &row : _rows) {
		delete row.widget;
	}
	_rows.clear();
	for (const auto &file : files) {
		auto row = Row();
		row.id = file.id;
		row.available = !file.data.isEmpty();
		row.widget = Ui::CreateChild<Ui::RpWidget>(this);
		row.widget->setObjectName(u"assistant-file-"_q + file.id);
		row.preview = Ui::CreateChild<Ui::RpWidget>(row.widget);
		row.preview->resize(st::inlineFileSize, st::inlineFileSize);
		row.preview->setAttribute(Qt::WA_TransparentForMouseEvents);
		row.preview->paintRequest() | rpl::on_next([
				preview = row.preview,
				image = file.thumbnail] {
			auto p = QPainter(preview);
			if (image && !image->isNull()) {
				const auto size = image->size().scaled(preview->size(), Qt::KeepAspectRatio);
				const auto at = QPoint((preview->width() - size.width()) / 2,
					(preview->height() - size.height()) / 2);
				p.setRenderHint(QPainter::SmoothPixmapTransform);
				p.drawImage(QRect(at, size), *image);
			} else {
				st::menuIconFile.paintInCenter(p, preview->rect());
			}
		}, row.preview->lifetime());
		row.name = Ui::CreateChild<Ui::FlatLabel>(row.widget, file.name, st::hqAiText);
		row.name->setBreakEverywhere(true);
		row.name->setSelectable(true);
		row.name->setContextCopyText(Text("Copy", "Копировать"));
		row.status = Ui::CreateChild<Ui::FlatLabel>(row.widget,
			Ui::FormatSizeText(file.size) + (row.available ? QString()
				: Text(" · Attach again", " · Прикрепите снова")), st::hqAiSubText);
		if (_sent) {
			row.name->setTextColorOverride(st::historyTextOutFg->c);
			row.status->setTextColorOverride(st::msgOutDateFg->c);
		}
		row.remove = Ui::CreateChild<Ui::IconButton>(row.widget, st::historyReplyCancel);
		row.remove->setObjectName(u"assistant-file-remove"_q);
		row.remove->setAccessibleName(Text("Remove attachment", "Убрать вложение")
			+ u" "_q + file.name);
		row.remove->setClickedCallback([=, id = row.id] {
			InvokeQueued(this, [=] {
				if (const auto remove = _remove) {
					remove(id);
				}
			});
		});
		row.widget->show();
		row.preview->show();
		row.name->show();
		row.status->show();
		row.remove->setVisible(bool(_remove));
		_rows.push_back(row);
	}
	_notice->setVisible(!_sent && std::any_of(_rows.begin(), _rows.end(), [](const Row &row) {
		return row.available;
	}));
	resizeToWidth(width());
}

int FileStrip::resizeGetHeight(int width) {
	const auto skip = st::boxLittleSkip;
	auto y = 0;
	for (const auto &row : _rows) {
		const auto textLeft = row.preview->width() + skip;
		const auto textWidth = std::max(width - textLeft - (_remove ? row.remove->width() : 0), 1);
		row.name->resizeToWidth(textWidth);
		row.status->resizeToWidth(textWidth);
		const auto rowHeight = std::max({ row.preview->height(), row.remove->height(),
			row.name->height() + row.status->height() });
		row.widget->setGeometry(0, y, width, rowHeight);
		row.preview->moveToLeft(0, (rowHeight - row.preview->height()) / 2);
		row.name->moveToLeft(textLeft, 0);
		row.status->moveToLeft(textLeft, row.name->height());
		row.remove->moveToRight(0, 0);
		y += rowHeight + skip;
	}
	if (!_notice->isHidden()) {
		_notice->resizeToWidth(width);
		_notice->moveToLeft(0, y);
		return y + _notice->height();
	}
	return _rows.empty() ? 0 : y - skip;
}

} // namespace HqAi
