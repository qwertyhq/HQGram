#include "ayu/hq_lock.h"
#include "ayu/hq_lock_storage.h"
#include "ayu/hq_unlock.h"

#include "base/timer.h"
#include "core/application.h"
#include "data/data_channel.h"
#include "data/data_chat.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "main/main_account.h"
#include "main/main_domain.h"
#include "main/main_session.h"
#include "mainwidget.h"
#include "rpl/event_stream.h"
#include "storage/storage_account.h"
#include "storage/storage_domain.h"
#include "window/main_window.h"
#include "window/window_controller.h"
#include "window/window_session_controller.h"

namespace AyuLock {
namespace {

constexpr auto kPref = "hqgram/locked-chats";
constexpr auto kTrackEach = crl::time(500);

struct State {
	Policy policy;
	base::Timer timer;
	base::Timer tracker;
	rpl::event_stream<> changes;
};

std::map<Main::Session*, std::unique_ptr<State>> States;
bool ApplicationHidden = false;

[[nodiscard]] bool HasPasscode(not_null<Main::Session*> session) {
	return session->domain().local().hasPasscode();
}

// A group keeps one state with the supergroup it was upgraded to.
[[nodiscard]] Policy::Id IdOf(not_null<PeerData*> peer) {
	return peer->migrateToOrMe()->id.value;
}

[[nodiscard]] Policy::Id IdOf(
		not_null<Main::Session*> session,
		Policy::Id id) {
	const auto peer = session->data().peerLoaded(PeerId(uint64(id)));
	return peer ? IdOf(peer) : id;
}

void Load(not_null<Main::Session*> session, Policy &policy) {
	auto &local = session->local();
	if (local.prefsReadFailed()) {
		policy.failed = true;
	} else {
		Decode(
			policy,
			local.readPref<QByteArray>(kPref),
			session->uniqueId());
	}
	if (policy.failed && !HasPasscode(session)) {
		policy.recover();
		local.forgetFailedPrefs();
	}
}

void Save(not_null<Main::Session*> session, State &state) {
	auto &local = session->local();
	local.forgetFailedPrefs();
	local.writePref<QByteArray>(
		kPref,
		Encode(state.policy, session->uniqueId()));
	local.flushPrefs();
	state.changes.fire({});
}

[[nodiscard]] bool Visible(
		not_null<Main::Session*> session,
		Policy::Id id,
		QWidget *except = nullptr) {
	if (ApplicationHidden) {
		return false;
	}
	auto result = false;
	Core::App().enumerateWindows([&](not_null<Window::Controller*> window) {
		const auto controller = window->sessionController();
		const auto widget = window->widget();
		if (result
			|| !controller
			|| &controller->session() != session
			|| widget == except
			|| !widget->isVisible()
			|| widget->isMinimized()) {
			return;
		}
		result = controller->content()->showsChat([&](PeerData *peer) {
			return peer && (IdOf(peer) == id);
		});
	});
	return result;
}

// Closes what is due and plans the next check.
void Refresh(State &state, bool changed = false) {
	const auto now = crl::now();
	auto &policy = state.policy;
	changed |= policy.expire(now);
	auto next = Policy::Time(0);
	for (const auto &[id, opened] : policy.opened) {
		if (opened.until && (!next || next > opened.until)) {
			next = opened.until;
		}
	}
	state.timer.cancel();
	if (next) {
		state.timer.callOnce(next - now);
	}
	if (policy.opened.empty()) {
		state.tracker.cancel();
	} else if (!state.tracker.isActive()) {
		state.tracker.callEach(kTrackEach);
	}
	if (changed) {
		state.changes.fire({});
	}
}

void Track(not_null<Main::Session*> session, State &state) {
	auto &policy = state.policy;
	const auto now = crl::now();
	const auto was = policy.opened.size();
	auto ids = std::vector<Policy::Id>();
	for (const auto &[id, opened] : policy.opened) {
		ids.push_back(id);
	}
	for (const auto id : ids) {
		policy.track(id, Visible(session, id), now);
	}
	Refresh(state, policy.opened.size() != was);
}

State &Get(not_null<Main::Session*> session) {
	auto &entry = States[session];
	if (!entry) {
		entry = std::make_unique<State>();
		const auto state = entry.get();
		Load(session, state->policy);
		state->timer.setCallback([=] { Refresh(*state); });
		state->tracker.setCallback([=] { Track(session, *state); });
		session->lifetime().add([=] { States.erase(session); });
	}
	return *entry;
}

} // namespace

bool Closed(not_null<PeerData*> peer) {
	const auto session = &peer->session();
	return Get(session).policy.closed(IdOf(peer), crl::now())
		&& HasPasscode(session);
}

bool Locked(not_null<PeerData*> peer) {
	const auto session = &peer->session();
	return Get(session).policy.needsCode(IdOf(peer)) && HasPasscode(session);
}

bool Failed(not_null<Main::Session*> session) {
	return Get(session).policy.failed && HasPasscode(session);
}

std::set<PeerId> LockedIds(not_null<Main::Session*> session) {
	auto result = std::set<PeerId>();
	for (const auto id : Get(session).policy.locked) {
		// The supergroup is in the list instead of its old group.
		if (IdOf(session, id) == id) {
			result.emplace(PeerId(uint64(id)));
		}
	}
	return result;
}

std::set<PeerId> ClosedIds(not_null<Main::Session*> session) {
	auto result = std::set<PeerId>();
	if (!HasPasscode(session)) {
		return result;
	}
	const auto &policy = Get(session).policy;
	const auto now = crl::now();
	if (policy.failed) {
		for (const auto &[id, opened] : policy.opened) {
			if (!policy.closed(id, now)) {
				result.emplace(PeerId(uint64(id)));
			}
		}
		return result;
	}
	for (const auto id : policy.locked) {
		if (policy.closed(IdOf(session, id), now)) {
			result.emplace(PeerId(uint64(id)));
		}
	}
	return result;
}

Delay GetDelay(not_null<Main::Session*> session) {
	return Get(session).policy.delay;
}

void SetDelay(not_null<Main::Session*> session, Delay delay) {
	auto &state = Get(session);
	state.policy.recover();
	state.policy.delay = delay;
	state.policy.opened.clear();
	Refresh(state);
	Save(session, state);
}

void SetLocked(not_null<PeerData*> peer, bool locked) {
	const auto session = &peer->session();
	if (!HasPasscode(session)) {
		return;
	}
	auto &state = Get(session);
	auto &policy = state.policy;
	policy.recover();
	const auto now = peer->migrateToOrMe();
	const auto was = now->migrateFrom();
	const auto apply = [&](not_null<PeerData*> peer) {
		if (locked) {
			policy.lock(peer->id.value);
		} else {
			policy.unlock(peer->id.value);
		}
	};
	apply(now);
	if (was) {
		apply(was);
	}
	Refresh(state);
	Save(session, state);
}

void ForgetDeletedSecretChats(not_null<Main::Session*> session) {
	using Protection = Storage::Account::SecretChatsProtection;
	auto &local = session->local();
	auto &state = Get(session);
	auto &policy = state.policy;
	if (policy.failed || local.secretChatsProtection() == Protection::Locked) {
		return;
	}
	// The unlocked storage index includes chats whose peers haven't loaded.
	const auto was = policy.locked.size();
	for (auto i = policy.locked.begin(); i != policy.locked.end();) {
		const auto id = PeerId(uint64(*i));
		++i;
		if (peerIsSecretChat(id)
			&& !local.hasStoredSecretChat(peerToSecretChat(id))) {
			policy.unlock(id.value);
		}
	}
	if (policy.locked.size() != was) {
		Refresh(state);
		Save(session, state);
	}
}

rpl::producer<> Changes(not_null<Main::Session*> session) {
	return Get(session).changes.events();
}

void Open(not_null<PeerData*> peer) {
	auto &state = Get(&peer->session());
	const auto id = IdOf(peer);
	if (!state.policy.needsCode(id)) {
		return;
	}
	const auto now = crl::now();
	const auto was = state.policy.closed(id, now);
	state.policy.open(id, now);
	Refresh(state, was);
}

void Leave(not_null<PeerData*> peer) {
	const auto session = &peer->session();
	const auto id = IdOf(peer);
	if (!Get(session).policy.opened.contains(id)) {
		return;
	}
	// The same chat may be shown again right away.
	crl::on_main(session, [=] {
		if (!Visible(session, id)) {
			auto &state = Get(session);
			const auto was = state.policy.opened.size();
			state.policy.leave(id, crl::now());
			Refresh(state, state.policy.opened.size() != was);
		}
	});
}

void Minimise(QWidget *window) {
	CancelVerification();
	const auto now = crl::now();
	for (const auto &[session, state] : States) {
		auto &policy = state->policy;
		const auto was = policy.opened.size();
		if (was) {
			policy.minimise(now, [&, session = session](Policy::Id id) {
				return window && Visible(session, id, window);
			});
			Refresh(*state, policy.opened.size() != was);
		}
	}
}

void SetApplicationHidden(bool hidden) {
	ApplicationHidden = hidden;
	if (hidden) {
		Minimise(nullptr);
	}
}

void CloseAll() {
	CancelVerification();
	for (const auto &[session, state] : States) {
		if (!state->policy.opened.empty()) {
			state->policy.opened.clear();
			Refresh(*state, true);
		}
	}
}

void Migrate(not_null<PeerData*> from, not_null<PeerData*> to) {
	const auto session = &from->session();
	auto &state = Get(session);
	if (state.policy.migrate(from->id.value, to->id.value)) {
		Save(session, state);
	}
}

bool AnyLocked() {
	for (const auto &[index, account] : Core::App().domain().accounts()) {
		if (const auto session = account->maybeSession()) {
			const auto &policy = Get(session).policy;
			if (policy.failed || !policy.locked.empty()) {
				return true;
			}
		}
	}
	return false;
}

void ClearAll() {
	for (const auto &[index, account] : Core::App().domain().accounts()) {
		if (const auto session = account->maybeSession()) {
			auto &state = Get(session);
			if (state.policy.failed || !state.policy.locked.empty()) {
				state.policy.passcodeChanged(false);
				Refresh(state);
				Save(session, state);
			}
		}
	}
}

} // namespace AyuLock
