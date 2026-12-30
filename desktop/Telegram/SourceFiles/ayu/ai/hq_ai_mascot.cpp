#include "ayu/ai/hq_ai_mascot.h"

#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/event_filter.h"
#include "base/invoke_queued.h"
#include "base/timer.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "crl/crl_async.h"
#include "crl/crl_on_main.h"
#include "ui/abstract_button.h"
#include "ui/effects/animations.h"
#include "ui/empty_userpic.h"
#include "ui/image/image_prepare.h"
#include "ui/layers/generic_box.h"
#include "ui/painter.h"
#include "ui/power_saving.h"
#include "ui/widgets/labels.h"
#include "window/window_session_controller.h"

#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_chat.h"
#include "styles/style_layers.h"
#include "styles/style_menu_icons.h"
#include "styles/style_widgets.h"

#include <QtCore/QPointer>
#include <QtGui/QWindow>

#include <array>
#include <cmath>

namespace HqAi {
namespace {

using Pose = MascotPose;
constexpr auto kPref = "hq-ai/mascot";
constexpr auto kNone = MascotIndex("none");
constexpr auto kFade = crl::time(180);
constexpr auto kHappy = crl::time(2500);
constexpr auto kFloat = crl::time(3200);
constexpr auto kTilt = crl::time(1600);
constexpr auto kJump = crl::time(240);

rpl::variable<int> &Selected() {
	static auto value = rpl::variable<int>(MascotIndex(
		Core::App().settings().readPref<QByteArray>(kPref).toStdString()));
	return value;
}

QString Name(int index) {
	const auto &item = kMascots[index];
	return Text(item.en, item.ru);
}

void Select(int index) {
	if (index != Selected().current()) {
		Core::App().settings().writePref<QByteArray>(kPref, QByteArray(kMascots[index].id));
		Core::App().saveSettings();
		Selected() = index;
	}
}

void PaintIcon(QPainter &p, QRect rect, int width) {
	auto avatar = Ui::EmptyUserpic(Ui::EmptyUserpic::UserpicColor(5), QString());
	avatar.paintCircle(p, rect.x(), rect.y(), width, rect.width());
	st::menuIconAiPrompt.paintInCenter(p, rect, st::windowFgActive->c);
}

enum class Spot { Header, Welcome, Error, Tile };

class Picture final : public Ui::RpWidget {
public:
	Picture(QWidget *parent, Spot spot);
	void set(int index, Pose pose, int side);
	void celebrate();
	void jump(Fn<void()> callback);
	void checkMotion();
	[[nodiscard]] bool happy() const {
		return _until > crl::now();
	}

private:
	void paintEvent(QPaintEvent *event) override;
	void hideEvent(QHideEvent *event) override;
	[[nodiscard]] bool canMove() const;
	void stop();
	void tick(crl::time now);

