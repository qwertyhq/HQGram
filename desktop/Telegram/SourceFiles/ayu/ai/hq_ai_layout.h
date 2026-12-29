#pragma once

#include "ui/rp_widget.h"
#include "ui/style/style_core_types.h"
#include "ui/wrap/vertical_layout.h"

namespace Ui {
class AbstractButton;
class FlatLabel;
class GenericBox;
class RoundButton;
class SettingsButton;
} // namespace Ui

namespace HqAi {

// One look for every assistant window: rows of the native settings,
// all text in one column, explanations between the groups.

struct Line {
	QString title;
	QString detail;
	const style::icon *icon = nullptr;
	std::optional<bool> radio;
	const style::icon *action = nullptr;
	QString actionName;
	Fn<void(not_null<Ui::RpWidget*>)> onAction;
};

// Takes the whole width right away, also when the window is already open.
template <typename Widget>
not_null<Widget*> AddWide(
		not_null<Ui::VerticalLayout*> rows,
		object_ptr<Widget> widget,
		const style::margins &margin = style::margins()) {
	const auto result = rows->add(std::move(widget), margin, style::al_justify);
	const auto width = rows->width() - margin.left() - margin.right();
	if (width > 0) {
		result->resizeToWidth(width);
	}
	return result;
}

[[nodiscard]] not_null<Ui::VerticalLayout*> AddRows(
	not_null<Ui::GenericBox*> box);
void AddHeader(not_null<Ui::VerticalLayout*> rows, const QString &text);
void AddGap(not_null<Ui::VerticalLayout*> rows);
not_null<Ui::FlatLabel*> AddNote(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text);
not_null<Ui::FlatLabel*> AddParagraph(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text);
not_null<Ui::FlatLabel*> AddQuiet(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text);
not_null<Ui::FlatLabel*> AddDetail(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text);

// Takes no place while the text is empty.
[[nodiscard]] Fn<void(QString)> AddNotice(
	not_null<Ui::VerticalLayout*> rows,
	bool belowIcon = false);

// The callbacks may clear the rows, a button never dies in its own click.
not_null<Ui::SettingsButton*> AddLine(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text,
	const style::icon *icon,
	Fn<void()> callback,
	const QString &value = QString());
not_null<Ui::SettingsButton*> AddDangerLine(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text,
	const style::icon *icon,
	Fn<void()> callback);
not_null<Ui::SettingsButton*> AddSwitch(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text,
	const style::icon *icon,
	bool enabled,
	Fn<void(bool)> callback);
not_null<Ui::AbstractButton*> AddLine(
	not_null<Ui::VerticalLayout*> rows,
	Line line,
	Fn<void()> callback);
not_null<Ui::RoundButton*> AddMainButton(
	not_null<Ui::VerticalLayout*> rows,
	const QString &text,
	Fn<void()> callback);

} // namespace HqAi
