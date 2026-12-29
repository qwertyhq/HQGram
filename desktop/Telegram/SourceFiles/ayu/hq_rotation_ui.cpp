#include "ayu/hq_rotation.h"

#include "ayu/hq_rotation_lang.h"
#include "ayu/hq_rotation_time.h"
#include "base/weak_ptr.h"
#include "core/ui_integration.h"
#include "data/stickers/data_custom_emoji.h"
#include "data/data_emoji_statuses.h"
#include "data/data_premium_limits.h"
#include "info/profile/info_profile_emoji_status_panel.h"
#include "main/main_session.h"
#include "settings/settings_common.h"
#include "ui/boxes/confirm_box.h"
#include "ui/boxes/single_choice_box.h"
#include "ui/layers/generic_box.h"
#include "ui/text/text_entity.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/vertical_drum_picker.h"
#include "ui/wrap/vertical_layout.h"
#include "ui/wrap/slide_wrap.h"
#include "ui/ui_utility.h"
#include "ui/vertical_list.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_settings.h"

#include <QtCore/QLocale>

namespace AyuRotation {
namespace {

constexpr auto kOverlapLength = 24;
constexpr auto kEntryLines = 6;

struct BoxState {
	Config config;
	std::array<Ui::VerticalLayout*, 2> lists = {};
	std::array<Ui::FlatLabel*, 2> status = {};
	std::array<Ui::Checkbox*, 2> enabled = {};
	Ui::FlatLabel *error = nullptr;
	bool busy = false;
	bool queued = false;
};

struct EditorState {
	Timing timing;
	QString bio;
	quint64 emoji = 0;
	rpl::variable<int> position = -1;
	Ui::InputField *field = nullptr;
	Ui::FlatLabel *bioError = nullptr;
	Ui::FlatLabel *timeError = nullptr;
	Ui::FlatLabel *preview = nullptr;
	rpl::variable<int> duration = 10800;
	rpl::variable<int> start = 9 * 60;
	rpl::variable<int> end = 18 * 60;
	int days = 0x7f;
	bool hasSlot = false;
	std::unique_ptr<Info::Profile::EmojiStatusPanel> picker;
};

QString DurationText(int seconds) {
	const auto ru = Ayu::UseRussian();
	const auto count = [=](int value, QString one, QString few, QString many) {
		const auto tail = value % 100;
		const auto word = !ru ? (value == 1 ? one : many)
			: (tail >= 11 && tail <= 14) ? many
			: value % 10 == 1 ? one
			: (value % 10 >= 2 && value % 10 <= 4) ? few : many;
		return QString::number(value) + ' ' + word;
	};
	const auto hours = seconds / 3600;
	const auto minutes = (seconds % 3600) / 60;
	auto result = QStringList();
	if (hours) {
		result.push_back(count(hours,
			ru ? u"час"_q : u"hour"_q,
			u"часа"_q,
			ru ? u"часов"_q : u"hours"_q));
	}
	if (minutes) {
		result.push_back(count(minutes,
			ru ? u"минута"_q : u"minute"_q,
			u"минуты"_q,
			ru ? u"минут"_q : u"minutes"_q));
	}
	return result.join(' ');
}

QString TimeText(int minutes) {
	return QLocale().toString(QTime(minutes / 60, minutes % 60), QLocale::ShortFormat);
}

QString DateTimeText(qint64 seconds) {
	const auto date = QDateTime::fromSecsSinceEpoch(seconds);
	const auto time = QLocale().toString(date.time(), QLocale::ShortFormat);
	return date.date() == QDate::currentDate()
		? time : QLocale().toString(date.date(), QLocale::ShortFormat) + ' ' + time;
}

QStringList WeekdayNames() {
	return Ayu::UseRussian()
		? QStringList{ u"Пн"_q, u"Вт"_q, u"Ср"_q, u"Чт"_q, u"Пт"_q, u"Сб"_q, u"Вс"_q }
		: QStringList{ u"Mon"_q, u"Tue"_q, u"Wed"_q, u"Thu"_q, u"Fri"_q, u"Sat"_q, u"Sun"_q };
}

QString SlotText(const Timing &timing) {
	if (!timing.slot) {
		return Text(Phrase::SetTime);
	}
	const auto &slot = *timing.slot;
	const auto names = WeekdayNames();
	auto days = QStringList();
	for (auto day = 0; day != 7; ++day) {
		if (slot.days & (1 << day)) {
			days.push_back(names[day]);
		}
	}
	const auto prefix = slot.days == 0x7f ? Text(Phrase::EveryDay)
		: slot.days == 0x1f ? names[0] + QChar(0x2013) + names[4]
		: days.join(u", "_q);
	return prefix + u", "_q + TimeText(slot.start) + QChar(0x2013) + TimeText(slot.end);
}

TextWithEntities MarkedEmoji(QString text, quint64 id) {
	auto result = TextWithEntities{ std::move(text) };
	if (id) {
		const auto position = result.text.indexOf(QChar(0xfffc));
		if (position >= 0) {
			result.entities.push_back({
				EntityType::CustomEmoji,
				int(position),
				1,
				Data::SerializeCustomEmojiId(id),
			});
		}
	}
	return result;
}

QString ValueText(const Config &config, bool emoji, int index) {
	return emoji ? QString(QChar(0xfffc)) : config.bios[index].value;
}

TextWithEntities EntryText(const Config &config, bool emoji, int index) {
	const auto &options = emoji ? config.status : config.bio;
	const auto entries = emoji ? Timings(config.emoji) : Timings(config.bios);
	const auto &timing = entries[index];
	auto text = ValueText(config, emoji, index) + '\n';
	const auto timePosition = int(text.size());
	text += (options.mode == Mode::Circle)
		? DurationText(timing.duration)
		: SlotText(timing);
	const auto timeLength = int(text.size()) - timePosition;
	auto otherEmoji = quint64(0);
	auto otherPosition = -1;
	if (options.mode == Mode::Calendar) {
		for (auto other = 0; other != int(entries.size()); ++other) {
			if (other != index && Overlaps(timing, entries[other])) {
				text += '\n';
				auto value = ValueText(config, emoji, other);
				if (value.size() > kOverlapLength) {
					value = value.left(kOverlapLength - 1).trimmed() + QChar(0x2026);
				}
				const auto overlap = Text(Phrase::Overlap).arg(value);
				if (emoji) {
					otherEmoji = config.emoji[other].value;
					otherPosition = int(text.size() + overlap.indexOf(QChar(0xfffc)));
				}
				text += overlap;
				break;
			}
		}
	}
	auto result = MarkedEmoji(std::move(text), emoji ? config.emoji[index].value : 0);
	result.entities.push_back({ EntityType::Colorized, timePosition, timeLength });
	if (otherEmoji) {
		result.entities.push_back({
			EntityType::CustomEmoji,
			otherPosition,
			1,
			Data::SerializeCustomEmojiId(otherEmoji),
		});
	}
	return result;
}

void SyncEnabled(
		not_null<BoxState*> state,
		not_null<Main::Session*> session,
		bool fromController) {
	if (fromController) {
		const auto actual = GetConfig(session);
		state->config.bio.enabled = actual.bio.enabled;
		state->config.status.enabled = actual.status.enabled;
	}
	for (const auto emoji : { false, true }) {
		if (const auto checkbox = state->enabled[emoji]) {
			const auto empty = emoji ? state->config.emoji.empty() : state->config.bios.empty();
			checkbox->setDisabled(empty || (emoji && !session->premium()));
			checkbox->setChecked(
				!empty && (emoji ? state->config.status.enabled : state->config.bio.enabled),
				Ui::Checkbox::NotifyAboutChange::DontNotify);
		}
	}
}

TextWithEntities StatusText(
		not_null<Main::Session*> session,
		bool emoji) {
	const auto status = CurrentSection(session, emoji);
	const auto phrase = [&] {
		switch (status.status) {
		case Status::Stopped: return Phrase::Stopped;
		case Status::Active: return Phrase::Active;
		case Status::Restoring: return Phrase::Restoring;
		case Status::Manual: return Phrase::Manual;
		case Status::Updating: return Phrase::Updating;
		case Status::Refused: return Phrase::Refused;
		}
		Unexpected("Unknown rotation status.");
	}();
	if (status.blockedUntil > QDateTime::currentSecsSinceEpoch()) {
		return { Text(Phrase::Waiting).arg(DateTimeText(status.blockedUntil)) };
	} else if (status.status != Status::Active) {
		return { Text(phrase) };
	}
	const auto config = GetConfig(session);
	const auto current = status.index >= 0;
	const auto index = current ? status.index : status.nextIndex;
	const auto count = emoji ? int(config.emoji.size()) : int(config.bios.size());
	if (index < 0 || index >= count) {
		return { Text(Phrase::Active) };
	}
	const auto text = !status.next
		? Text(Phrase::CurrentOnly).arg(ValueText(config, emoji, index))
		: Text(current ? Phrase::Current : Phrase::Next)
			.arg(ValueText(config, emoji, index))
			.arg(DateTimeText(status.next));
	return MarkedEmoji(
		text,
		emoji ? config.emoji[index].value : 0);
}

void Apply(
	not_null<Ui::GenericBox*> box,
	not_null<Window::SessionController*> controller,
	not_null<BoxState*> state,
	bool replaceCollectible = false);

void Configured(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		ConfigureResult result) {
	state->busy = false;
	if (result == ConfigureResult::Applied) {
		state->error->setText(QString());
		if (base::take(state->queued)) {
			Apply(box, controller, state);
		} else {
			SyncEnabled(state, &controller->session(), true);
		}
	} else if (result == ConfigureResult::CollectibleConfirmation) {
		controller->show(Ui::MakeConfirmBox({
			.text = TextValue(Phrase::Collectible),
			.confirmed = crl::guard(box, [=] {
				Apply(box, controller, state, true);
			}),
			.confirmText = TextValue(Phrase::Replace),
			.cancelText = TextValue(Phrase::Cancel),
		}));
	} else {
		state->error->setText(Text(result == ConfigureResult::Invalid
			? Phrase::Invalid : Phrase::Failed));
	}
}

void Apply(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		bool replaceCollectible) {
	if (state->busy) {
		state->queued = true;
		return;
	}
	state->busy = true;
	Configure(
		&controller->session(),
		state->config,
		replaceCollectible,
		crl::guard(box, [=](ConfigureResult result) {
			Configured(box, controller, state, result);
		}));
}

void TimeBox(
		not_null<Ui::GenericBox*> box,
		int initial,
		Fn<void(int)> save) {
	const auto content = box->addRow(object_ptr<Ui::FixedHeightWidget>(
		box,
		st::settingsWorkingHoursPicker));
	const auto format = QLocale().timeFormat(QLocale::ShortFormat);
	const auto hasAmPm = format.contains(u"AP"_q, Qt::CaseInsensitive);
	const auto create = [&](int count, int start, bool hours) {
		return Ui::CreateChild<Ui::VerticalDrumPicker>(
			content,
			Ui::VerticalDrumPicker::DefaultPaintCallback(
				st::boxTextFont,
				st::settingsWorkingHoursPickerItemHeight,
				[=](QPainter &p, QRectF rect, int index) {
					const auto text = hours
						? (hasAmPm ? QLocale().toString((index + 11) % 12 + 1)
							: QLocale().toString(QTime(index, 0), u"HH"_q))
						: QLocale().toString(QTime(0, index), u"mm"_q);
					p.drawText(rect, text, hours ? style::al_right : style::al_left);
				}),
			count,
			st::settingsWorkingHoursPickerItemHeight,
			start);
	};
	const auto hours = create(24, initial / 60, true);
	const auto minutes = create(60, initial % 60, false);
	const auto separator = u":"_q;
	const auto separatorWidth = st::boxTextFont->width(separator);
	const auto suffixWidth = hasAmPm ? std::max(
		st::boxTextFont->width(QLocale().amText()),
		st::boxTextFont->width(QLocale().pmText())) + st::boxTextFont->spacew : 0;
	content->sizeValue() | rpl::on_next([=](QSize size) {
		const auto half = (size.width() - separatorWidth - suffixWidth) / 2;
		hours->setGeometry(0, 0, half, size.height());
		minutes->setGeometry(half + separatorWidth, 0, half, size.height());
	}, content->lifetime());
	content->paintRequest() | rpl::on_next([=](const QRect &rect) {
		auto painter = QPainter(content);
		painter.fillRect(rect, Qt::transparent);
		const auto line = QRect(0,
			content->height() / 2,
			content->width(),
			st::defaultInputField.borderActive);
		const auto offset = st::settingsWorkingHoursPickerItemHeight / 2;
		painter.fillRect(line.translated(0, offset), st::activeLineFg);
		painter.fillRect(line.translated(0, -offset), st::activeLineFg);
		painter.setFont(st::boxTextFont);
		painter.setPen(st::windowFg);
		painter.drawText(
			QRect(0, 0, content->width() - suffixWidth, content->height()),
			style::al_center,
			separator);
		if (hasAmPm) {
			painter.drawText(
				QRect(content->width() - suffixWidth, 0, suffixWidth, content->height()),
				style::al_center,
				QLocale().toString(QTime(hours->index(), 0), u"AP"_q));
		}
	}, content->lifetime());
	hours->changes() | rpl::on_next([=] { content->update(); }, content->lifetime());
	box->addButton(TextValue(Phrase::Save), [=] {
		save(hours->index() * 60 + minutes->index());
		box->closeBox();
	});
	box->addButton(TextValue(Phrase::Cancel), [=] { box->closeBox(); });
}

void CustomDurationBox(
		not_null<Ui::GenericBox*> box,
		int initial,
		Fn<void(int)> save) {
	box->setTitle(TextValue(Phrase::Duration));
	const auto hours = box->addRow(object_ptr<Ui::InputField>(
		box,
		st::defaultInputField,
		Ui::InputField::Mode::SingleLine,
		TextValue(Phrase::HoursHint),
		QString::number(initial / 3600)));
	hours->setInputMethodHints(Qt::ImhDigitsOnly | Qt::ImhNoPredictiveText);
	const auto minutes = box->addRow(object_ptr<Ui::InputField>(
		box,
		st::defaultInputField,
		Ui::InputField::Mode::SingleLine,
		TextValue(Phrase::MinutesHint),
		QString::number(initial % 3600 / 60)));
	minutes->setInputMethodHints(Qt::ImhDigitsOnly | Qt::ImhNoPredictiveText);
	const auto error = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(QString()),
		st::boxLabel));
	box->addButton(TextValue(Phrase::Save), [=] {
		auto validHours = false;
		auto validMinutes = false;
		const auto h = hours->getTextWithTags().text.toInt(&validHours);
		const auto m = minutes->getTextWithTags().text.toInt(&validMinutes);
		if (!validHours || !validMinutes || h < 0 || h > 168
			|| m < 0 || m > 59 || !ValidInterval(h * 3600 + m * 60)) {
			error->setText(Text(Phrase::InvalidDuration));
			return;
		}
		save(h * 3600 + m * 60);
		box->closeBox();
	});
	box->addButton(TextValue(Phrase::Cancel), [=] { box->closeBox(); });
}