	const Spot _spot;
	int _index = kNone;
	Pose _pose = Pose::Hello;
	int _side = 0;
	int _generation = 0;
	QImage _image;
	QImage _previous;
	crl::time _fade = 0;
	crl::time _until = 0;
	crl::time _jump = 0;
	Fn<void()> _open;
	Ui::Animations::Basic _motion;
	base::Timer _reset;

};

Picture::Picture(QWidget *parent, Spot spot)
: RpWidget(parent)
, _spot(spot)
, _motion([=](crl::time now) { tick(now); })
, _reset([=] { set(_index, Pose::Hello, _side); }) {
	setAttribute(Qt::WA_TransparentForMouseEvents);
	if (spot == Spot::Error) {
		return;
	}
	PowerSaving::Changes() | rpl::on_next([=] {
		checkMotion();
		update();
	}, lifetime());
	if (const auto handle = window()->windowHandle()) {
		base::install_event_filter(handle, [=](not_null<QEvent*> event) {
			if (event->type() == QEvent::Expose) {
				checkMotion();
			}
			return base::EventFilterResult::Continue;
		}, lifetime());
	}
}

void Picture::set(int index, Pose pose, int side) {
	if (_index == index && _pose == pose && _side == side) {
		return;
	}
	if (pose != Pose::Happy || index == kNone) {
		_until = 0;
		_reset.cancel();
	}
	const auto fade = (_spot == Spot::Header && _index == index);
	_index = index;
	_pose = pose;
	_side = side;
	const auto generation = ++_generation;
	if (index == kNone) {
		stop();
		_image = {};
		update();
		return;
	}
	constexpr auto names = std::array{ "hello", "think", "happy", "sorry" };
	const auto face = (_spot == Spot::Header || _spot == Spot::Error);
	const auto path = u":/gui/mascots/hq_mascot_%1_%2%3.webp"_q.arg(
		QString::fromLatin1(kMascots[index].id),
		QString::fromLatin1(names[int(pose)]),
		face ? u"_face"_q : QString());
	const auto ratio = style::DevicePixelRatio();
	const auto weak = QPointer<Picture>(this);
	crl::async([=] {
		auto image = Images::Read({
			.path = path,
			.maxSize = QSize(side, side) * ratio,
		}).image;
		image.setDevicePixelRatio(ratio);
		crl::on_main([=, image = std::move(image)]() mutable {
			if (!weak || weak->_generation != generation || image.isNull()) {
				return;
			}
			weak->_previous = {};
			if (fade && weak->canMove()) {
				weak->_previous = std::move(weak->_image);
				weak->_fade = crl::now();
			}
			weak->_image = std::move(image);
			weak->update();
		});
	});
}

bool Picture::canMove() const {
	const auto handle = window()->windowHandle();
	return !anim::Disabled()
		&& !PowerSaving::On(PowerSaving::kAnimations)
		&& !PowerSaving::On(PowerSaving::kChatEffects)
		&& (_spot != Spot::Header || !PowerSaving::On(PowerSaving::kChatUserpics))
		&& !window()->isMinimized()
		&& handle && handle->isExposed()
		&& !visibleRegion().isEmpty();
}

void Picture::celebrate() {
	if (_index != kNone && canMove()) {
		_until = crl::now() + kHappy;
		set(_index, Pose::Happy, _side);
		_reset.callOnce(kHappy, Qt::PreciseTimer);
	}
}

void Picture::jump(Fn<void()> callback) {
	if (!canMove() || _image.isNull()) {
		InvokeQueued(this, std::move(callback));
	} else if (!_open) {
		_open = std::move(callback);
		_jump = crl::now();
		update();
	}
}

void Picture::stop() {
	_motion.stop();
	_previous = {};
	_reset.cancel();
	if (_open) {
		InvokeQueued(this, base::take(_open));
	}
}

void Picture::hideEvent(QHideEvent *event) {
	stop();
	RpWidget::hideEvent(event);
}

void Picture::checkMotion() {
	if (!canMove()) {
		stop();
	} else if ((_until && !_reset.isActive())
		|| (!_motion.animating() && (_spot == Spot::Welcome || _pose == Pose::Think))) {
		update();
	}
}

void Picture::tick(crl::time now) {
	if (!canMove()) {
		stop();
		return;
	}
	if (_open && now - _jump >= kJump) {
		InvokeQueued(this, base::take(_open));
	}
	update();
}

void Picture::paintEvent(QPaintEvent *event) {
	auto p = QPainter(this);
	auto hq = PainterHighQualityEnabler(p);
	if (_index == kNone || _image.isNull()) {
		if (_index == kNone || _spot == Spot::Header) {
			const auto side = st::previewUserpic.photoSize;
			const auto x = (width() - side) / 2;
			const auto y = (height() - side) / 2;
			PaintIcon(p, QRect(x, y, side, side), width());
		}
		return;
	}
	const auto now = crl::now();
	const auto move = (_spot != Spot::Error) && canMove();
	if (_until && !_reset.isActive()) {
		if (move && _until > now) {
			_reset.callOnce(_until - now, Qt::PreciseTimer);
		} else {
			set(_index, Pose::Hello, _side);
		}
	}
	if (!move || now - _fade >= kFade) {
		_previous = {};
	}
	const auto welcome = (_spot == Spot::Welcome);
	const auto tilt = (_spot == Spot::Header && _pose == Pose::Think);
	if (move && (welcome || tilt || !_previous.isNull())) {
		if (!_motion.animating()) {
			_motion.start();
		}
	} else {
		_motion.stop();
	}
	if (_spot == Spot::Header) {
		p.setPen(Qt::NoPen);
		p.setBrush(st::hqAiLightButton.textBg);
		p.drawEllipse(rect());
		auto clip = QPainterPath();
		clip.addEllipse(rect());
		p.setClipPath(clip);
	}
	p.translate(width() / 2., height() / 2.);
	if (move && welcome) {
		const auto jump = _open
			? std::sin(M_PI * std::clamp((now - _jump) / double(kJump), 0., 1.))
			: 0.;
		const auto wave = std::sin(2 * M_PI * (now % kFloat) / kFloat);
		p.translate(0., st::hqAiMascotFloat * (wave - 2 * jump));
		p.scale(1. + 0.06 * jump, 1. + 0.06 * jump);
	} else if (move && tilt) {
		p.rotate(4. * std::sin(2 * M_PI * (now % kTilt) / kTilt));
	}
	const auto target = QRectF(-_side / 2., -_side / 2., _side, _side);
	if (!_previous.isNull()) {
		const auto progress = (now - _fade) / double(kFade);
		p.setOpacity(1. - progress);
		p.drawImage(target, _previous);
		p.setOpacity(progress);
	}
	p.drawImage(target, _image);
}

class Tile final : public Ui::AbstractButton {
public:
	Tile(QWidget *parent, int index);
	void checkMotion() {
		_preview.checkMotion();
	}
	Ui::AccessibilityState accessibilityState() const override {
		return { .selectable = true, .selected = selected() };
	}

private:
	[[nodiscard]] bool selected() const {
		return Selected().current() == _index;
	}
	void paintEvent(QPaintEvent *event) override;

