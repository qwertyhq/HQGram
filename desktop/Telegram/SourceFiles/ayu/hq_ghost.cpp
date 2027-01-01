#include "ayu/hq_ghost.h"

#include "ayu/ayu_settings.h"
#include "data/data_peer.h"
#include "main/main_session.h"
#include "rpl/event_stream.h"
#include "storage/storage_account.h"

#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>

namespace AyuGhost {
namespace {

constexpr auto kRulesPref = "hqgram/ghost/chats";

struct State {
	Rules rules;
	rpl::event_stream<> changes;
};

std::map<Main::Session*, std::unique_ptr<State>> States;

Rule ReadRule(const QJsonValue &value) {
	const auto number = value.toInt();
	return (number == int(Rule::Enabled) || number == int(Rule::Disabled))
		? Rule(number)
		: Rule::Default;
}

State &GetState(not_null<Main::Session*> session) {
	auto &state = States[session];
	if (!state) {
		state = std::make_unique<State>();
		const auto document = QJsonDocument::fromJson(
			session->local().readPref<QByteArray>(kRulesPref));
		const auto object = document.object();
		for (auto i = object.begin(); i != object.end(); ++i) {
			auto ok = false;
			const auto peer = i.key().toULongLong(&ok);
			if (!ok || !peer || !i.value().isObject()) {
				continue;
			}
			const auto entry = i.value().toObject();
			const auto rules = ChatRules{
				ReadRule(entry.value(u"read"_q)),
				ReadRule(entry.value(u"typing"_q)),
				ReadRule(entry.value(u"stories"_q)),
			};
			if (!rules.empty()) {
				state->rules.emplace(peer, rules);
			}
		}
		session->lifetime().add([session] { States.erase(session); });
	}
	return *state;
}

void Save(not_null<Main::Session*> session, State &state) {
	auto object = QJsonObject();
	for (const auto &[peer, rules] : state.rules) {
		object.insert(QString::number(peer), QJsonObject{
			{ u"read"_q, int(rules.read) },
			{ u"typing"_q, int(rules.typing) },
			{ u"stories"_q, int(rules.stories) },
		});
	}
	session->local().writePref<QByteArray>(
		kRulesPref,
		QJsonDocument(object).toJson(QJsonDocument::Compact));
	state.changes.fire({});
}

} // namespace

ChatRules Get(not_null<PeerData*> peer) {
	if (peer->isSecretChat()) {
		return { Rule::Disabled, Rule::Disabled, Rule::Disabled };
	}
	const auto &rules = GetState(&peer->session()).rules;
	const auto i = rules.find(peer->id.value);
	return (i == rules.end()) ? ChatRules() : i->second;
}

const Rules &List(not_null<Main::Session*> session) {
	return GetState(session).rules;
}

void Set(not_null<PeerData*> peer, ChatRules rules) {
	auto &state = GetState(&peer->session());
	if (peer->isSecretChat() || Get(peer) == rules) {
		return;
	} else if (rules.empty()) {
		state.rules.erase(peer->id.value);
	} else {
		state.rules[peer->id.value] = rules;
	}
	Save(&peer->session(), state);
}

void Migrate(not_null<PeerData*> from, not_null<PeerData*> to) {
	auto &state = GetState(&from->session());
	if (Migrate(state.rules, from->id.value, to->id.value)) {
		Save(&from->session(), state);
	}
}

bool hideRead(not_null<PeerData*> peer) {
	return Hide(
		Get(peer).read,
		!AyuSettings::ghost(&peer->session()).sendReadMessages());
}

bool ReadAfterAction(not_null<PeerData*> peer) {
	const auto &ghost = AyuSettings::ghost(&peer->session());
	return ReadAfterAction(
		Get(peer).read,
		!ghost.sendReadMessages(),
		ghost.markReadAfterAction());
}

bool hideTyping(not_null<PeerData*> peer) {
	return Hide(
		Get(peer).typing,
		!AyuSettings::ghost(&peer->session()).sendUploadProgress());
}

bool hideStories(not_null<PeerData*> peer) {
	return Hide(
		Get(peer).stories,
		!AyuSettings::ghost(&peer->session()).sendReadStories());
}

rpl::producer<> Changes(not_null<Main::Session*> session) {
	return GetState(session).changes.events();
}

Status CurrentStatus(not_null<PeerData*> peer) {
	return Summarize(hideRead(peer), hideTyping(peer), hideStories(peer));
}

rpl::producer<Status> StatusValue(not_null<PeerData*> peer) {
	const auto session = &peer->session();
	return AyuSettings::getInstance().useGlobalGhostModeValue(
	) | rpl::map([=] {
		const auto &ghost = AyuSettings::ghost(session);
		return rpl::single(rpl::empty) | rpl::then(rpl::merge(
			Changes(session),
			ghost.sendReadMessagesChanges() | rpl::to_empty,
			ghost.sendUploadProgressChanges() | rpl::to_empty,
			ghost.sendReadStoriesChanges() | rpl::to_empty));
	}) | rpl::flatten_latest(
	) | rpl::map([=] {
		return CurrentStatus(peer);
	}) | rpl::distinct_until_changed();
}

} // namespace AyuGhost