void PickDuration(
		not_null<Ui::GenericBox*> owner,
		not_null<Window::SessionController*> controller,
		not_null<EditorState*> state) {
	auto options = std::vector<QString>();
	for (const auto seconds : kIntervals) {
		options.push_back(DurationText(seconds));
	}
	options.push_back(Text(Phrase::Other));
	const auto position = ranges::find(kIntervals, state->duration.current());
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		SingleChoiceBox(box, {
			.title = TextValue(Phrase::Duration),
			.options = options,
			.initialSelection = int(position - kIntervals.begin()),
			.callback = crl::guard(owner, [=](int index) {
				if (index < int(kIntervals.size())) {
					state->duration = kIntervals[index];
				} else {
					controller->show(Box(CustomDurationBox,
						state->duration.current(),
						crl::guard(owner, [=](int value) { state->duration = value; })));
				}
			}),
		});
	}));
}

void AddWeekdays(
		not_null<Ui::GenericBox*> box,
		not_null<EditorState*> state) {
	const auto row = box->addRow(object_ptr<Ui::FixedHeightWidget>(
		box,
		st::defaultActiveButton.height));
	const auto names = WeekdayNames();
	const auto buttons = row->lifetime().make_state<std::array<Ui::RoundButton*, 7>>();
	for (auto day = 0; day != 7; ++day) {
		const auto button = (*buttons)[day] = Ui::CreateChild<Ui::RoundButton>(
			row,
			rpl::single(names[day]),
			st::defaultActiveButton);
		const auto update = [=] {
			const auto selected = (state->days & (1 << day)) != 0;
			button->setBrushOverride(selected
				? std::optional<QBrush>() : st::windowBgOver->b);
			button->setTextFgOverride(selected
				? std::optional<QColor>() : st::windowFg->c);
		};
		button->setClickedCallback([=] {
			state->days ^= (1 << day);
			update();
		});
		style::PaletteChanged() | rpl::on_next(update, button->lifetime());
		update();
	}
	row->widthValue() | rpl::on_next([=](int width) {
		const auto gap = st::defaultInputField.borderActive;
		for (auto day = 0; day != 7; ++day) {
			const auto left = width * day / 7;
			const auto right = width * (day + 1) / 7;
			(*buttons)[day]->setFullWidth(right - left - gap);
			(*buttons)[day]->moveToLeft(left, 0);
		}
	}, row->lifetime());
}

