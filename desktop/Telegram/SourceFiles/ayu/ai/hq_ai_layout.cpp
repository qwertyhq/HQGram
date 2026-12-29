#include "ayu/ai/hq_ai_layout.h"

#include "base/invoke_queued.h"
#include "settings/settings_common.h"
#include "ui/layers/generic_box.h"
#include "ui/vertical_list.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/labels.h"
#include "ui/wrap/slide_wrap.h"
#include "ui/wrap/vertical_layout.h"

#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_layers.h"
#include "styles/style_settings.h"
#include "styles/style_widgets.h"

namespace HqAi {
namespace {

// A native settings row that may have a second line, a radio and a button.
class DetailedLine final : public Ui::RippleButton {
public:
	DetailedLine(QWidget *parent, Line line)
	: RippleButton(parent, st::settingsButton.ripple)
	, _line(std::move(line))
	, _title(this, _line.title, st::hqAiLineTitle)
	, _detail(this, _line.detail, st::hqAiSubText) {
		for (const auto label : { &_title, &_detail }) {
			label->setAttribute(Qt::WA_TransparentForMouseEvents);
			label->show();
		}
		_detail.setVisible(!_line.detail.isEmpty());
		if (_line.radio) {
			_radio = std::make_unique<Ui::RadioView>(
				st::defaultRadio, *_line.radio, [=] { update(); });
		}
		if (_line.action) {
			_action = Ui::CreateChild<Ui::IconButton>(this, st::hqAiLineAction);
			_action->setIconOverride(_line.action, _line.action);
			_action->setAccessibleName(_line.actionName);
			_action->setClickedCallback([=] {
				InvokeQueued(this, [=] { _line.onAction(_action); });
			});
			_action->show();
		}
	}

	QString accessibilityName() override {
		return _line.title;
	}
	QAccessible::Role accessibilityRole() override {
		return _radio ? QAccessible::Role::RadioButton : QAccessible::Role::Button;
	}

protected:
	int resizeGetHeight(int width) override {
		const auto &padding = st::settingsButton.padding;
		const auto left = (_line.icon || _radio)
			? padding.left() : st::settingsButtonNoIcon.padding.left();
		const auto right = _action
			? (_action->width() + st::hqAiLineActionSkip) : padding.right();
		const auto available = std::max(width - left - right, 1);
		auto top = padding.top();
		_title.resizeToWidth(available);
		_title.moveToLeft(left, top, width);
		top += _title.height();
		if (!_line.detail.isEmpty()) {
			_detail.resizeToWidth(available);
			_detail.moveToLeft(left, top + st::hqAiLineDetailSkip, width);
			top += st::hqAiLineDetailSkip + _detail.height();
		}
		const auto height = std::max(top + padding.bottom(),
			padding.top() + st::settingsButton.height + padding.bottom());
		if (_action) {
			_action->moveToRight(st::hqAiLineActionSkip,
				(height - _action->height()) / 2, width);
		}
		return height;
	}

