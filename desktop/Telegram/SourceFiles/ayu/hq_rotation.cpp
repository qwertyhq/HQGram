#include "ayu/hq_rotation.h"

#include "ayu/hq_rotation_time.h"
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

#include <QtCore/QJsonDocument>

namespace AyuRotation {
namespace {

constexpr auto kPref = "hqgram/rotation";
constexpr auto kClockCheckSeconds = 30;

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
	[[nodiscard]] SectionStatus section(bool emoji) const;
	[[nodiscard]] rpl::producer<> changes() const;
	void configure(Config config, bool replace, Fn<void(ConfigureResult)> done);
	void manual(bool emoji, bool detected = false);
	void disable();

private:
	[[nodiscard]] bool running() const;
	[[nodiscard]] EmojiValue emojiValue() const;
	[[nodiscard]] bool observe();
	[[nodiscard]] ScheduledValue scheduled(bool emoji) const;
	[[nodiscard]] int targetIndex(bool emoji) const;
	[[nodiscard]] int64 writeAfter(bool emoji) const;
	void refresh(Fn<void()> done, Fn<void()> fail = nullptr);
	void load();
	void save();
	void notify();
	void cancel();
	void arm();
	void updateNext(bool emoji);
	void tick();
	void applyBio();
	void applyEmoji();
	void complete(bool emoji, int index);
	void failure(const MTP::Error &error);
	void stop(bool emoji, Status status);

	const not_null<Main::Session*> _session;
	MTP::Sender _api;
	base::Timer _timer;
	Config _config;
	TimerState _bioTimer;
	TimerState _emojiTimer;
	Ownership<QString> _bio;
	Ownership<EmojiValue> _emoji;
	int _bioIndex = -1;
	int _emojiIndex = -1;
	mtpRequestId _requestId = 0;
	crl::time _refreshRetryAt = 0;
	crl::time _bioWriteAt = 0;
	crl::time _emojiWriteAt = 0;
	Status _bioStatus = Status::Stopped;
	Status _emojiStatus = Status::Stopped;
	bool _ownBio = false;
	bool _ownEmoji = false;
	bool _restoreBio = false;
	bool _restoreEmoji = false;
	bool _checking = false;
	bool _verified = false;
	bool _activeEmoji = false;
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
		if (_verified && !_checking && running()) {
			if (!observe()) {
				return;
			}
		}
	}, _lifetime);
	arm();
}

Config Controller::config() const {
	return _config;
}

Status Controller::status() const {
	return (_restoreBio || _restoreEmoji)
		? Status::Restoring
		: (_config.bio.enabled || _config.status.enabled)
		? Status::Active
		: (_bioStatus == Status::Manual || _emojiStatus == Status::Manual)
		? Status::Manual
		: (_bioStatus == Status::Refused || _emojiStatus == Status::Refused)
		? Status::Refused
		: Status::Stopped;
}

SectionStatus Controller::section(bool emoji) const {
	const auto &timer = emoji ? _emojiTimer : _bioTimer;
	const auto &config = emoji ? _config.status : _config.bio;
	const auto state = emoji ? _emojiStatus : _bioStatus;
	const auto next = config.mode == Mode::Calendar
		? scheduled(emoji)
		: ScheduledValue();
	const auto owned = emoji ? _ownEmoji : _ownBio;
	const auto updating = owned && ((_requestId && _activeEmoji == emoji)
		|| timer.retrying);
	return {
		updating ? Status::Updating : state,
		config.mode == Mode::Calendar ? next.index : emoji ? _emojiIndex : _bioIndex,
		config.mode == Mode::Calendar ? next.nextIndex : -1,
		config.mode == Mode::Calendar ? next.next : timer.next,
		(owned && !updating) ? timer.blockedUntil : 0,
	};
}

rpl::producer<> Controller::changes() const {
	return _changes.events();
}

bool Controller::running() const {
	return _config.bio.enabled || _config.status.enabled
		|| _restoreBio || _restoreEmoji;
}