	const int _index;
	Picture _preview{ this, Spot::Tile };

};

Tile::Tile(QWidget *parent, int index)
: AbstractButton(parent)
, _index(index) {
	setFocusPolicy(Qt::StrongFocus);
	const auto side = st::hqAiMascotPreview;
	_preview.resize(side, side);
	_preview.set(index, Pose::Hello, side);
	widthValue() | rpl::on_next([=](int w) {
		_preview.move((w - side) / 2, st::boxLittleSkip);
	}, lifetime());
	Selected().value() | rpl::map([=](int value) {
		return index == value;
	}) | rpl::distinct_until_changed() | rpl::on_next([=](bool chosen) {
		if (!chosen) {
			_preview.set(index, Pose::Hello, side);
		}
		setAccessibleName(chosen
			? Text("%1, selected", "%1, выбран").arg(Name(index))
			: Name(index));
		accessibilityStateChanged({ .selected = true });
		update();
	}, lifetime());
	setClickedCallback([=] {
		Select(index);
		_preview.celebrate();
	});
}

void Tile::paintEvent(QPaintEvent *event) {
	auto p = QPainter(this);
	auto hq = PainterHighQualityEnabler(p);
	const auto border = st::hqAiMascotBorder;
	const auto bounds = rect().marginsRemoved(QMargins(border, border, border, border));
	p.setPen(Qt::NoPen);
	if (selected()) {
		p.setPen(QPen(st::windowBgActive->c, border));
	}
	p.setBrush((isOver() || hasFocus()) ? st::windowBgOver : st::windowBg);
	p.drawRoundedRect(bounds, st::hqAiReplyRadius, st::hqAiReplyRadius);
	if (selected()) {
		const auto &check = st::defaultPeerListCheck;
		const auto x = width() - check.size - st::boxLittleSkip;
		p.setPen(Qt::NoPen);
		p.setBrush(st::windowBgActive);
		p.drawEllipse(x, st::boxLittleSkip, check.size, check.size);
		check.check.paint(p, x, st::boxLittleSkip, width());
	}
	p.setFont(st::normalFont);
	p.setPen(selected() ? st::windowActiveTextFg : st::windowFg);
	const auto top = _preview.y() + _preview.height();
	p.drawText(QRect(0, top, width(), height() - top), Qt::AlignCenter, Name(_index));
}

class Grid final : public Ui::RpWidget {
public:
	explicit Grid(not_null<Ui::GenericBox*> box);

private:
	int resizeGetHeight(int width) override;
	void visibleTopBottomUpdated(int top, int bottom) override {
		_tiles[Selected().current()]->checkMotion();
	}
	void keyPressEvent(QKeyEvent *event) override;