void RebuildList(
	not_null<Ui::GenericBox*> box,
	not_null<Window::SessionController*> controller,
	not_null<BoxState*> state,
	bool emoji);

void SaveEntry(
		not_null<Ui::GenericBox*> editor,
		not_null<Ui::GenericBox*> owner,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		not_null<EditorState*> edit,
		bool emoji,
		int initial,
		bool remove = false) {
	if (!remove) {
		edit->timing = {
			edit->duration.current(),
			edit->hasSlot ? std::optional(Slot{
				edit->start.current(), edit->end.current(), edit->days,
			}) : std::nullopt,
		};
		if (!ValidTiming(edit->timing)) {
			edit->timeError->setText(Text(Phrase::InvalidTime));
			return;
		}
		if (!emoji) {
			edit->bio = TextUtilities::PrepareForSending(edit->field->getTextWithTags().text);
			const auto session = &controller->session();
			const auto limits = Data::PremiumLimits(session);
			const auto limit = session->premium()
				? limits.aboutLengthPremium() : limits.aboutLengthDefault();
			if (edit->bio.isEmpty()
				|| edit->bio.toUcs4().size() > limit) {
				edit->bioError->setText(Text(Phrase::Invalid));
				edit->field->showError();
				return;
			}
		} else if (!edit->emoji) {
			edit->bioError->setText(Text(Phrase::AddEmoji));
			return;
		}
	}
	const auto update = [&](auto &entries, auto value) {
		if (initial >= 0) {
			entries.erase(entries.begin() + initial);
		}
		if (!remove) {
			entries.insert(entries.begin() + edit->position.current(), { value, edit->timing });
		}
	};
	if (emoji) {
		update(state->config.emoji, edit->emoji);
		if (state->config.emoji.empty()) {
			state->config.status.enabled = false;
		}
	} else {
		update(state->config.bios, edit->bio);
		if (state->config.bios.empty()) {
			state->config.bio.enabled = false;
		}
	}
	RebuildList(owner, controller, state, emoji);
	Apply(owner, controller, state);
	editor->closeBox();
}