EmojiValue Controller::emojiValue() const {
	const auto id = _session->user()->emojiStatusId();
	return WithoutExpired({
		id.documentId,
		id.collectible ? id.collectible->id : 0,
		_session->data().emojiStatuses().automaticClearAt(_session->user()),
	});
}

ScheduledValue Controller::scheduled(bool emoji) const {
	return EvaluateSchedule(
		emoji ? Timings(_config.emoji) : Timings(_config.bios),
		QDateTime::fromSecsSinceEpoch(base::unixtime::now()),
		QTimeZone::systemTimeZone());
}

bool Controller::observe() {
	_emoji.expected = WithoutExpired(_emoji.expected);
	if (_emoji.pending) {
		_emoji.pending = WithoutExpired(*_emoji.pending);
	}
	if (_ownBio && !_bio.observe(
			_session->user()->about(),
			_config.bio.mode == Mode::Calendar && !_restoreBio
				&& _bioIndex < 0 && _bio.expected == _bio.original)) {
		manual(false, true);
	}
	if (_ownEmoji && (!_session->premium() || !_emoji.observe(
			emojiValue(),
			_config.status.mode == Mode::Calendar && !_restoreEmoji
				&& _emojiIndex < 0 && _emoji.expected == _emoji.original))) {
		manual(true, true);
	}
	save();
	return running();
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
		notify();
	}).fail([=](const MTP::Error &error) {
		_requestId = 0;
		if (!fail || MTP::IsFloodError(error)) {
			failure(error);
		} else {
			arm();
			notify();
		}
		if (fail) {
			fail();
		}
	}).handleAllErrors().send();
	notify();
}

void Controller::load() {
	const auto object = QJsonDocument::fromJson(
		_session->local().readPref<QByteArray>(kPref)).object();
	_config = DecodeConfig(object);
	_bioTimer = DecodeTimer(object, u"bioTimer"_q,
		_config.bios.empty() ? 10800 : _config.bios.front().timing.duration);
	_emojiTimer = DecodeTimer(object, u"emojiTimer"_q,
		_config.emoji.empty() ? 10800 : _config.emoji.front().timing.duration);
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
	_bioStatus = _restoreBio ? Status::Restoring
		: _config.bio.enabled ? Status::Active : Status::Stopped;
	_emojiStatus = _restoreEmoji ? Status::Restoring
		: _config.status.enabled ? Status::Active : Status::Stopped;
}

