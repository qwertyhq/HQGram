#include "ayu/ai/hq_ai_action_setting_logic.h"

#include <cassert>
#include <iostream>

namespace {

QJsonObject GhostState() {
	return {{"value", "off"}, {"read_messages", true}, {"read_messages_locked", false},
		{"read_stories", true}, {"read_stories_locked", false},
		{"online", true}, {"online_locked", false},
		{"upload", true}, {"upload_locked", false},
		{"offline", false}, {"offline_locked", false}};
}

} // namespace

int main() {
	using namespace HqAi;
	assert(AssistantSettingNames().size() == 11);
	for (const auto &name : AssistantSettingNames()) {
		auto values = QStringList{"on", "off"};
		if (name == "night_mode") values.push_back("auto");
		else if (name == "text_size") {
			values.clear();
			for (auto n = 12; n <= 30; ++n) values.push_back(QString::number(n));
		} else if (name == "chat_list_lines") values = {"2", "3"};
		for (const auto &value : values) {
			assert(AssistantSettingValueValid(name, value));
			const auto args = QJsonObject{{"setting", name}, {"value", value}};
			assert(SettingArgumentsError(args).isEmpty() == DesktopSettingAvailable(name));
			if (!DesktopSettingAvailable(name)) {
				assert(SettingArgumentsError(args) == "unavailable");
				assert(AssistantSettingTarget(name, {{"value", value}}, value).empty());
				continue;
			}
			auto before = name == "ghost_mode" ? GhostState()
				: QJsonObject{{"value", value == "off" ? "on" : "off"}};
			if (name == "night_mode") {
				before["automatic"] = false;
				before["night"] = before["value"] == "on";
				before["system_available"] = true;
			} else if (name.startsWith("notify_")) {
				before["mute_until"] = before["value"] == "on" ? 0 : std::numeric_limits<int>::max();
			}
			const auto after = AssistantSettingTarget(name, before, value);
			assert(!after.empty() && after["value"] == value);
			assert(AssistantSettingUndo(name, before, after, after) == before);
			auto changed = after;
			changed["value"] = "changed";
			assert(AssistantSettingUndo(name, before, after, changed).empty());
			assert(AssistantSettingUndo(name, before, after, {}).empty());
		}
		assert(!AssistantSettingValueValid(name, ""));
		assert(!AssistantSettingValueValid(name, "ON"));
		assert(!AssistantSettingValueValid(name, "true"));
		assert(!AssistantSettingValueValid(name, "1"));
		assert(!AssistantSettingValueValid(name, "on "));
	}
	for (const auto &name : {"password", "privacy", "proxy", "assistant", "api_key", "not_a_setting"}) {
		assert(!DesktopSettingAvailable(name));
		assert(!AssistantSettingValueValid(name, "on"));
		assert(!SettingArgumentsError({{"setting", name}, {"value", "on"}}).isEmpty());
	}
	for (const auto &value : {"11", "31", "12.0", "012", "+12", "12 ", " 12", "1e1"}) {
		assert(!AssistantSettingValueValid("text_size", value));
	}
	for (const auto &value : {"1", "4", "2.0", "02"}) {
		assert(!AssistantSettingValueValid("chat_list_lines", value));
	}
	assert(!SettingArgumentsError({{"setting", "hide_ads"}, {"value", true}}).isEmpty());
	assert(!SettingArgumentsError({{"setting", "hide_ads"}, {"value", "on"}, {"extra", 1}}).isEmpty());
	assert(!SettingArgumentsError({{"setting", "hide_ads"}}).isEmpty());
	{
		auto before = GhostState();
		before["read_stories"] = false;
		before["read_messages_locked"] = true;
		const auto after = AssistantSettingTarget("ghost_mode", before, "on");
		assert(after["read_messages"] == before["read_messages"]);
		assert(after["read_stories"] == false && after["offline"] == true);
		assert(AssistantSettingUndo("ghost_mode", before, after, after) == before);
		auto changed = after;
		changed["online_locked"] = true;
		assert(AssistantSettingUndo("ghost_mode", before, after, changed).empty());
		auto locked = GhostState();
		for (const auto &key : {"read_messages_locked", "read_stories_locked", "online_locked", "upload_locked", "offline_locked"}) {
			locked[key] = true;
		}
		locked["value"] = "on";
		assert(AssistantSettingTarget("ghost_mode", locked, "off").empty());
	}
	{
		const auto automatic = QJsonObject{{"value", "auto"}, {"automatic", true},
			{"night", false}, {"system_available", true}};
		auto nightChanged = automatic;
		nightChanged["night"] = true;
		assert(SettingSnapshotMatches("night_mode", automatic, nightChanged));
		const auto manual = AssistantSettingTarget("night_mode", automatic, "off");
		assert(manual["automatic"] == false && manual["night"] == false);
		assert(AssistantSettingUndo("night_mode", automatic, manual, manual) == automatic);
		auto unavailable = automatic;
		unavailable["system_available"] = false;
		assert(AssistantSettingTarget("night_mode", unavailable, "auto").empty());
	}
	{
		const auto timed = QJsonObject{{"value", "off"}, {"mute_until", 1900000000}};
		const auto after = AssistantSettingTarget("notify_people", timed, "on");
		assert(after["mute_until"] == 0);
		assert(AssistantSettingUndo("notify_people", timed, after, after) == timed);
		auto changed = after;
		changed["mute_until"] = 1900000100;
		assert(AssistantSettingUndo("notify_people", timed, after, changed).empty());
	}
	std::cout << "Assistant setting values and undo passed\n";
}
