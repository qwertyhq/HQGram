#include "ayu/hq_typing.h"

#include "ayu/hq_typing_lang.h"
#include "api/api_send_progress.h"
#include "base/timer.h"
#include "data/data_chat_participant_status.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "main/main_session.h"
#include "rpl/event_stream.h"

namespace AyuTyping {
namespace {

struct State {
	Policy policy;
	base::Timer timer;
};

std::map<Main::Session*, std::unique_ptr<State>> States;
rpl::event_stream<> ChangesStream;

Api::SendProgressType ProgressType(Action action) {
	using Type = Api::SendProgressType;
	switch (action) {
	case Action::Voice: return Type::RecordVoice;
	case Action::Round: return Type::RecordRound;
	case Action::Sticker: return Type::ChooseSticker;
	default: return Type::Typing;
	}
}

void CancelActions(not_null<PeerData*> peer) {
	const auto history = peer->session().data().history(peer);
	for (const auto action : {
		Action::Typing, Action::Voice, Action::Round, Action::Sticker,
	}) {
		peer->session().sendProgressManager().cancel(
			history,
			ProgressType(action));
	}
}

void Tick(not_null<Main::Session*> session) {
	const auto i = States.find(session);
	if (i == States.end()) {
		return;
	}
	auto &state = *i->second;
	const auto now = crl::now();
	const auto entries = state.policy.entries();
	auto changed = false;
	for (const auto &[id, entry] : entries) {
		const auto peer = session->data().peer(PeerId(id));
		if (state.policy.expired(id, now) || !Available(peer)) {
			CancelActions(peer);
			state.policy.stop(id);
			changed = true;
		} else if (state.policy.takeDue(id, now)) {
			session->sendProgressManager().updatePersistent(
				session->data().history(peer),
				ProgressType(entry.action));
		}
	}
	if (state.policy.size()) {
		state.timer.callOnce(kInterval);
	}
	if (changed) {
		ChangesStream.fire({});
	}
}

State &GetState(not_null<Main::Session*> session) {
	auto &state = States[session];
	if (!state) {
		state = std::make_unique<State>();
		state->timer.setCallback([=] { Tick(session); });
		session->lifetime().add([session] {
			States.erase(session);
			ChangesStream.fire({});
		});
	}
	return *state;
}

const Entry *Get(not_null<PeerData*> peer) {
	const auto i = States.find(&peer->session());
	return (i == States.end()) ? nullptr : i->second->policy.get(peer->id.value);
}

} // namespace

bool Available(not_null<PeerData*> peer) {
	if (peer->isSecretChat() || peer->isSelf() || peer->isBlocked()
		|| (peer->isChannel() && !peer->isMegagroup())) {
		return false;
	}
	if (const auto user = peer->asUser()) {
		if (user->isBot() || user->isInaccessible()) {
			return false;
		}
	}
	return Data::CanSendTexts(peer, false);
}

bool Active(not_null<PeerData*> peer) {
	return Current(peer) != Action::Off;
}

Action Current(not_null<PeerData*> peer) {
	const auto entry = Get(peer);
	return entry ? entry->action : Action::Off;
}

std::vector<PeerData*> List() {
	auto result = std::vector<PeerData*>();
	for (const auto &[session, state] : States) {
		for (const auto &[id, entry] : state->policy.entries()) {
			result.push_back(session->data().peer(PeerId(id)));
		}
	}
	return result;
}

bool Set(not_null<PeerData*> peer, Action action, Duration duration) {
	if (action != Action::Off && !Available(peer)) {
		return false;
	}
	auto count = std::size_t(0);
	for (const auto &[session, state] : States) {
		count += state->policy.size();
	}
	if (action != Action::Off && !Active(peer) && count >= kMaxChats) {
		return false;
	}
	auto &state = GetState(&peer->session());
	if (!state.policy.set(peer->id.value, action, duration, crl::now())) {
		return false;
	}
	CancelActions(peer);
	ChangesStream.fire({});
	Tick(&peer->session());
	return true;
}

void Stop(not_null<PeerData*> peer) {
	const auto i = States.find(&peer->session());
	if (i != States.end()) {
		CancelActions(peer);
		i->second->policy.stop(peer->id.value);
		ChangesStream.fire({});
	}
}

void StopSession(not_null<Main::Session*> session) {
	const auto i = States.find(session);
	if (i != States.end()) {
		i->second->timer.cancel();
		for (const auto &[id, entry] : i->second->policy.entries()) {
			CancelActions(session->data().peer(PeerId(id)));
		}
		i->second->policy.clear();
		ChangesStream.fire({});
	}
}

void StopAll() {
	for (const auto &[session, state] : States) {
		state->timer.cancel();
		for (const auto &[id, entry] : state->policy.entries()) {
			CancelActions(session->data().peer(PeerId(id)));
		}
		state->policy.clear();
	}
	ChangesStream.fire({});
}

rpl::producer<> Changes() {
	return ChangesStream.events();
}

QString Indicator(not_null<PeerData*> peer) {
	const auto action = Current(peer);
	return (action == Action::Off)
		? QString()
		: Text(Phrase::Title) + u" · "_q + Label(action);
}

} // namespace AyuTyping
