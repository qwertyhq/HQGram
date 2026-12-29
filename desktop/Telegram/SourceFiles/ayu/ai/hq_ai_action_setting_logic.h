#pragma once

#include <QtCore/QJsonObject>
#include <QtCore/QStringList>

#include <limits>

namespace HqAi {

[[nodiscard]] inline QStringList AssistantSettingNames() {
	return {"night_mode", "text_size", "chat_list_lines", "notify_people",
		"notify_groups", "notify_channels", "ghost_mode", "save_deleted",
		"save_edits", "hide_ads", "calls_tab"};
}

[[nodiscard]] inline bool AssistantSettingValueValid(const QString &name, const QString &value) {
	if (!AssistantSettingNames().contains(name)) return false;
	if (name == "night_mode") return value == "on" || value == "off" || value == "auto";
	if (name == "text_size") {
		const auto size = value.toInt();
		return size >= 12 && size <= 30 && QString::number(size) == value;
	}
	if (name == "chat_list_lines") return value == "2" || value == "3";
	return value == "on" || value == "off";
}

[[nodiscard]] inline bool DesktopSettingAvailable(const QString &name) {
	return AssistantSettingNames().contains(name) && name != "text_size"
		&& name != "chat_list_lines" && name != "calls_tab";
}

[[nodiscard]] inline QString SettingArgumentsError(const QJsonObject &args) {
	if (args.size() != 2 || !args["setting"].isString() || !args["value"].isString()) {
		return QString::fromLatin1("invalid arguments");
	}
	const auto name = args["setting"].toString();
	if (!AssistantSettingValueValid(name, args["value"].toString())) {
		return QString::fromLatin1("invalid setting value");
	}
	return DesktopSettingAvailable(name) ? QString() : QString::fromLatin1("unavailable");
}

[[nodiscard]] inline bool SettingSnapshotMatches(const QString &name,
		QJsonObject expected, QJsonObject current) {
	if (expected.empty() || current.empty()) return false;
	if (name == "night_mode" && expected["automatic"].toBool() && current["automatic"].toBool()) {
		expected.remove("night");
		current.remove("night");
	}
	return expected == current;
}

[[nodiscard]] inline QJsonObject AssistantSettingTarget(const QString &name,
		QJsonObject before, const QString &value) {
	if (!DesktopSettingAvailable(name) || !AssistantSettingValueValid(name, value)
		|| !before.contains("value")) return {};
	before["value"] = value;
	const auto enabled = value == "on";
	if (name == "night_mode") {
		if (value == "auto" && !before["system_available"].toBool()) return {};
		before["automatic"] = value == "auto";
		if (value != "auto") before["night"] = enabled;
	} else if (name.startsWith(QString::fromLatin1("notify_"))) {
		before["mute_until"] = enabled ? 0 : std::numeric_limits<int>::max();
	} else if (name == "ghost_mode") {
		for (const auto &key : {"read_messages", "read_stories", "online", "upload", "offline"}) {
			const auto field = QString::fromLatin1(key);
			if (!before[field + QString::fromLatin1("_locked")].toBool()) {
				before[field] = field == "offline" ? enabled : !enabled;
			}
		}
		auto active = true;
		for (const auto &key : {"read_messages", "read_stories", "online", "upload", "offline"}) {
			const auto field = QString::fromLatin1(key);
			active &= before[field + QString::fromLatin1("_locked")].toBool()
				|| (field == "offline" ? before[field].toBool() : !before[field].toBool());
		}
		if (active != enabled) return {};
	}
	return before;
}

[[nodiscard]] inline QJsonObject AssistantSettingUndo(const QString &name,
		const QJsonObject &before, const QJsonObject &expected, const QJsonObject &current) {
	if (!DesktopSettingAvailable(name)
		|| !AssistantSettingValueValid(name, before["value"].toString())
		|| !SettingSnapshotMatches(name, expected, current)) return {};
	return before;
}

} // namespace HqAi
