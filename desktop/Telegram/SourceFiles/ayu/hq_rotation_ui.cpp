#include "ayu/hq_rotation.h"

#include "ayu/hq_rotation_lang.h"
#include "ayu/hq_rotation_policy.h"
#include "base/weak_ptr.h"
#include "core/ui_integration.h"
#include "data/stickers/data_custom_emoji.h"
#include "data/data_emoji_statuses.h"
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
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_settings.h"

namespace AyuRotation {
namespace {

struct BoxState {
	Config config;
	Ui::InputField *bios = nullptr;
	Ui::FlatLabel *emojiLabel = nullptr;
	Ui::FlatLabel *emojiPreview = nullptr;
	rpl::variable<int> interval = 10800;
	std::unique_ptr<Info::Profile::EmojiStatusPanel> picker;
	bool busy = false;
};

QString IntervalText(int seconds) {
	for (const auto &[interval, phrase] : std::array{
		std::pair(1800, Phrase::Minutes30),
		std::pair(3600, Phrase::Hour),
		std::pair(10800, Phrase::Hours3),
		std::pair(21600, Phrase::Hours6),
		std::pair(86400, Phrase::Day),
	}) {
		if (interval == seconds) {
			return Text(phrase);
		}
	}
	return Text(Phrase::Hours3);
}

QString StatusText(Status status) {
	switch (status) {
	case Status::Stopped: return Text(Phrase::Stopped);
	case Status::Active: return Text(Phrase::Active);
	case Status::Restoring: return Text(Phrase::Restoring);
	case Status::Manual: return Text(Phrase::Manual);
	case Status::Failed: return Text(Phrase::Failed);
	}
	Unexpected("Unknown rotation status.");
}

void UpdateEmoji(
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state) {
	state->emojiLabel->setText(Text(Phrase::Emoji).arg(state->config.emoji.size()));
	auto text = TextWithEntities();
	for (const auto id : state->config.emoji) {
		text.entities.push_back({
			EntityType::CustomEmoji,
			int(text.text.size()),
			1,
			Data::SerializeCustomEmojiId(id),
		});
		text.text += u"0 "_q;
	}
	state->emojiPreview->setMarkedText(
		text,
		Core::TextContext({ .session = &controller->session() }));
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
		box->closeBox();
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
		controller->showToast(Text((result == ConfigureResult::Invalid)
			? Phrase::Invalid
			: Phrase::Failed));
	}
}

void Apply(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<BoxState*> state,
		bool replaceCollectible) {
	if (state->busy) {
		return;
	}
	state->config.bios.clear();
	const auto lines = state->bios->getTextWithTags().text.split('\n');
	for (const auto &line : lines) {
		if (!line.isEmpty()) {
			state->config.bios.push_back(TextUtilities::PrepareForSending(line));
		}
	}
	state->config.enabled = true;
	state->config.interval = state->interval.current();
	state->busy = true;
	Configure(
		&controller->session(),
		state->config,
		replaceCollectible,
		crl::guard(box, [=](ConfigureResult result) {
			Configured(box, controller, state, result);
		}));
}

void Fill(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	const auto session = &controller->session();
	const auto state = box->lifetime().make_state<BoxState>();
	state->config = GetConfig(session);
	state->interval = state->config.interval;
	box->setTitle(TextValue(Phrase::Title));
	box->setWidth(st::boxWideWidth);
	box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		TextValue(Phrase::Description),
		st::boxLabel));
	const auto status = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(StatusText(CurrentStatus(session))),
		st::boxLabel));
	Changes(session) | rpl::on_next([=] {
		status->setText(StatusText(CurrentStatus(session)));
	}, box->lifetime());
	box->addRow(object_ptr<Ui::FlatLabel>(box, TextValue(Phrase::Bios), st::boxLabel));
	state->bios = box->addRow(object_ptr<Ui::InputField>(
		box,
		st::defaultInputField,
		Ui::InputField::Mode::MultiLine,
		TextValue(Phrase::BiosHint)));
	state->bios->setText(state->config.bios.join('\n'));
	state->emojiLabel = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(QString()),
		st::boxLabel));
	state->emojiPreview = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::single(QString()),
		st::boxLabel));
	UpdateEmoji(controller, state);
	const auto container = box->verticalLayout();
	if (session->premium()) {
		state->picker = std::make_unique<Info::Profile::EmojiStatusPanel>();
		state->picker->someCustomChosen() | rpl::on_next([=](
				Info::Profile::EmojiStatusPanel::CustomChosen chosen) {
			if (!chosen.id.collectible && chosen.id.documentId
				&& !ranges::contains(state->config.emoji, chosen.id.documentId)) {
				state->config.emoji.push_back(chosen.id.documentId);
				UpdateEmoji(controller, state);
			}
		}, box->lifetime());
		const auto add = Settings::AddButtonWithIcon(
			container,
			TextValue(Phrase::AddEmoji),
			st::settingsButtonNoIcon);
		add->setClickedCallback([=] {
			state->picker->show({
				.controller = controller,
				.button = add,
				.backgroundEmojiMode = true,
			});
		});
		Settings::AddButtonWithIcon(
			container,
			TextValue(Phrase::RemoveLast),
			st::settingsButtonNoIcon
		)->setClickedCallback([=] {
			if (!state->config.emoji.empty()) {
				state->config.emoji.pop_back();
				UpdateEmoji(controller, state);
			}
		});
		Settings::AddButtonWithIcon(
			container,
			TextValue(Phrase::ClearEmoji),
			st::settingsButtonNoIcon
		)->setClickedCallback([=] {
			state->config.emoji.clear();
			UpdateEmoji(controller, state);
		});
	} else {
		state->config.emoji.clear();
		box->addRow(object_ptr<Ui::FlatLabel>(
			box,
			TextValue(Phrase::Premium),
			st::boxLabel));
	}
	const auto interval = Settings::AddButtonWithLabel(
		container,
		TextValue(Phrase::Interval),
		state->interval.value() | rpl::map(IntervalText),
		st::settingsButtonNoIcon);
	interval->setClickedCallback([=] {
		auto options = std::vector<QString>();
		for (const auto interval : kIntervals) {
			options.push_back(IntervalText(interval));
		}
		const auto position = ranges::find(kIntervals, state->interval.current());
		controller->show(Box([=](not_null<Ui::GenericBox*> choice) {
			SingleChoiceBox(choice, {
				.title = TextValue(Phrase::Interval),
				.options = options,
				.initialSelection = int(position - kIntervals.begin()),
				.callback = crl::guard(box, [=](int index) {
					state->interval = kIntervals[index];
				}),
			});
		}));
	});
	const auto random = box->addRow(object_ptr<Ui::Checkbox>(
		box,
		TextValue(Phrase::Random),
		state->config.random));
	random->checkedChanges() | rpl::on_next([=](bool enabled) {
		state->config.random = enabled;
	}, box->lifetime());
	Settings::AddButtonWithIcon(
		container,
		TextValue(Phrase::Disable),
		st::settingsButtonNoIcon
	)->setClickedCallback([=] { Disable(session); });
	box->addButton(TextValue(Phrase::Enable), [=] { Apply(box, controller, state); });
	box->addButton(TextValue(Phrase::Close), [=] { box->closeBox(); });
}

} // namespace

void Show(not_null<Window::SessionController*> controller) {
	controller->show(Box<Ui::GenericBox>(Fill, controller));
}

} // namespace AyuRotation
