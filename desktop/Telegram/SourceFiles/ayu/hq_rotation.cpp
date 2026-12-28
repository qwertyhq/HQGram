#include "ayu/hq_rotation.h"

#include "ayu/hq_rotation_policy.h"
#include "apiwrap.h"
#include "base/random.h"
#include "base/timer.h"
#include "base/unixtime.h"
#include "data/data_changes.h"
#include "data/data_emoji_statuses.h"
#include "data/data_premium_limits.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "main/main_session.h"
#include "mtproto/sender.h"
#include "storage/storage_account.h"

#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>

namespace AyuRotation {
namespace {

constexpr auto kPref = "hqgram/rotation";
constexpr auto kMaxTimerSeconds = 3600;

struct EmojiValue {
	uint64 document = 0;
	uint64 collectible = 0;
	TimeId until = 0;

	friend bool operator==(const EmojiValue &, const EmojiValue &) = default;
};

class Controller final {
public:
	explicit Controller(not_null<Main::Session*> session);

	[[nodiscard]] Config config() const;
	[[nodiscard]] Status status() const;
	[[nodiscard]] rpl::producer<> changes() const;
	void configure(Config config, bool replace, Fn<void(ConfigureResult)> done);
	void manual();
	void disable();

private:
	[[nodiscard]] bool running() const;
	[[nodiscard]] EmojiValue emojiValue() const;
	[[nodiscard]] bool observe();
	void refresh(Fn<void()> done, Fn<void()> fail = nullptr);
	void load();
	void save();
	void notify(Status status);
	void cancel();
	void arm();
	void tick();
	void step();
	void applyBio();
	void applyEmoji();
	void complete();
	void failure(const MTP::Error &error);