void AddSlot(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<EditorState*> edit) {
	const auto container = box->verticalLayout();
	const auto slot = box->addRow(object_ptr<Ui::Checkbox>(
		box,
		TextValue(Phrase::SlotEnabled),
		edit->hasSlot));
	slot->checkedChanges() | rpl::on_next([=](bool enabled) {
		edit->hasSlot = enabled;
	}, box->lifetime());
	for (const auto start : { true, false }) {
		auto &value = start ? edit->start : edit->end;
		Settings::AddButtonWithLabel(
			container,
			TextValue(start ? Phrase::Start : Phrase::End),
			value.value() | rpl::map(TimeText),
			st::settingsButtonNoIcon
		)->setClickedCallback([=] {
			controller->show(Box(TimeBox,
				start ? edit->start.current() : edit->end.current(),
				crl::guard(box, [=](int time) {
					(start ? edit->start : edit->end) = time;
					edit->hasSlot = true;
					slot->setChecked(true);
				})));
		});
	}
	Ui::AddSubsectionTitle(container, TextValue(Phrase::Weekdays));
	AddWeekdays(box, edit);
}

void EntryBox(
		not_null<Ui::GenericBox*> box,
		not_null<Ui::GenericBox*> owner,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		bool emoji,
		int index) {
	const auto edit = box->lifetime().make_state<EditorState>();
	const auto count = emoji ? int(state->config.emoji.size()) : int(state->config.bios.size());
	const auto calendar = (emoji ? state->config.status : state->config.bio).mode
		== Mode::Calendar;
	edit->hasSlot = calendar && index < 0;
	edit->position = index < 0 ? count : index;
	if (index >= 0) {
		edit->timing = emoji ? state->config.emoji[index].timing : state->config.bios[index].timing;
		if (emoji) {
			edit->emoji = state->config.emoji[index].value;
		} else {
			edit->bio = state->config.bios[index].value;
		}
	}
	edit->duration = edit->timing.duration;
	if (edit->timing.slot) {
		edit->hasSlot = true;
		edit->start = edit->timing.slot->start;
		edit->end = edit->timing.slot->end;
		edit->days = edit->timing.slot->days;
	}
	box->setTitle(TextValue(emoji ? Phrase::Emoji : Phrase::Bios));
	const auto context = Core::TextContext({ .session = &controller->session() });
	if (!emoji) {
		edit->field = box->addRow(object_ptr<Ui::InputField>(
			box,
			st::defaultInputField,
			Ui::InputField::Mode::MultiLine,
			TextValue(Phrase::BioHint),
			edit->bio));
	} else {
		edit->preview = box->addRow(object_ptr<Ui::FlatLabel>(
			box,
			rpl::single(QString()),
			st::boxLabel));
		const auto preview = [=] {
			edit->preview->setMarkedText(
				MarkedEmoji(edit->emoji ? QString(QChar(0xfffc)) : Text(Phrase::AddEmoji), edit->emoji),
				context);
		};
		preview();
		edit->picker = std::make_unique<Info::Profile::EmojiStatusPanel>();
		edit->picker->someCustomChosen() | rpl::on_next([=](
				Info::Profile::EmojiStatusPanel::CustomChosen chosen) {
			if (!chosen.id.collectible && chosen.id.documentId) {
				edit->emoji = chosen.id.documentId;
				preview();
			}
		}, box->lifetime());
		const auto choose = Settings::AddButtonWithIcon(
			box->verticalLayout(),
			TextValue(Phrase::AddEmoji),
			st::settingsButtonNoIcon);
		choose->setClickedCallback([=] {
			edit->picker->show({
				.controller = controller,
				.button = choose,
				.backgroundEmojiMode = true,
			});
		});
	}
	edit->bioError = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(QString()),
		st::boxLabel));
	const auto container = box->verticalLayout();
	if (!calendar) {
		Settings::AddButtonWithLabel(
			container,
			TextValue(Phrase::Duration),
			edit->duration.value() | rpl::map(DurationText),
			st::settingsButtonNoIcon
		)->setClickedCallback([=] { PickDuration(box, controller, edit); });
	} else {
		AddSlot(box, controller, edit);
	}
	edit->timeError = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(QString()),
		st::boxLabel));
	for (const auto up : { true, false }) {
		const auto button = Settings::AddButtonWithIcon(
			container,
			TextValue(up ? Phrase::MoveUp : Phrase::MoveDown),
			st::settingsButtonNoIcon);
		edit->position.value() | rpl::on_next([=](int position) {
			button->setDisabled(up ? position <= 0 : position >= count - (index >= 0));
		}, button->lifetime());
		button->setClickedCallback([=] {
			edit->position = std::clamp(edit->position.current() + (up ? -1 : 1),
				0,
				count - (index >= 0));
		});
	}
	if (index >= 0) {
		Settings::AddButtonWithIcon(
			container,
			TextValue(Phrase::Delete),
			st::settingsAttentionButton
		)->setClickedCallback([=] {
			SaveEntry(box, owner, controller, state, edit, emoji, index, true);
		});
	}
	box->addButton(TextValue(Phrase::Save), [=] {
		SaveEntry(box, owner, controller, state, edit, emoji, index);
	});
	box->addButton(TextValue(Phrase::Cancel), [=] { box->closeBox(); });
}

