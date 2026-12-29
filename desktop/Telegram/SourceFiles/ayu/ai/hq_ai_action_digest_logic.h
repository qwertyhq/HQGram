#pragma once

#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QSet>
#include <QtCore/QStringList>
#include <QtCore/QTime>

#include <utility>

namespace HqAi {

struct DigestArguments {
	QString change;
	QString folder;
	QString source;
	QString name;
	QStringList chats;
	QString time;
	QString focus;
	QJsonArray days;
	bool future = true;
	QString error;
};

inline QString DigestSource(const QJsonObject &config) {
	return config["source"].toString("folder");
}

inline DigestArguments ParseDigestAction(const QJsonObject &args) {
	auto result = DigestArguments();
	const auto legacy = !args.contains("source") && !args.contains("name")
		&& !args.contains("chats");
	const auto keys = legacy
		? QStringList{"change", "folder", "time", "days", "focus"}
		: QStringList{"change", "source", "name", "folder", "chats", "time", "days", "focus"};
	for (const auto &key : keys) {
		if (!args.contains(key)) { result.error = "invalid arguments"; return result; }
	}
	const auto nullableString = [](const QJsonValue &value) {
		return value.isNull() || value.isString();
	};
	if (args.size() != keys.size() + int(args.contains("future"))
		|| !args["change"].isString() || !nullableString(args["folder"])
		|| !nullableString(args["time"]) || !nullableString(args["focus"])
		|| !(args["days"].isNull() || args["days"].isArray())
		|| (args.contains("future") && !args["future"].isBool())
		|| (!legacy && (!nullableString(args["source"]) || !nullableString(args["name"])
			|| !(args["chats"].isNull() || args["chats"].isArray())))) {
		result.error = "invalid arguments"; return result;
	}
	result.change = args["change"].toString();
	result.folder = args["folder"].toString().trimmed();
	result.source = legacy ? "folder" : args["source"].toString();
	result.name = args["name"].toString().trimmed();
	result.time = args["time"].toString();
	result.focus = args["focus"].toString();
	result.future = args["future"].toBool(true);
	if (!QStringList{"create", "edit", "pause", "resume", "run_now", "delete"}.contains(result.change)
		|| (!legacy && !args["source"].isNull() && !QStringList{"folder", "chats", "news"}.contains(result.source))
		|| result.focus.size() > 500 || result.name.size() > 60
		|| (legacy && result.folder.isEmpty())
		|| (result.change == "create" && result.source.isEmpty())
		|| (result.source.isEmpty() && result.name.isEmpty())
		|| (result.change == "create" && result.source == "folder" && result.folder.isEmpty())
		|| (result.source != "folder" && !args["folder"].isNull())
		|| (!legacy && result.source != "chats" && !args["chats"].isNull())) {
		result.error = "invalid arguments"; return result;
	}
	for (const auto &chat : args["chats"].toArray()) {
		if (!chat.isString() || chat.toString().isEmpty() || result.chats.contains(chat.toString())) {
			result.error = "invalid chats"; return result;
		}
		result.chats.push_back(chat.toString());
	}
	if (result.chats.size() > 50
		|| (result.change == "create" && result.source == "chats" && result.chats.isEmpty())
		|| (!legacy && args["chats"].isArray() && result.chats.isEmpty())) {
		result.error = "invalid chats"; return result;
	}
	if ((result.change == "create" && result.time.isEmpty())
		|| (!args["time"].isNull() && (result.time.isEmpty()
			|| QTime::fromString(result.time, "HH:mm").toString("HH:mm") != result.time))
		|| (!args["time"].isNull() && result.change != "create" && result.change != "edit")) {
		result.error = "invalid time"; return result;
	}
	const auto weekdays = QStringList{"mon", "tue", "wed", "thu", "fri", "sat", "sun"};
	auto seen = QSet<QString>();
	for (const auto &day : args["days"].toArray()) {
		if (!day.isString() || !weekdays.contains(day.toString()) || seen.contains(day.toString())) {
			result.error = "invalid days"; return result;
		}
		seen.insert(day.toString());
	}
	for (const auto &day : weekdays) {
		if (seen.contains(day)) result.days.append(day);
	}
	return result;
}

inline bool DigestRunOverride(const QJsonObject &saved, const QJsonObject &config) {
	return !saved.empty() && (saved["focus"].toString() != config["focus"].toString()
		|| saved["future"].toBool(true) != config["future"].toBool(true));
}

inline QJsonObject PersistentDigestConfig(
		const QString &change,
		const QJsonObject &saved,
		const QJsonObject &config) {
	if (change != "run_now" || !DigestRunOverride(saved, config)) return config;
	auto result = saved;
	result["provider"] = config["provider"];
	return result;
}

inline QJsonObject DigestStateEntry(
		const QJsonObject &config,
		const QString &folder,
		const QString &provider) {
	const auto source = DigestSource(config);
	auto result = QJsonObject{{"source", source}, {"name", config["name"].toString(folder)},
		{"folder", source == "folder" ? QJsonValue(folder) : QJsonValue()},
		{"chat_count", config["peers"].toArray().size()}, {"enabled", config["enabled"]},
		{"time", config["time"]}, {"days", config["days"]},
		{"include_future_chats", source == "folder" && config["future"].toBool(true)},
		{"needs_provider_consent", config["provider"].toString() != provider}};
	if (config["provider"].toString() == provider) result["focus"] = config["focus"];
	return result;
}

struct DigestMutation {
	QJsonArray data;
	QString error;
};

inline DigestMutation ChangeDigestData(
		QJsonArray data,
		const QString &change,
		const QJsonObject &saved,
		const QJsonObject &config) {
	auto found = -1;
	for (auto i = 0; i != data.size(); ++i) {
		const auto item = data[i].toObject();
		const auto same = !config["id"].toString().isEmpty()
			? item["id"] == config["id"]
			: DigestSource(item) == DigestSource(config) && item["folderId"] == config["folderId"];
		if (same) {
			if (found >= 0) return {{}, "duplicate digest"};
			found = i;
		}
	}
	if (change == "create") {
		if (found >= 0) return {{}, "digest already exists"};
		if (data.size() >= 10) return {{}, "digest limit reached"};
		data.append(config);
	} else if (found < 0 && change == "run_now" && saved.empty()) {
		return {std::move(data), {}};
	} else {
		if (found < 0 || data[found].toObject() != saved) return {{}, "changed"};
		if (change == "delete") data.removeAt(found);
		else data[found] = config;
	}
	return {std::move(data), {}};
}

} // namespace HqAi
