#include "ayu/hq_online.h"

#include "ayu/hq_online_lang.h"
#include "ayu/hq_online_policy.h"
#include "base/timer.h"
#include "base/unixtime.h"
#include "data/data_changes.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "rpl/event_stream.h"
#include "rpl/variable.h"
#include "settings/settings_common.h"
#include "storage/storage_account.h"
#include "ui/layers/generic_box.h"
#include "ui/vertical_list.h"
#include "ui/widgets/buttons.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_settings.h"

namespace Ayu::Online {
namespace {

constexpr auto kEnabledPref = "hqgram/online/enabled";
constexpr auto kRefreshDelay = crl::time(500);

struct State {
	rpl::variable<bool> enabled = false;
	rpl::variable<int> count = 0;
	std::vector<not_null<UserData*>> users;
	rpl::event_stream<> changes;
	base::Timer timer;
};

std::map<Main::Session*, std::unique_ptr<State>> States;

void Refresh(not_null<Main::Session*> session);

State &GetState(not_null<Main::Session*> session) {
	auto &state = States[session];
	if (!state) {
		state = std::make_unique<State>();
		state->enabled = session->local().readPref<bool>(kEnabledPref, false);
		state->timer.setCallback([=] { Refresh(session); });
		const auto schedule = [=] {
			auto &state = GetState(session);
			if (state.enabled.current()
				&& (!state.timer.isActive()
					|| state.timer.remainingTime() > kRefreshDelay)) {
				state.timer.callOnce(kRefreshDelay);
			}
		};
		session->changes().peerUpdates(
			Data::PeerUpdate::Flag::OnlineStatus
				| Data::PeerUpdate::Flag::IsContact
				| Data::PeerUpdate::Flag::IsBot
				| Data::PeerUpdate::Flag::UnavailableReason
		) | rpl::on_next(schedule, session->lifetime());
		session->data().chatsListChanges(
		) | rpl::on_next(schedule, session->lifetime());
		session->data().contactsLoaded().value(
		) | rpl::on_next(schedule, session->lifetime());
		session->lifetime().add([session] { States.erase(session); });
		if (state->enabled.current()) {
			state->timer.callOnce(0);
		}
	}
	return *state;
}

void Refresh(not_null<Main::Session*> session) {
	auto &state = GetState(session);
	state.timer.cancel();
	auto users = std::vector<not_null<UserData*>>();
	const auto now = base::unixtime::now();
	auto expires = TimeId(0);
	if (state.enabled.current()) {
		session->data().enumerateUsers([&](not_null<UserData*> user) {
			const auto history = session->data().historyLoaded(user);
			const auto status = user->lastseen();
			if (!Eligible(
					user->isContact(),
					history && history->inChatList(),
					user->isSelf()
						|| user->isBot()
						|| user->isServiceUser()
						|| user->isInaccessible(),
					!status.isHidden(),
					status.onlineTill(),
					now)) {
				return;
			}
			users.push_back(user);
			const auto till = status.onlineTill();
			expires = expires ? std::min(expires, till) : till;
		});
	}
	if (state.users != users) {
		state.users = std::move(users);
		state.count = int(state.users.size());
		state.changes.fire({});
	}
	if (expires) {
		state.timer.callOnce((crl::time(expires) - now) * 1000);
	}
}

void FillList(
		not_null<Ui::VerticalLayout*> layout,
		not_null<Window::SessionController*> controller,
		not_null<Ui::GenericBox*> box) {
	layout->clear();
	const auto session = &controller->session();
	const auto &users = GetState(session).users;
	Ui::AddDividerText(
		layout,
		TextValue(users.empty() ? Phrase::Empty : Phrase::LocalOnly));
	for (const auto user : users) {
		auto name = session->changes().peerFlagsValue(
			user,
			Data::PeerUpdate::Flag::Name
		) | rpl::map([=] { return user->name(); });
		Settings::AddButtonWithIcon(
			layout,
			std::move(name),
			st::settingsButtonNoIcon
		)->setClickedCallback([=] {
			box->closeBox();
			controller->showPeerHistory(user);
		});
	}
}

} // namespace

bool Enabled(not_null<Main::Session*> session) {
	return GetState(session).enabled.current();
}

void SetEnabled(not_null<Main::Session*> session, bool enabled) {
	auto &state = GetState(session);
	if (state.enabled.current() != enabled) {
		state.enabled = enabled;
		session->local().writePref<bool>(kEnabledPref, enabled);
		Refresh(session);
	}
}

rpl::producer<bool> EnabledValue(not_null<Main::Session*> session) {
	return GetState(session).enabled.value();
}

rpl::producer<int> CountValue(not_null<Main::Session*> session) {
	return GetState(session).count.value();
}

void ShowList(not_null<Window::SessionController*> controller) {
	const auto session = &controller->session();
	Refresh(session);
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(TextValue(Phrase::Setting));
		const auto layout = box->verticalLayout();
		GetState(session).changes.events_starting_with(
			{}
		) | rpl::on_next([=] {
			FillList(layout, controller, box);
		}, box->lifetime());
		box->addButton(tr::lng_close(), [=] { box->closeBox(); });
	}));
}

} // namespace Ayu::Online
