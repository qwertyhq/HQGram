#pragma once

#include "ayu/hq_rotation_policy.h"

#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QString>

namespace AyuRotation {

template <typename Value>
struct Entry {
	Value value;
	Timing timing;

	friend bool operator==(const Entry &, const Entry &) = default;
};

struct Section {
	Mode mode = Mode::Circle;
	bool random = false;
	bool enabled = false;

	friend bool operator==(const Section &, const Section &) = default;
};

struct Config {
	std::vector<Entry<QString>> bios;
	std::vector<Entry<quint64>> emoji;
	Section bio;
	Section status;

	friend bool operator==(const Config &, const Config &) = default;
};

[[nodiscard]] inline Timing DecodeTiming(const QJsonObject &object, int interval) {
	auto result = Timing{ object.value(QLatin1String("duration")).toInt(interval) };
	if (!ValidInterval(result.duration)) {
		result.duration = interval;
	}
	if (object.contains(QLatin1String("start"))) {
		result.slot = Slot{
			object.value(QLatin1String("start")).toInt(),
			object.value(QLatin1String("end")).toInt(),
			object.value(QLatin1String("days")).toInt(0x7f),
		};
	}
	return result;
}

[[nodiscard]] inline Config DecodeConfig(const QJsonObject &object) {
	const auto interval = object.value(QLatin1String("interval")).toInt(10800);
	const auto duration = ValidInterval(interval) ? interval : 10800;
	auto result = Config();
	for (const auto &value : object.value(QLatin1String("bios")).toArray()) {
		const auto data = value.toObject();
		const auto text = value.isString()
			? value.toString()
			: data.value(QLatin1String("value")).toString();
		if (!text.isEmpty()) {
			result.bios.push_back({ text, DecodeTiming(data, duration) });
		}
	}
	for (const auto &value : object.value(QLatin1String("emoji")).toArray()) {
		const auto data = value.toObject();
		const auto id = (value.isString()
			? value.toString()
			: data.value(QLatin1String("value")).toString()).toULongLong();
		if (id) {
			result.emoji.push_back({ id, DecodeTiming(data, duration) });
		}
	}
	const auto section = [&](QLatin1String name, bool empty) {
		const auto data = object.value(name).toObject();
		return Section{
			data.value(QLatin1String("mode")).toString() == QLatin1String("calendar")
				? Mode::Calendar : Mode::Circle,
			data.value(QLatin1String("random")).toBool(
				object.value(QLatin1String("random")).toBool()),
			!empty && data.value(QLatin1String("enabled")).toBool(
				object.value(QLatin1String("enabled")).toBool()),
		};
	};
	result.bio = section(QLatin1String("bioSection"), result.bios.empty());
	result.status = section(QLatin1String("emojiSection"), result.emoji.empty());
	return result;
}

[[nodiscard]] inline QJsonObject EncodeConfig(
		const Config &config,
		QJsonObject object = {}) {
	const auto entry = [](QString value, const Timing &timing) {
		auto result = QJsonObject{
			{ QLatin1String("value"), std::move(value) },
			{ QLatin1String("duration"), timing.duration },
		};
		if (timing.slot) {
			result.insert(QLatin1String("start"), timing.slot->start);
			result.insert(QLatin1String("end"), timing.slot->end);
			result.insert(QLatin1String("days"), timing.slot->days);
		}
		return result;
	};
	auto bios = QJsonArray();
	for (const auto &bio : config.bios) {
		bios.push_back(entry(bio.value, bio.timing));
	}
	auto emoji = QJsonArray();
	for (const auto &status : config.emoji) {
		emoji.push_back(entry(QString::number(status.value), status.timing));
	}
	const auto section = [](const Section &value) {
		return QJsonObject{
			{ QLatin1String("mode"), value.mode == Mode::Calendar
				? QLatin1String("calendar") : QLatin1String("circle") },
			{ QLatin1String("random"), value.random },
			{ QLatin1String("enabled"), value.enabled },
		};
	};
	object.insert(QLatin1String("bios"), bios);
	object.insert(QLatin1String("emoji"), emoji);
	object.insert(QLatin1String("bioSection"), section(config.bio));
	object.insert(QLatin1String("emojiSection"), section(config.status));
	return object;
}

[[nodiscard]] inline TimerState DecodeTimer(
		const QJsonObject &object,
		const QString &key,
		int duration) {
	const auto state = object.contains(key) ? object.value(key).toObject() : object;
	const auto number = [&](QLatin1String name) {
		return state.value(name).toString().toLongLong();
	};
	auto result = TimerState();
	result.interval = std::clamp<qint64>(
		number(QLatin1String("effectiveInterval")),
		duration,
		std::numeric_limits<qint64>::max() / 4);
	result.next = number(QLatin1String("next"));
	result.lastApplied = number(QLatin1String("lastApplied"));
	result.blockedUntil = number(QLatin1String("floodUntil"));
	result.retrying = state.value(QLatin1String("retrying")).toBool();
	result.lastObserved = std::max<qint64>(
		result.lastApplied,
		number(QLatin1String("lastObserved")));
	const auto multiplier = state.contains(QLatin1String("multiplier"))
		? number(QLatin1String("multiplier"))
		: !object.contains(key) ? result.interval / duration : 1;
	result.multiplier = std::clamp<qint64>(multiplier, 1, 1024);
	return result;
}

[[nodiscard]] inline QJsonObject EncodeTimer(const TimerState &timer) {
	return {
		{ QLatin1String("effectiveInterval"), QString::number(timer.interval) },
		{ QLatin1String("next"), QString::number(timer.next) },
		{ QLatin1String("lastApplied"), QString::number(timer.lastApplied) },
		{ QLatin1String("floodUntil"), QString::number(timer.blockedUntil) },
		{ QLatin1String("multiplier"), QString::number(timer.multiplier) },
		{ QLatin1String("retrying"), timer.retrying },
		{ QLatin1String("lastObserved"), QString::number(timer.lastObserved) },
	};
}

template <typename Value>
[[nodiscard]] std::vector<Timing> Timings(const std::vector<Entry<Value>> &entries) {
	auto result = std::vector<Timing>();
	for (const auto &entry : entries) {
		result.push_back(entry.timing);
	}
	return result;
}

} // namespace AyuRotation
