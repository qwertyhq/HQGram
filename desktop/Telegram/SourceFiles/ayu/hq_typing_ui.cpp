#include "ayu/hq_typing.h"

#include "ayu/hq_typing_lang.h"
#include "crl/crl_on_main.h"
#include "data/data_peer.h"
#include "data/data_user.h"
#include "main/main_session.h"
#include "lang/lang_keys.h"
#include "rpl/variable.h"
#include "settings/settings_common.h"
#include "ui/boxes/single_choice_box.h"
#include "ui/layers/generic_box.h"
#include "ui/vertical_list.h"
#include "ui/widgets/buttons.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_settings.h"

namespace AyuTyping {
namespace {

struct Choice {
	rpl::variable<Action> action = Action::Off;
	rpl::variable<Duration> duration = Duration::Hour;
};

void FillChats(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	box->setTitle(rpl::single(Text(Phrase::Chats)));
	box->setWidth(st::boxWidth);
	const auto layout = box->verticalLayout();
	const auto rows = box->addRow(object_ptr<Ui::VerticalLayout>(layout));
	const auto refresh = [=] {
		while (rows->count()) {
			delete rows->widgetAt(0);
		}
		const auto peers = List();
		if (peers.empty()) {
			Ui::AddDividerText(rows, rpl::single(Text(Phrase::Empty)));
		}
		for (const auto raw : peers) {
			const auto peer = not_null<PeerData*>(raw);
			Settings::AddButtonWithLabel(
				rows,
				rpl::single(peer->name()
					+ u" · "_q + peer->session().user()->name()),
				rpl::single(Label(Current(peer))),
				st::settingsButton
			)->setClickedCallback([=] {
				ShowChatSettings(controller, peer);
			});
		}
	};
	refresh();
	Changes() | rpl::on_next(refresh, box->lifetime());
	Ui::AddDividerText(layout, rpl::single(Text(Phrase::Precedence)));
	box->addButton(rpl::single(Text(Phrase::StopAll)), [] { StopAll(); });
	box->addButton(rpl::single(Text(Phrase::Close)), [=] { box->closeBox(); });
}

} // namespace

void ShowChatSettings(
		not_null<Window::SessionController*> controller,
		not_null<PeerData*> peer) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text(Phrase::Title)));
		box->setWidth(st::boxWidth);
		const auto layout = box->verticalLayout();
		const auto choice = box->lifetime().make_state<Choice>();
		choice->action = Current(peer);
		Ui::AddDividerText(layout, rpl::single(peer->name()));
		Settings::AddButtonWithLabel(
			layout,
			rpl::single(Text(Phrase::Title)),
			choice->action.value() | rpl::map([](Action action) {
				return Label(action);
			}),
			st::settingsButton
		)->setClickedCallback([=] {
			controller->show(Box([=](not_null<Ui::GenericBox*> child) {
				SingleChoiceBox(child, {
					.title = rpl::single(Text(Phrase::Title)),
					.options = std::vector<QString>{
						Label(Action::Off),
						Label(Action::Typing),
						Label(Action::Voice),
						Label(Action::Round),
						Label(Action::Sticker),
					},
					.initialSelection = int(choice->action.current()),
					.callback = crl::guard(box, [=](int index) {
						choice->action = Action(index);
					}),
				});
			}), Ui::LayerOption::KeepOther);
		});
		Settings::AddButtonWithLabel(
			layout,
			rpl::single(Text(Phrase::Duration)),
			choice->duration.value() | rpl::map([](Duration duration) {
				return Label(duration);
			}),
			st::settingsButton
		)->setClickedCallback([=] {
			controller->show(Box([=](not_null<Ui::GenericBox*> child) {
				SingleChoiceBox(child, {
					.title = rpl::single(Text(Phrase::Duration)),
					.options = std::vector<QString>{
						Label(Duration::QuarterHour),
						Label(Duration::Hour),
						Label(Duration::UntilOff),
					},
					.initialSelection = int(choice->duration.current()),
					.callback = crl::guard(box, [=](int index) {
						choice->duration = Duration(index);
					}),
				});
			}), Ui::LayerOption::KeepOther);
		});
		Ui::AddDividerText(layout, rpl::single(Text(Phrase::Precedence)));
		box->addButton(rpl::single(Text(Phrase::Save)), [=] {
			const auto action = choice->action.current();
			if (!Set(peer, action, choice->duration.current())) {
				controller->showToast(Text(Available(peer)
					? Phrase::Limit
					: Phrase::Unavailable));
				return;
			}
			box->closeBox();
		});
		box->addButton(rpl::single(Text(Phrase::Cancel)), [=] {
			box->closeBox();
		});
	}), Ui::LayerOption::KeepOther);
}

void ShowChats(not_null<Window::SessionController*> controller) {
	controller->show(Box<Ui::GenericBox>(FillChats, controller));
}

} // namespace AyuTyping
