#include "ayu/ui/settings/hq_archive_settings.h"

#include "ayu/hq_ui_lang.h"

#include "ayu/features/archive/hq_archive_policy.h"
#include "ayu/hq_retention_lang.h"
#include "ayu/ui/boxes/hq_archive_search_box.h"
#include "main/main_session.h"
#include "settings/settings_common.h"
#include "ui/boxes/single_choice_box.h"
#include "ui/boxes/confirm_box.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/labels.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_settings.h"

namespace Ayu::Archive {
namespace {

QString SizeText(int64 bytes) {
	return (bytes < 1024 * 1024 * 1024)
		? UiText(UiPhrase::MiB).arg(double(bytes) / (1024 * 1024), 0, 'f', 1)
		: UiText(UiPhrase::GiB).arg(double(bytes) / (1024 * 1024 * 1024), 0, 'f', 2);
}

QString LimitText(int limitMiB) {
	return limitMiB ? SizeText(int64(limitMiB) * 1024 * 1024)
		: Text(ArchivePhrase::Unlimited);
}

void AddDescription(not_null<Ui::GenericBox*> box, ArchivePhrase phrase) {
	box->addRow(object_ptr<Ui::FlatLabel>(
		box->verticalLayout(),
		TextValue(phrase),
		st::boxLabel));
}

void FillSettings(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	const auto session = &controller->session();
	const auto container = box->verticalLayout();
	box->setTitle(TextValue(ArchivePhrase::Title));
	box->setWidth(st::boxWidth);
	AddDescription(box, ArchivePhrase::Categories);
	for (const auto &[category, phrase] : std::array{
		std::pair(Category::Personal, ArchivePhrase::Personal),
		std::pair(Category::Groups, ArchivePhrase::Groups),
		std::pair(Category::Channels, ArchivePhrase::Channels),
		std::pair(Category::Bots, ArchivePhrase::Bots),
	}) {
		const auto check = box->addRow(object_ptr<Ui::Checkbox>(
			container,
			TextValue(phrase),
			CategoryEnabled(session, category)));
		check->checkedChanges() | rpl::on_next([=](bool enabled) {
			SetCategoryEnabled(session, category, enabled);
		}, check->lifetime());
	}

	struct State {
		rpl::variable<int> limit;
		rpl::variable<QString> usage;
	};
	const auto state = box->lifetime().make_state<State>();
	state->limit = LimitMiB(session);
	state->usage = Text(ArchivePhrase::Calculating);
	const auto limitButton = Settings::AddButtonWithLabel(
		container,
		TextValue(ArchivePhrase::Limit),
		state->limit.value() | rpl::map(LimitText),
		st::settingsButtonNoIcon);
	limitButton->setClickedCallback([=] {
		auto options = std::vector<QString>();
		for (const auto limit : kLimitsMiB) {
			options.push_back(LimitText(limit));
		}
		const auto position = ranges::find(kLimitsMiB, state->limit.current());
		const auto selected = (position == kLimitsMiB.end())
			? int(kLimitsMiB.size() - 1)
			: int(position - kLimitsMiB.begin());
		controller->show(Box([=](not_null<Ui::GenericBox*> choice) {
			SingleChoiceBox(choice, {
				.title = TextValue(ArchivePhrase::Limit),
				.options = options,
				.initialSelection = selected,
				.callback = crl::guard(box, [=](int index) {
					const auto limit = kLimitsMiB[index];
					SetLimitMiB(session, limit);
					state->limit = limit;
				}),
			});
		}));
	});
	AddDescription(box, ArchivePhrase::TextsKept);
	AddDescription(box, ArchivePhrase::Usage);
	box->addRow(object_ptr<Ui::FlatLabel>(
		container,
		state->usage.value(),
		st::boxLabel));
	RequestUsage(session, crl::guard(box, [=](Usage usage) {
		state->usage = Text(ArchivePhrase::Metadata)
			+ u" — "_q + SizeText(usage.metadata)
			+ u"\n"_q + Text(ArchivePhrase::Attachments)
			+ u" — "_q + SizeText(usage.attachments);
	}));
	Settings::AddButtonWithIcon(
		container,
		TextValue(ArchivePhrase::Search),
		st::settingsButtonNoIcon
	)->setClickedCallback([=] { ShowSearch(controller); });
	Settings::AddButtonWithIcon(
		container,
		TextValue(ArchivePhrase::Clear),
		st::settingsButtonNoIcon
	)->setClickedCallback([=] {
		controller->show(Ui::MakeConfirmBox({
			.text = TextValue(ArchivePhrase::ClearConfirm),
			.confirmed = crl::guard(box, [=](Fn<void()> close) {
				close();
				state->usage = Text(ArchivePhrase::Calculating);
				ClearAccount(session, crl::guard(box, [=] {
					RequestUsage(session, crl::guard(box, [=](Usage usage) {
						state->usage = Text(ArchivePhrase::Metadata)
							+ u" — "_q + SizeText(usage.metadata)
							+ u"\n"_q + Text(ArchivePhrase::Attachments)
							+ u" — "_q + SizeText(usage.attachments);
					}));
				}));
			}),
			.confirmText = TextValue(ArchivePhrase::Clear),
		}));
	});
	AddDescription(box, ArchivePhrase::HqbUnavailable);
	box->addButton(TextValue(ArchivePhrase::Close), [=] { box->closeBox(); });
}

} // namespace

void ShowSettings(not_null<Window::SessionController*> controller) {
	controller->show(Box(FillSettings, controller));
}

void ShowChatSettings(
		not_null<Window::SessionController*> controller,
		not_null<PeerData*> peer) {
	const auto options = std::vector{
		Text(ArchivePhrase::Default),
		Text(ArchivePhrase::Enabled),
		Text(ArchivePhrase::Disabled),
	};
	const auto rules = std::array{ Rule::Default, Rule::Enabled, Rule::Disabled };
	const auto selected = int(ranges::find(rules, ChatRule(peer)) - rules.begin());
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		SingleChoiceBox(box, {
			.title = TextValue(ArchivePhrase::ChatSettings),
			.options = options,
			.initialSelection = selected,
			.callback = [=](int index) { SetChatRule(peer, rules[index]); },
		});
		AddDescription(box, ArchivePhrase::ChatExplanation);
	}));
}

} // namespace Ayu::Archive