void Controller::save() {
	auto object = EncodeConfig(_config, {
		{ u"bioTimer"_q, EncodeTimer(_bioTimer) },
		{ u"emojiTimer"_q, EncodeTimer(_emojiTimer) },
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
	});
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

void Controller::notify() {
	_changes.fire({});
}

void Controller::cancel() {
	_timer.cancel();
	if (_requestId) {
		_api.request(base::take(_requestId)).cancel();
	}
}

void Controller::manual(bool emoji, bool detected) {
	const auto &options = emoji ? _config.status : _config.bio;
	const auto own = emoji ? _ownEmoji : _ownBio;
	const auto restore = emoji ? _restoreEmoji : _restoreBio;
	if (!own) {
		return;
	} else if (!detected && !restore && options.mode == Mode::Calendar
		&& (emoji ? _emojiIndex : _bioIndex) < 0
		&& (emoji ? !_emoji.pending && _emoji.expected == _emoji.original
			: !_bio.pending && _bio.expected == _bio.original)) {
		return;
	}
	stop(emoji, Status::Manual);
}

void Controller::stop(bool emoji, Status status) {
	if (_activeEmoji == emoji) {
		cancel();
	}
	(emoji ? _config.status : _config.bio).enabled = false;
	(emoji ? _ownEmoji : _ownBio) = false;
	(emoji ? _restoreEmoji : _restoreBio) = false;
	(emoji ? _emojiTimer : _bioTimer).retrying = false;
	if (emoji) {
		_emoji = {};
		_emojiStatus = status;
	} else {
		_bio = {};
		_bioStatus = status;
	}
	save();
	notify();
	arm();
}

void Controller::configure(
		Config config,
		bool replace,
		Fn<void(ConfigureResult)> done) {
	const auto limit = Data::PremiumLimits(_session).aboutLengthDefault();
	const auto premiumLimit = Data::PremiumLimits(_session).aboutLengthPremium();
	const auto maxLength = _session->premium() ? premiumLimit : limit;
	const auto invalidBio = ranges::any_of(config.bios, [=](const auto &entry) {
		const auto &bio = entry.value;
		return bio.isEmpty() || !ValidTiming(entry.timing)
			|| bio.size() - ranges::count(bio, true, [](QChar ch) {
				return ch.isHighSurrogate();
			}) > maxLength;
	});
	if (invalidBio || config.bios.size() > 30 || config.emoji.size() > 30
		|| ranges::any_of(config.emoji, [](const auto &entry) {
			return !entry.value || !ValidTiming(entry.timing);
		})
		|| (config.status.enabled && !_session->premium())) {
		done(ConfigureResult::Invalid);
		return;
	}
	config.bio.enabled = config.bio.enabled && !config.bios.empty();
	config.status.enabled = config.status.enabled && !config.emoji.empty();
	cancel();
	_activeEmoji = !_ownBio && _ownEmoji;
	refresh([=] {
		if (running()) {
			if (!observe()) {
				_verified = true;
			}
		}
		if (config.status.enabled && emojiValue().collectible && !replace) {
			arm();
			done(ConfigureResult::CollectibleConfirmation);
			return;
		}
		if (config.bio.enabled) {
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
		if (config.status.enabled) {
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
		const auto update = [&](
				bool emoji,
				const Section &was,
				const Section &now,
				int kept) {
			auto &timer = emoji ? _emojiTimer : _bioTimer;
			auto &index = emoji ? _emojiIndex : _bioIndex;
			if (was.enabled && now.enabled && was.mode == now.mode
				&& now.mode == Mode::Circle && kept >= 0) {
				index = kept;
				return;
			} else if (!was.enabled || was.mode != now.mode) {
				timer.multiplier = 1;
			}
			timer.daily = false;
			timer.next = writeAfter(emoji);
			index = -1;
		};
		if (config.bio != _config.bio || config.bios != _config.bios) {
			update(false, _config.bio, config.bio, KeptIndex(
				_config.bios,
				_bioIndex,
				config.bios));
		}
		if (config.status != _config.status || config.emoji != _config.emoji) {
			update(true, _config.status, config.status, KeptIndex(
				_config.emoji,
				_emojiIndex,
				config.emoji));
		}
		_config = config;
		_bioStatus = _restoreBio ? Status::Restoring
			: _config.bio.enabled ? Status::Active : Status::Stopped;
		_emojiStatus = _restoreEmoji ? Status::Restoring
			: _config.status.enabled ? Status::Active : Status::Stopped;
		save();
		notify();
		arm();
		done(ConfigureResult::Applied);
	}, [=] { done(ConfigureResult::Failed); });
}

void Controller::disable() {
	auto config = _config;
	config.bio.enabled = config.status.enabled = false;
	configure(std::move(config), false, [](ConfigureResult) {});
}

void Controller::updateNext(bool emoji) {
	auto &timer = emoji ? _emojiTimer : _bioTimer;
	const auto &config = emoji ? _config.status : _config.bio;
	const auto restore = emoji ? _restoreEmoji : _restoreBio;
	const auto now = base::unixtime::now();
	timer.adjustClock(now);
	if (timer.daily && !timer.due(now) && !restore) {
		return;
	}
	timer.daily = false;
	if (restore) {
		timer.next = writeAfter(emoji);
	} else if (config.enabled && config.mode == Mode::Calendar) {
		const auto next = scheduled(emoji);
		const auto changed = emoji
			? (_emoji.expected != (next.index < 0
				? WithoutExpired(_emoji.original)
				: EmojiValue{ _config.emoji[next.index].value }))
			: (_bio.expected != (next.index < 0
				? _bio.original : _config.bios[next.index].value));
		const auto retry = timer.retrying || timer.blockedUntil > now
			|| (emoji ? _emoji.pending.has_value() : _bio.pending.has_value());
		timer.daily = !changed && !next.next && !retry;
		timer.next = changed || retry
			? writeAfter(emoji)
			: timer.daily
			? NextDailyCheck(QDateTime::fromSecsSinceEpoch(now))
			: next.next;
		if (!changed && !retry) {
			(emoji ? _emojiIndex : _bioIndex) = next.index;
		}
	}
}

int64 Controller::writeAfter(bool emoji) const {
	return (emoji ? _emojiTimer : _bioTimer).earliestWrite(
		base::unixtime::now(),
		emoji ? _emojiWriteAt : _bioWriteAt,
		crl::now());
}

void Controller::arm() {
	if (!running() || _requestId) {
		return;
	}
	if (!_verified) {
		_timer.callOnce(std::max<crl::time>(
			1,
			_refreshRetryAt - crl::now()));
		return;
	}
	updateNext(false);
	updateNext(true);
	const auto now = base::unixtime::now();
	const auto wake = [&](const TimerState &timer) {
		return timer.daily
			? timer.next
			: std::min<std::int64_t>(timer.next, now + kClockCheckSeconds);
	};
	const auto next = !_ownBio ? wake(_emojiTimer)
		: !_ownEmoji ? wake(_bioTimer)
		: std::min(wake(_bioTimer), wake(_emojiTimer));
	_timer.callOnce(std::max<crl::time>(1, (next - now) * 1000));
}

void Controller::tick() {
	if (!running() || _requestId) {
		return;
	}
	updateNext(false);
	updateNext(true);
	const auto now = base::unixtime::now();
	const auto bioDue = _ownBio && _bioTimer.due(now);
	const auto emojiDue = _ownEmoji && _emojiTimer.due(now);
	if (!bioDue && !emojiDue && _verified) {
		notify();
		arm();
		return;
	}
	_activeEmoji = !bioDue && (emojiDue || !_ownBio);
	refresh([=] {
		if (!observe()) {
			return;
		}
		_bio.reconcile(_session->user()->about());
		_emoji.reconcile(emojiValue());
		const auto checked = base::unixtime::now();
		if (_bioTimer.blockedUntil <= checked) {
			_bioTimer.retrying = false;
		}
		if (_emojiTimer.blockedUntil <= checked) {
			_emojiTimer.retrying = false;
		}
		updateNext(false);
		updateNext(true);
		const auto now = base::unixtime::now();
		if (_ownBio && _bioTimer.due(now)) {
			_activeEmoji = false;
			applyBio();
		} else if (_ownEmoji && _emojiTimer.due(now)) {
			_activeEmoji = true;
			applyEmoji();
		} else {
			save();
			arm();
		}
	});
}

int Controller::targetIndex(bool emoji) const {
	const auto &options = emoji ? _config.status : _config.bio;
	if (emoji ? _restoreEmoji : _restoreBio) {
		return -1;
	} else if (options.mode == Mode::Calendar) {
		return scheduled(emoji).index;
	}
	return NextIndex(
		emoji ? int(_config.emoji.size()) : int(_config.bios.size()),
		emoji ? _emojiIndex : _bioIndex,
		options.random,
		base::RandomValue<uint64>());
}

void Controller::applyBio() {
	const auto index = targetIndex(false);
	const auto target = index < 0 ? _bio.original : _config.bios[index].value;
	if (_session->user()->about() == target) {
		complete(false, index);
		return;
	}
	const auto now = base::unixtime::now();
	if (writeAfter(false) > now) {
		_bioTimer.next = writeAfter(false);
		arm();
		return;
	}
	_bio.prepare(target);
	_bioTimer.lastApplied = now;
	_bioWriteAt = crl::now();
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
		complete(false, index);
	}).fail([=](const MTP::Error &error) {
		_requestId = 0;
		failure(error);
	}).handleAllErrors().send();
	notify();
}

void Controller::applyEmoji() {
	const auto index = targetIndex(true);
	const auto target = index < 0
		? WithoutExpired(_emoji.original)
		: EmojiValue{ _config.emoji[index].value };
	if (emojiValue() == target) {
		complete(true, index);
		return;
	}
	const auto now = base::unixtime::now();
	if (writeAfter(true) > now) {
		_emojiTimer.next = writeAfter(true);
		arm();
		return;
	}
	_emoji.prepare(target);
	_emojiTimer.lastApplied = now;
	_emojiWriteAt = crl::now();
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
			stop(true, Status::Refused);
			return;
		}
		refresh([=] {
			if (!observe()) {
				return;
			} else if (emojiValue() != WithoutExpired(target)) {
				manual(true, true);
				return;
			}
			_emoji.reconcile(emojiValue());
			complete(true, index);
		});
	}).fail([=](const MTP::Error &error) {
		_requestId = 0;
		failure(error);
	}).handleAllErrors().send();
	notify();
}

