#pragma once

#include "ayu/ai/hq_ai_file_types.h"
#include "ui/rp_widget.h"

namespace Ui {
class FlatLabel;
class IconButton;
} // namespace Ui

namespace HqAi {

class FileStrip final : public Ui::RpWidget {
public:
	explicit FileStrip(QWidget *parent, bool sent = false);
	void setFiles(
		const std::vector<FileAttachment> &files,
		Fn<void(QString)> remove);

private:
	struct Row {
		QString id;
		Ui::RpWidget *widget = nullptr;
		Ui::RpWidget *preview = nullptr;
		Ui::FlatLabel *name = nullptr;
		Ui::FlatLabel *status = nullptr;
		Ui::IconButton *remove = nullptr;
		bool available = false;
	};

	int resizeGetHeight(int width) override;

	std::vector<Row> _rows;
	Fn<void(QString)> _remove;
	Ui::FlatLabel *const _notice;
	const bool _sent;

};

} // namespace HqAi