void RebuildList(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		bool emoji) {
	const auto list = state->lists[emoji];
	SyncEnabled(state, &controller->session(), false);
	list->clear();
	const auto count = emoji ? int(state->config.emoji.size()) : int(state->config.bios.size());
	for (auto index = 0; index != count; ++index) {
		const auto entry = list->add(object_ptr<Ui::SettingsButton>(
			list,
			rpl::single(EntryText(state->config, emoji, index)),
			st::settingsButtonNoIcon,
			Core::TextContext({ .session = &controller->session() })));
		entry->setAllowTextLines(kEntryLines);
		entry->setClickedCallback([=] {
			controller->show(Box(EntryBox, box, controller, state, emoji, index));
		});
	}
}

void AddSection(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		bool emoji) {
	const auto container = box->verticalLayout();
	const auto session = &controller->session();
	auto &options = emoji ? state->config.status : state->config.bio;
	Ui::AddSkip(container);
	Ui::AddSubsectionTitle(
		container,
		TextValue(emoji ? Phrase::Emoji : Phrase::Bios));
	state->status[emoji] = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(QString()),
		st::boxDividerLabel));
	Ui::AddSkip(container);
	const auto status = state->status[emoji];
	const auto updateStatus = [=] {
		status->setMarkedText(StatusText(session, emoji), Core::TextContext({ .session = session }));
		if (!state->busy) {
			SyncEnabled(state, session, true);
		}
	};
	Changes(session) | rpl::on_next(updateStatus, box->lifetime());
	Lang::GetInstance().updated() | rpl::on_next([=] {
		updateStatus();
		RebuildList(box, controller, state, emoji);
	}, box->lifetime());
	updateStatus();
	const auto enable = state->enabled[emoji] = box->addRow(object_ptr<Ui::Checkbox>(
		box,
		TextValue(Phrase::Enabled),
		options.enabled));
	enable->setDisabled(emoji && !session->premium());
	enable->checkedChanges() | rpl::on_next([=](bool enabled) {
		(emoji ? state->config.status : state->config.bio).enabled = enabled;
		Apply(box, controller, state);
	}, box->lifetime());
	const auto mode = container->lifetime().make_state<rpl::variable<Mode>>(options.mode);
	Settings::AddButtonWithLabel(
		container,
		TextValue(Phrase::Mode),
		mode->value() | rpl::map([](Mode mode) {
			return TextValue(mode == Mode::Circle ? Phrase::Circle : Phrase::Calendar);
		}) | rpl::flatten_latest(),
		st::settingsButtonNoIcon
	)->setClickedCallback([=] {
		controller->show(Box([=](not_null<Ui::GenericBox*> choice) {
			SingleChoiceBox(choice, {
				.title = TextValue(Phrase::Mode),
				.options = { Text(Phrase::Circle), Text(Phrase::Calendar) },
				.initialSelection = mode->current() == Mode::Circle ? 0 : 1,
				.callback = crl::guard(box, [=](int index) {
					*mode = index == 0 ? Mode::Circle : Mode::Calendar;
					(emoji ? state->config.status : state->config.bio).mode = mode->current();
					RebuildList(box, controller, state, emoji);
					Apply(box, controller, state);
				}),
			});
		}));
	});
	const auto wrap = container->add(object_ptr<Ui::SlideWrap<Ui::Checkbox>>(
		container,
		object_ptr<Ui::Checkbox>(
			container,
			TextValue(Phrase::Random),
			options.random),
		st::boxRowPadding));
	const auto random = wrap->entity();
	mode->value() | rpl::on_next([=](Mode mode) {
		wrap->toggle(mode == Mode::Circle, anim::type::instant);
	}, wrap->lifetime());
	random->checkedChanges() | rpl::on_next([=](bool random) {
		(emoji ? state->config.status : state->config.bio).random = random;
		Apply(box, controller, state);
	}, box->lifetime());
	state->lists[emoji] = container->add(
		object_ptr<Ui::VerticalLayout>(container));
	RebuildList(box, controller, state, emoji);
	if (!emoji || session->premium()) {
		Settings::AddButtonWithIcon(
			container,
			TextValue(emoji ? Phrase::AddEmoji : Phrase::AddBio),
			st::settingsButtonNoIcon
		)->setClickedCallback([=] {
			const auto count = emoji ? state->config.emoji.size() : state->config.bios.size();
			if (count >= 30) {
				state->error->setText(Text(Phrase::Limit));
				return;
			}
			controller->show(Box(EntryBox, box, controller, state, emoji, -1));
		});
	} else {
		box->addRow(object_ptr<Ui::FlatLabel>(
			box,
			TextValue(Phrase::Premium),
			st::boxDividerLabel));
	}
	Ui::AddSkip(container);
	Ui::AddDivider(container);
}

void Fill(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	const auto state = box->lifetime().make_state<BoxState>();
	state->config = GetConfig(&controller->session());
	box->setTitle(TextValue(Phrase::Title));
	box->setWidth(st::boxWideWidth);
	AddSection(box, controller, state, false);
	AddSection(box, controller, state, true);
	state->error = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(QString()),
		st::boxLabel));
	Settings::AddButtonWithIcon(
		box->verticalLayout(),
		TextValue(Phrase::Disable),
		st::settingsButtonNoIcon
	)->setClickedCallback([=] {
		state->config.bio.enabled = state->config.status.enabled = false;
		SyncEnabled(state, &controller->session(), false);
		Apply(box, controller, state);
	});
	Ui::AddSkip(box->verticalLayout());
	Ui::AddDividerText(box->verticalLayout(), TextValue(Phrase::Description));
	box->addButton(TextValue(Phrase::Close), [=] { box->closeBox(); });
}

} // namespace

void Show(not_null<Window::SessionController*> controller) {
	controller->show(Box<Ui::GenericBox>(Fill, controller));
}

} // namespace AyuRotation