	void paintEvent(QPaintEvent *e) override {
		auto p = QPainter(this);
		const auto over = (isOver() || isDown()) && !isDisabled();
		p.fillRect(e->rect(), over
			? st::settingsButton.textBgOver : st::settingsButton.textBg);
		paintRipple(p, 0, 0);
		if (_radio) {
			const auto size = _radio->getSize();
			_radio->paint(p, st::settingsButton.iconLeft
				+ (st::hqAiLineIconWidth - size.width()) / 2,
				(height() - size.height()) / 2, width());
		} else if (_line.icon) {
			_line.icon->paint(p, st::settingsButton.iconLeft,
				(height() - _line.icon->height()) / 2, width());
		}
	}

private:
	const Line _line;
	Ui::FlatLabel _title;
	Ui::FlatLabel _detail;
	std::unique_ptr<Ui::RadioView> _radio;
	Ui::IconButton *_action = nullptr;

};

not_null<Ui::SettingsButton*> AddButton(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text,
		const QString &value,
		const style::SettingsButton &st,
		const style::icon *icon,
		Fn<void()> callback) {
	const auto result = value.isEmpty()
		? Settings::AddButtonWithIcon(rows, rpl::single(text), st, { icon })
		: Settings::AddButtonWithLabel(rows, rpl::single(text),
			rpl::single(value), st, { icon });
	result->setAllowTextLines(0);
	result->setClickedCallback([=] { InvokeQueued(result, callback); });
	return result;
}

} // namespace

not_null<Ui::VerticalLayout*> AddRows(not_null<Ui::GenericBox*> box) {
	return box->addRow(object_ptr<Ui::VerticalLayout>(box), style::margins());
}

void AddHeader(not_null<Ui::VerticalLayout*> rows, const QString &text) {
	Ui::AddSkip(rows);
	Ui::AddSubsectionTitle(rows, rpl::single(text));
}

void AddGap(not_null<Ui::VerticalLayout*> rows) {
	Ui::AddSkip(rows);
	Ui::AddDivider(rows);
}

not_null<Ui::FlatLabel*> AddNote(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text) {
	Ui::AddSkip(rows);
	return Ui::AddDividerText(rows, rpl::single(text));
}

not_null<Ui::FlatLabel*> AddParagraph(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text) {
	return AddWide(rows, object_ptr<Ui::FlatLabel>(rows, text, st::hqAiText),
		st::hqAiParagraphPadding);
}

not_null<Ui::FlatLabel*> AddQuiet(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text) {
	return AddWide(rows, object_ptr<Ui::FlatLabel>(rows, text, st::hqAiSubText),
		st::hqAiParagraphPadding);
}

not_null<Ui::FlatLabel*> AddDetail(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text) {
	return AddWide(rows, object_ptr<Ui::FlatLabel>(rows, text, st::hqAiSubText),
		st::hqAiDetailPadding);
}

Fn<void(QString)> AddNotice(
		not_null<Ui::VerticalLayout*> rows,
		bool belowIcon) {
	const auto wrap = AddWide(rows, object_ptr<Ui::SlideWrap<Ui::FlatLabel>>(
		rows,
		object_ptr<Ui::FlatLabel>(rows, QString(), st::hqAiSubText),
		belowIcon ? st::hqAiDetailPadding : st::hqAiParagraphPadding)).get();
	wrap->toggle(false, anim::type::instant);
	return crl::guard(wrap, [=](QString text) {
		const auto shown = !text.isEmpty();
		if (shown) {
			wrap->entity()->setText(text);
		}
		wrap->toggle(shown, anim::type::instant);
	});
}

not_null<Ui::SettingsButton*> AddLine(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text,
		const style::icon *icon,
		Fn<void()> callback,
		const QString &value) {
	return AddButton(rows, text, value,
		icon ? st::settingsButton : st::settingsButtonNoIcon,
		icon, std::move(callback));
}

not_null<Ui::SettingsButton*> AddDangerLine(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text,
		const style::icon *icon,
		Fn<void()> callback) {
	return AddButton(rows, text, QString(),
		st::settingsAttentionButtonWithIcon, icon, std::move(callback));
}

not_null<Ui::SettingsButton*> AddSwitch(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text,
		const style::icon *icon,
		bool enabled,
		Fn<void(bool)> callback) {
	const auto result = AddButton(rows, text, QString(),
		icon ? st::settingsButton : st::settingsButtonNoIcon, icon, [] {});
	result->toggleOn(rpl::single(enabled));
	result->toggledChanges() | rpl::on_next([=](bool toggled) {
		InvokeQueued(result, [=] { callback(toggled); });
	}, result->lifetime());
	return result;
}

not_null<Ui::AbstractButton*> AddLine(
		not_null<Ui::VerticalLayout*> rows,
		Line line,
		Fn<void()> callback) {
	const auto result = AddWide(rows,
		object_ptr<DetailedLine>(rows, std::move(line)));
	result->setClickedCallback([=] { InvokeQueued(result, callback); });
	return result;
}

not_null<Ui::RoundButton*> AddMainButton(
		not_null<Ui::VerticalLayout*> rows,
		const QString &text,
		Fn<void()> callback) {
	const auto result = AddWide(rows, object_ptr<Ui::RoundButton>(
		rows, rpl::single(text), st::hqAiButton),
		st::hqAiMainButtonPadding);
	result->setTextTransform(Ui::RoundButtonTextTransform::NoTransform);
	result->setClickedCallback([=] { InvokeQueued(result, callback); });
	rows->widthValue() | rpl::on_next([=](int width) {
		result->setFullWidth(std::max(width
			- st::hqAiMainButtonPadding.left()
			- st::hqAiMainButtonPadding.right(), 1));
	}, result->lifetime());
	return result;
}

} // namespace HqAi
