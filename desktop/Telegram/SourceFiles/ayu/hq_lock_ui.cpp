#include "ayu/hq_lock_ui.h"

#include "ayu/hq_lock.h"
#include "ayu/hq_lock_lang.h"
#include "ayu/hq_unlock.h"
#include "boxes/peer_list_controllers.h"
#include "crl/crl_on_main.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "history/history.h"
#include "main/main_domain.h"
#include "main/main_session.h"
#include "settings/settings_common.h"
#include "storage/storage_domain.h"
#include "ui/boxes/single_choice_box.h"
#include "ui/layers/generic_box.h"
#include "ui/vertical_list.h"
#include "ui/widgets/buttons.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_settings.h"

namespace AyuLock {
namespace {

class ChatPicker final : public ChatsListBoxController {
public:
	ChatPicker(
		not_null<Main::Session*> session,
		Fn<void(not_null<PeerData*>)> chosen);
	Main::Session &session() const override;
	void rowClicked(not_null<PeerListRow*> row) override;

protected:
	void prepareViewHook() override;
	std::unique_ptr<Row> createRow(not_null<History*> history) override;

private:
	const not_null<Main::Session*> _session;
	Fn<void(not_null<PeerData*>)> _chosen;

};

ChatPicker::ChatPicker(
	not_null<Main::Session*> session,
	Fn<void(not_null<PeerData*>)> chosen)
: ChatsListBoxController(session)
, _session(session)
, _chosen(std::move(chosen)) {
}

Main::Session &ChatPicker::session() const {
	return *_session;
}

void ChatPicker::rowClicked(not_null<PeerListRow*> row) {
	auto chosen = _chosen;
	chosen(row->peer());
}

void ChatPicker::prepareViewHook() {
	delegate()->peerListSetTitle(rpl::single(Text(Phrase::Add)));
}

std::unique_ptr<ChatPicker::Row> ChatPicker::createRow(
		not_null<History*> history) {
	return Locked(history->peer) ? nullptr : std::make_unique<Row>(history);
}

QString DelayText(Delay delay) {
	switch (delay) {
	case Delay::Immediate: return Text(Phrase::Immediate);
	case Delay::FiveMinutes: return Text(Phrase::FiveMinutes);
	case Delay::Minimize: return Text(Phrase::Minimize);
	}
	Unexpected("Chat lock delay.");
}

void Apply(
		not_null<Window::SessionController*> controller,
		not_null<PeerData*> peer,
		bool locked) {
	SetLocked(peer, locked);
	controller->showToast(Text(locked ? Phrase::Added : Phrase::Removed));
}

void ChooseDelay(not_null<Window::SessionController*> controller) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		SingleChoiceBox(box, {
			.title = rpl::single(Text(Phrase::Delay)),
			.options = std::vector<QString>{
				DelayText(Delay::Immediate),
				DelayText(Delay::FiveMinutes),
				DelayText(Delay::Minimize),
			},
			.initialSelection = int(GetDelay(&controller->session())),
			.callback = crl::guard(controller, [=](int index) {
				SetDelay(&controller->session(), Delay(index));
			}),
		});
	}), Ui::LayerOption::KeepOther);
}

void ChooseChat(not_null<Window::SessionController*> controller) {
	const auto weak = std::make_shared<base::weak_qptr<Ui::BoxContent>>();
	*weak = controller->show(Box<PeerListBox>(
		std::make_unique<ChatPicker>(
			&controller->session(),
			crl::guard(controller, [=](not_null<PeerData*> peer) {
				if (*weak) {
					(*weak)->closeBox();
				}
				Apply(controller, peer, true);
			})),
		[](not_null<PeerListBox*> box) {
			box->addButton(rpl::single(Text(Phrase::Cancel)), [=] {
				box->closeBox();
			});
		}), Ui::LayerOption::KeepOther);
}

void FillSettings(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	Cancelled() | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
	box->setTitle(rpl::single(SettingsText()));
	box->setWidth(st::boxWidth);
	const auto session = &controller->session();
	const auto layout = box->verticalLayout();
	Ui::AddDividerText(layout, rpl::single(Text(Phrase::Local)));
	Settings::AddButtonWithLabel(
		layout,
		rpl::single(Text(Phrase::Delay)),
		rpl::single(rpl::empty) | rpl::then(
			Changes(session)
		) | rpl::map([=] {
			return DelayText(GetDelay(session));
		}),
		st::settingsButton
	)->setClickedCallback([=] {
		ChooseDelay(controller);
	});
	Settings::AddButtonWithIcon(
		layout,
		rpl::single(Text(Phrase::Add)),
		st::settingsButton
	)->setClickedCallback([=] {
		ChooseChat(controller);
	});
	const auto rows = box->addRow(object_ptr<Ui::VerticalLayout>(layout));
	rpl::single(rpl::empty) | rpl::then(
		Changes(session)
	) | rpl::on_next([=] {
		rows->clear();
		if (Failed(session)) {
			Ui::AddDividerText(rows, rpl::single(Text(Phrase::Failed)));
			return;
		}
		const auto ids = LockedIds(session);
		if (ids.empty()) {
			Ui::AddDividerText(rows, rpl::single(Text(Phrase::Empty)));
		}
		for (const auto id : ids) {
			const auto peer = session->data().peer(id);
			const auto name = peer->name();
			Settings::AddButtonWithLabel(
				rows,
				rpl::single(name.isEmpty() ? QString::number(id.value) : name),
				rpl::single(Text(Phrase::Remove)),
				st::settingsButton
			)->setClickedCallback([=] {
				Apply(controller, peer, false);
			});
		}
	}, box->lifetime());
	box->addButton(rpl::single(Text(Phrase::Close)), [=] {
		box->closeBox();
	});
}

} // namespace

void ShowSettings(not_null<Window::SessionController*> controller) {
	Verify(controller, crl::guard(controller, [=] {
		ForgetDeletedSecretChats(&controller->session());
		controller->show(Box<Ui::GenericBox>(FillSettings, controller));
	}));
}

void Toggle(
		not_null<Window::SessionController*> controller,
		not_null<PeerData*> peer) {
	const auto lock = !Locked(peer);
	const auto apply = crl::guard(controller, [=] {
		Apply(controller, peer, lock);
	});
	if (lock && controller->session().domain().local().hasPasscode()) {
		apply();
	} else {
		Verify(controller, apply);
	}
}

QString ActionText(not_null<PeerData*> peer) {
	return Text(Locked(peer) ? Phrase::Remove : Phrase::Lock);
}

QString SettingsText() {
	return Text(Phrase::Settings);
}

QString ClosedText() {
	return u"🔒 "_q + Text(Phrase::Closed);
}

} // namespace AyuLock