	std::array<Tile*, std::size(kMascots)> _tiles = {};
	int _columns = 4;

};

Grid::Grid(not_null<Ui::GenericBox*> box) : RpWidget(box) {
	for (auto i = 0; i != _tiles.size(); ++i) {
		const auto tile = _tiles[i] = Ui::CreateChild<Tile>(this, i);
		tile->events() | rpl::on_next([=](not_null<QEvent*> event) {
			if (event->type() == QEvent::FocusIn) {
				box->scrollToWidget(tile);
				tile->update();
			} else if (event->type() == QEvent::FocusOut) {
				tile->update();
			}
		}, tile->lifetime());
	}
	box->setFocusCallback([=] { _tiles[Selected().current()]->setFocus(); });
}

int Grid::resizeGetHeight(int width) {
	_columns = std::clamp(width / st::hqAiMascotTile, 2, 4);
	const auto w = width / _columns;
	const auto h = st::hqAiMascotPreview + st::normalFont->height + 3 * st::boxLittleSkip;
	for (auto i = 0; i != _tiles.size(); ++i) {
		_tiles[i]->setGeometry((i % _columns) * w, (i / _columns) * h, w, h);
	}
	return ((int(_tiles.size()) + _columns - 1) / _columns) * h;
}

void Grid::keyPressEvent(QKeyEvent *event) {
	const auto key = event->key();
	const auto step = (key == Qt::Key_Left) ? -1
		: (key == Qt::Key_Right) ? 1
		: (key == Qt::Key_Up) ? -_columns
		: (key == Qt::Key_Down) ? _columns : 0;
	if (!step) {
		RpWidget::keyPressEvent(event);
		return;
	}
	for (auto i = 0; i != _tiles.size(); ++i) {
		if (_tiles[i] == focusWidget() && i + step >= 0 && i + step < int(_tiles.size())) {
			_tiles[i + step]->setFocus();
			break;
		}
	}
}

} // namespace

QString MascotName() {
	return Name(Selected().current());
}

bool MascotEnabled() {
	return Selected().current() != kNone;
}

rpl::producer<> MascotChanges() {
	return Selected().changes() | rpl::to_empty;
}

void ShowMascots(Window::SessionController *controller) {
	controller->show(Box([](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Mascot", "Маскот")));
		box->setWidth(std::min(st::hqAiMascotWidth, box->window()->width()));
		box->addRow(object_ptr<Grid>(box),
			QMargins(st::boxLittleSkip, 0, st::boxLittleSkip, 0), style::al_justify);
		box->addButton(rpl::single(Text("Done", "Готово")), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

Ui::RpWidget *CreateMascotHeader(QWidget *parent, Dialog *dialog) {
	const auto face = Ui::CreateChild<Picture>(parent, Spot::Header);
	const auto side = st::previewUserpic.photoSize;
	face->resize(side, side);
	const auto conversation = face->lifetime().make_state<QString>();
	const auto refresh = [=] {
		const auto id = dialog->conversationId();
		const auto pose = ChooseMascotPose({
			.working = dialog->busy(),
			.waiting = !dialog->pendingReads().empty() || dialog->waitingForActions(),
			.failed = dialog->failed(),
			.finished = face->happy(),
			.conversationChanged = (*conversation != id),
		});
		*conversation = id;
		face->set(Selected().current(), pose, side);
	};
	dialog->answerFinished() | rpl::on_next([=] { face->celebrate(); }, face->lifetime());
	rpl::merge(dialog->changed(), MascotChanges()) | rpl::on_next(refresh, face->lifetime());
	refresh();
	return face;
}

void AddWelcomeMascot(
		Ui::VerticalLayout *list,
		Ui::RpWidget *chat,
		Window::SessionController *controller) {
	const auto button = list->add(object_ptr<Ui::AbstractButton>(list), style::al_top);
	button->setFocusPolicy(Qt::StrongFocus);
	const auto picture = Ui::CreateChild<Picture>(button, Spot::Welcome);
	auto sideValue = chat->heightValue() | rpl::map([](int height) {
		return (height < st::hqAiMascotShort) ? st::hqAiMascotSmall : st::hqAiMascotSize;
	}) | rpl::distinct_until_changed();
	rpl::combine(
		Selected().value(),
		std::move(sideValue)
	) | rpl::on_next([=](int index, int side) {
		button->setAccessibleName(Text("Mascot, %1. Change",
			"Маскот, %1. Сменить").arg(Name(index)));
		const auto size = side + 8 * st::hqAiMascotFloat;
		button->setNaturalWidth(size);
		button->resize(size, size);
		picture->resize(size, size);
		picture->set(index, Pose::Hello, side);
	}, button->lifetime());
	picture->show();
	button->setClickedCallback([=] {
		picture->jump([=] { ShowMascots(controller); });
	});
}

void AddMascotError(Ui::VerticalLayout *row, const QString &text) {
	const auto side = st::hqAiMascotError;
	const auto face = Ui::CreateChild<Picture>(row, Spot::Error);
	face->resize(side, side);
	Selected().value() | rpl::on_next([=](int index) {
		face->set(index, Pose::Sorry, side);
	}, face->lifetime());
	face->show();
	const auto label = row->add(object_ptr<Ui::FlatLabel>(row, text, st::hqAiSubText),
		QMargins(side + st::boxLittleSkip, 0, 0, 0), style::al_justify);
	label->setMinimumHeight(side);
}

} // namespace HqAi