	const not_null<Main::Session*> _session;
	MTP::Sender _api;
	base::Timer _timer;
	Config _config;
	Schedule _schedule;
	int64 _floodUntil = 0;
	int64 _lastApplied = 0;
	Ownership<QString> _bio;
	Ownership<EmojiValue> _emoji;
	int _bioIndex = -1;
	int _emojiIndex = -1;
	mtpRequestId _requestId = 0;
	Status _status = Status::Stopped;
	bool _ownBio = false;
	bool _ownEmoji = false;
	bool _restoreBio = false;
	bool _restoreEmoji = false;
	bool _checking = false;
	bool _verified = false;
	rpl::event_stream<> _changes;
	rpl::lifetime _lifetime;

};

std::map<Main::Session*, std::unique_ptr<Controller>> Controllers;

QJsonObject EncodeEmoji(EmojiValue value) {
	return {
		{ u"document"_q, QString::number(value.document) },
		{ u"collectible"_q, QString::number(value.collectible) },
		{ u"until"_q, value.until },
	};
}

EmojiValue DecodeEmoji(const QJsonValue &value) {
	const auto object = value.toObject();
	return {
		object.value(u"document"_q).toString().toULongLong(),
		object.value(u"collectible"_q).toString().toULongLong(),
		object.value(u"until"_q).toInt(),
	};
}

EmojiValue WithoutExpired(EmojiValue value) {
	return (value.until && value.until <= base::unixtime::now())
		? EmojiValue()
		: value;
}

Controller &Get(not_null<Main::Session*> session) {
	auto &result = Controllers[session];
	if (!result) {
		result = std::make_unique<Controller>(session);
		session->lifetime().add([=] { Controllers.erase(session); });
	}
	return *result;
}

Controller::Controller(not_null<Main::Session*> session)
: _session(session)
, _api(&session->mtp())
, _timer([=] { tick(); }) {
	load();
	using Flag = Data::PeerUpdate::Flag;
	session->changes().peerUpdates(
		session->user(),
		Flag::About | Flag::EmojiStatus | Flag::FullInfo
	) | rpl::on_next([=] {
		if (_verified && !_checking && running() && !observe()) {
			return;
		}
	}, _lifetime);
	arm();
}

Config Controller::config() const {
	return _config;
}

Status Controller::status() const {
	return _status;
}

rpl::producer<> Controller::changes() const {
	return _changes.events();
}

bool Controller::running() const {
	return _config.enabled || _restoreBio || _restoreEmoji;
}

EmojiValue Controller::emojiValue() const {
	const auto id = _session->user()->emojiStatusId();
	return WithoutExpired({
		id.documentId,
		id.collectible ? id.collectible->id : 0,
		_session->data().emojiStatuses().automaticClearAt(_session->user()),
	});
}

bool Controller::observe() {
	_emoji.expected = WithoutExpired(_emoji.expected);
	if (_emoji.pending) {
		_emoji.pending = WithoutExpired(*_emoji.pending);
	}
	if ((_ownBio && !_bio.accepts(_session->user()->about()))
		|| (_ownEmoji && !_emoji.accepts(emojiValue()))
		|| (_ownEmoji && !_session->premium())) {
		manual();
		return false;
	}
	return true;
}

void Controller::refresh(Fn<void()> done, Fn<void()> fail) {
	_requestId = _api.request(MTPusers_GetFullUser(
		MTP_inputUserSelf()
	)).done([=](const MTPusers_UserFull &result) {
		_requestId = 0;
		const auto &data = result.data();
		_checking = true;
		_session->data().processUsers(data.vusers());
		Data::ApplyUserUpdate(_session->user(), data.vfull_user().data());
		_checking = false;
		_verified = true;
		done();
	}).fail([=](const MTP::Error &error) {
		_requestId = 0;
		failure(error);
		if (fail) {
			fail();
		}
	}).handleFloodErrors().send();
}

void Controller::load() {
	const auto object = QJsonDocument::fromJson(
		_session->local().readPref<QByteArray>(kPref)).object();
	for (const auto &entry : object.value(u"bios"_q).toArray()) {
		if (entry.isString()) {
			_config.bios.push_back(entry.toString());
		}
	}
	for (const auto &entry : object.value(u"emoji"_q).toArray()) {
		if (const auto id = entry.toString().toULongLong()) {
			_config.emoji.push_back(id);
		}
	}
	const auto interval = object.value(u"interval"_q).toInt(10800);
	_config.interval = ValidInterval(interval) ? interval : 10800;
	_config.random = object.value(u"random"_q).toBool();
	_config.enabled = object.value(u"enabled"_q).toBool();
	_schedule.interval = std::clamp<int64>(
		object.value(u"effectiveInterval"_q).toString().toLongLong(),
		_config.interval,
		std::numeric_limits<int64>::max() / 4);
	_schedule.next = object.value(u"next"_q).toString().toLongLong();
	_floodUntil = object.value(u"floodUntil"_q).toString().toLongLong();
	_lastApplied = object.value(u"lastApplied"_q).toString().toLongLong();
	_ownBio = object.value(u"ownBio"_q).toBool();
	_ownEmoji = object.value(u"ownEmoji"_q).toBool();
	_restoreBio = object.value(u"restoreBio"_q).toBool();
	_restoreEmoji = object.value(u"restoreEmoji"_q).toBool();
	_bio.original = object.value(u"originalBio"_q).toString();
	_bio.expected = object.value(u"expectedBio"_q).toString();
	if (object.contains(u"pendingBio"_q)) {
		_bio.pending = object.value(u"pendingBio"_q).toString();
	}
	_emoji.original = WithoutExpired(DecodeEmoji(object.value(u"originalEmoji"_q)));
	_emoji.expected = WithoutExpired(DecodeEmoji(object.value(u"expectedEmoji"_q)));
	if (object.contains(u"pendingEmoji"_q)) {
		_emoji.pending = WithoutExpired(DecodeEmoji(object.value(u"pendingEmoji"_q)));
	}
	_bioIndex = object.value(u"bioIndex"_q).toInt(-1);
	_emojiIndex = object.value(u"emojiIndex"_q).toInt(-1);
	_status = (_restoreBio || _restoreEmoji)
		? Status::Restoring
		: _config.enabled ? Status::Active : Status::Stopped;
}

void Controller::save() {
	auto bios = QJsonArray();
	for (const auto &bio : _config.bios) {
		bios.push_back(bio);
	}
	auto emoji = QJsonArray();
	for (const auto id : _config.emoji) {
		emoji.push_back(QString::number(id));
	}
	auto object = QJsonObject{
		{ u"bios"_q, bios },
		{ u"emoji"_q, emoji },
		{ u"interval"_q, _config.interval },
		{ u"random"_q, _config.random },
		{ u"enabled"_q, _config.enabled },
		{ u"effectiveInterval"_q, QString::number(_schedule.interval) },
		{ u"next"_q, QString::number(_schedule.next) },
		{ u"floodUntil"_q, QString::number(_floodUntil) },
		{ u"lastApplied"_q, QString::number(_lastApplied) },
		{ u"ownBio"_q, _ownBio },
		{ u"ownEmoji"_q, _ownEmoji },
		{ u"restoreBio"_q, _restoreBio },
		{ u"restoreEmoji"_q, _restoreEmoji },
		{ u"originalBio"_q, _bio.original },
		{ u"expectedBio"_q, _bio.expected },
		{ u"originalEmoji"_q, EncodeEmoji(_emoji.original) },
		{ u"expectedEmoji"_q, EncodeEmoji(_emoji.expected) },
		{ u"bioIndex"_q, _bioIndex },
		{ u"emojiIndex"_q, _emojiIndex },
	};
	if (_bio.pending) {
		object.insert(u"pendingBio"_q, *_bio.pending);
	}
	if (_emoji.pending) {
		object.insert(u"pendingEmoji"_q, EncodeEmoji(*_emoji.pending));
	}
	_session->local().writePref<QByteArray>(
		kPref,
		QJsonDocument(object).toJson(QJsonDocument::Compact));
}

void Controller::notify(Status status) {
	_status = status;
	_changes.fire({});
}

void Controller::cancel() {
	_timer.cancel();
	if (_requestId) {
		_api.request(base::take(_requestId)).cancel();
	}
}

void Controller::manual() {
	if (!running()) {
		return;
	}
	cancel();
	_config.enabled = false;
	_ownBio = _ownEmoji = _restoreBio = _restoreEmoji = false;
	_bio = {};
	_emoji = {};
	save();
	notify(Status::Manual);
}

void Controller::configure(
		Config config,
		bool replace,
		Fn<void(ConfigureResult)> done) {
	const auto limit = Data::PremiumLimits(_session).aboutLengthDefault();
	const auto premiumLimit = Data::PremiumLimits(_session).aboutLengthPremium();
	const auto maxLength = _session->premium() ? premiumLimit : limit;
	const auto invalidBio = ranges::any_of(config.bios, [=](const QString &bio) {
		return bio.size() - ranges::count(bio, true, [](QChar ch) {
			return ch.isHighSurrogate();
		}) > maxLength;
	});
	if (!ValidInterval(config.interval)
		|| invalidBio
		|| (!config.emoji.empty() && !_session->premium())
		|| (config.enabled && config.bios.empty() && config.emoji.empty())) {
		done(ConfigureResult::Invalid);
		return;
	}
	cancel();
	refresh([=] {
		if (running() && !observe()) {
			done(ConfigureResult::Failed);
			return;
		}
		if (config.enabled && !config.emoji.empty()
			&& emojiValue().collectible && !replace) {
			arm();
			done(ConfigureResult::CollectibleConfirmation);
			return;
		}
		if (config.enabled && !config.bios.empty()) {
			if (!_ownBio) {
				_bio = Ownership<QString>(_session->user()->about());
			} else {
				_bio.reconcile(_session->user()->about());
			}
			_ownBio = true;
			_restoreBio = false;
		} else {
			_restoreBio = _ownBio;
		}
		if (config.enabled && !config.emoji.empty()) {
			if (!_ownEmoji) {
				_emoji = Ownership<EmojiValue>(emojiValue());
			} else {
				_emoji.reconcile(emojiValue());
			}
			_ownEmoji = true;
			_restoreEmoji = false;
		} else {
			_restoreEmoji = _ownEmoji;
		}
		const auto interval = (_schedule.interval > _config.interval)
			? std::max<int64>(config.interval, _schedule.interval)
			: config.interval;
		_config = config;
		_schedule = Schedule{ interval };
		_schedule.restarted(_lastApplied, _floodUntil);
		_bioIndex = _emojiIndex = -1;
		save();
		notify((_restoreBio || _restoreEmoji)
			? Status::Restoring
			: _config.enabled ? Status::Active : Status::Stopped);
		arm();
		done(ConfigureResult::Applied);
	}, [=] { done(ConfigureResult::Failed); });
}

void Controller::disable() {
	cancel();
	_config.enabled = false;
	_restoreBio = _ownBio;
	_restoreEmoji = _ownEmoji;
	_schedule.next = std::max<int64>(base::unixtime::now(), _floodUntil);
	save();
	notify(running() ? Status::Restoring : Status::Stopped);
	arm();
}

void Controller::arm() {
	if (!running() || _requestId) {
		return;
	}
	const auto seconds = std::clamp<int64>(
		_schedule.next - base::unixtime::now(),
		0,
		kMaxTimerSeconds);
	_timer.callOnce(std::max<crl::time>(1, seconds * 1000));
}

void Controller::tick() {
	if (!running() || _requestId) {
		return;
	} else if (!_schedule.due(base::unixtime::now())) {
		arm();
		return;
	}
	refresh([=] {
		if (observe()) {
			_bio.reconcile(_session->user()->about());
			_emoji.reconcile(emojiValue());
			step();
		}
	});
}

void Controller::step() {
	if (_ownBio) {
		applyBio();
	} else {
		applyEmoji();
	}
}

void Controller::applyBio() {
	const auto index = NextIndex(
		int(_config.bios.size()),
		_bioIndex,
		_config.random,
		base::RandomValue<uint64>());
	const auto target = _restoreBio ? _bio.original : _config.bios[index];
	_bio.prepare(target);
	save();
	_requestId = _api.request(MTPaccount_UpdateProfile(
		MTP_flags(MTPaccount_UpdateProfile::Flag::f_about),
		MTPstring(),
		MTPstring(),
		MTP_string(target)
	)).done([=](const MTPUser &result) {
		_requestId = 0;
		_bio.commit();
		_checking = true;
		_session->data().processUser(result);
		_session->user()->setAbout(target);
		_checking = false;
		if (_restoreBio) {
			_ownBio = _restoreBio = false;
			_bio = {};
		} else {
			_bioIndex = index;
			_lastApplied = base::unixtime::now();
		}
		save();
		if (observe()) {
			applyEmoji();
		}
	}).fail([=](const MTP::Error &error) {
		_requestId = 0;
		failure(error);
	}).handleFloodErrors().send();
}

void Controller::applyEmoji() {
	if (!_ownEmoji) {
		complete();
		return;
	}
	const auto index = NextIndex(
		int(_config.emoji.size()),
		_emojiIndex,
		_config.random,
		base::RandomValue<uint64>());
	const auto target = _restoreEmoji
		? WithoutExpired(_emoji.original)
		: EmojiValue{ _config.emoji[index] };
	_emoji.prepare(target);
	save();
	using EFlag = MTPDemojiStatus::Flag;
	using CFlag = MTPDinputEmojiStatusCollectible::Flag;
	const auto status = target.collectible
		? MTP_inputEmojiStatusCollectible(
			MTP_flags(target.until ? CFlag::f_until : CFlag()),
			MTP_long(target.collectible),
			MTP_int(target.until))
		: target.document
		? MTP_emojiStatus(
			MTP_flags(target.until ? EFlag::f_until : EFlag()),
			MTP_long(target.document),
			MTP_int(target.until))
		: MTP_emojiStatusEmpty();
	_requestId = _api.request(MTPaccount_UpdateEmojiStatus(
		status
	)).done([=](const MTPBool &result) {
		_requestId = 0;
		if (!mtpIsTrue(result)) {
			failure(MTP::Error::Local(u"STATUS_NOT_UPDATED"_q, QString()));
			return;
		}
		if (!_restoreEmoji) {
			_lastApplied = base::unixtime::now();
			save();
		}
		refresh([=] {
			if (!observe()) {
				return;
			}
			if (emojiValue() != WithoutExpired(target)) {
				manual();
				return;
			}
			_emoji.reconcile(emojiValue());
			if (_restoreEmoji) {
				_ownEmoji = _restoreEmoji = false;
				_emoji = {};
			} else {
				_emojiIndex = index;
			}
			complete();
		});
	}).fail([=](const MTP::Error &error) {
		_requestId = 0;
		failure(error);
	}).handleFloodErrors().send();
}

void Controller::complete() {
	_schedule.completed(base::unixtime::now());
	save();
	notify(_config.enabled ? Status::Active : Status::Stopped);
	arm();
}

void Controller::failure(const MTP::Error &error) {
	if (MTP::IsFloodError(error)) {
		const auto &type = error.type();
		const auto wait = type.mid(type.lastIndexOf('_') + 1).toLongLong();
		_floodUntil = base::unixtime::now() + wait;
		_schedule.flood(base::unixtime::now(), wait);
	} else {
		_schedule.completed(base::unixtime::now());
	}
	save();
	notify(Status::Failed);
	arm();
}

} // namespace

void Start(not_null<Main::Session*> session) {
	Get(session);
}

void ManualBio(not_null<Main::Session*> session) {
	const auto i = Controllers.find(session);
	if (i != Controllers.end()) {
		i->second->manual();
	}
}

void ManualEmoji(not_null<Main::Session*> session) {
	ManualBio(session);
}

Config GetConfig(not_null<Main::Session*> session) {
	return Get(session).config();
}

Status CurrentStatus(not_null<Main::Session*> session) {
	return Get(session).status();
}

rpl::producer<> Changes(not_null<Main::Session*> session) {
	return Get(session).changes();
}

void Configure(
		not_null<Main::Session*> session,
		Config config,
		bool replaceCollectible,
		Fn<void(ConfigureResult)> done) {
	Get(session).configure(std::move(config), replaceCollectible, std::move(done));
}

void Disable(not_null<Main::Session*> session) {
	Get(session).disable();
}

} // namespace AyuRotation