void Controller::complete(bool emoji, int index) {
	auto &timer = emoji ? _emojiTimer : _bioTimer;
	auto &own = emoji ? _ownEmoji : _ownBio;
	auto &restore = emoji ? _restoreEmoji : _restoreBio;
	auto &status = emoji ? _emojiStatus : _bioStatus;
	timer.retrying = false;
	if (restore) {
		own = restore = false;
		status = Status::Stopped;
		if (emoji) {
			_emoji = {};
		} else {
			_bio = {};
		}
	} else {
		(emoji ? _emojiIndex : _bioIndex) = index;
		status = Status::Active;
		const auto duration = (index >= 0)
			? (emoji ? _config.emoji[index].timing.duration
				: _config.bios[index].timing.duration)
			: 10800;
		timer.interval = int64(duration) * timer.multiplier;
		timer.completed(base::unixtime::now());
	}
	save();
	notify();
	arm();
}

void Controller::failure(const MTP::Error &error) {
	auto &timer = _activeEmoji ? _emojiTimer : _bioTimer;
	const auto &options = _activeEmoji ? _config.status : _config.bio;
	const auto now = base::unixtime::now();
	if (_verified
		&& !MTP::IsFloodError(error)
		&& !TimerState::Temporary(error.code())) {
		stop(_activeEmoji, Status::Refused);
		return;
	}
	timer.daily = false;
	timer.retrying = !MTP::IsFloodError(error);
	if (!timer.retrying) {
		const auto &type = error.type();
		const auto wait = type.mid(type.lastIndexOf('_') + 1).toLongLong();
		timer.blockedUntil = now + std::max<qint64>(60, wait);
		if (options.mode == Mode::Circle) {
			timer.multiplier = std::min<int64>(timer.multiplier * 2, 1024);
			timer.flood(now, wait);
			timer.blockedUntil = timer.next;
		} else {
			timer.next = timer.blockedUntil;
		}
	} else {
		timer.blockedUntil = now + TimerState::RetryDelay(
			options.mode,
			_activeEmoji ? _restoreEmoji : _restoreBio);
		timer.next = timer.blockedUntil;
	}
	if (!_verified) {
		_refreshRetryAt = crl::now()
			+ std::max<int64>(60, timer.blockedUntil - now) * 1000;
	}
	save();
	notify();
	arm();
}

} // namespace

void Start(not_null<Main::Session*> session) {
	Get(session);
}

void ManualBio(not_null<Main::Session*> session) {
	const auto i = Controllers.find(session);
	if (i != Controllers.end()) {
		i->second->manual(false);
	}
}

void ManualEmoji(not_null<Main::Session*> session) {
	const auto i = Controllers.find(session);
	if (i != Controllers.end()) {
		i->second->manual(true);
	}
}

Config GetConfig(not_null<Main::Session*> session) {
	return Get(session).config();
}

Status CurrentStatus(not_null<Main::Session*> session) {
	return Get(session).status();
}

SectionStatus CurrentSection(not_null<Main::Session*> session, bool emoji) {
	return Get(session).section(emoji);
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
