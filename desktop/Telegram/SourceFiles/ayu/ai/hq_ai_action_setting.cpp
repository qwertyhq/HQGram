#include "ayu/ai/hq_ai_action.h"

#include "apiwrap.h"
#include "ayu/ai/hq_ai_action_setting_logic.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ayu_settings.h"
#include "base/unixtime.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "data/data_session.h"
#include "data/notify/data_notify_settings.h"
#include "data/notify/data_peer_notify_settings.h"
#include "main/main_session.h"
#include "window/themes/window_theme.h"

#include <algorithm>
#include <optional>

namespace HqAi {
namespace {

QString OnOff(bool value) {
	return value ? u"on"_q : u"off"_q;
}

std::optional<Data::DefaultNotify> NotifyType(const QString &name) {
	if (name == u"notify_people"_q) return Data::DefaultNotify::User;
	if (name == u"notify_groups"_q) return Data::DefaultNotify::Group;
	if (name == u"notify_channels"_q) return Data::DefaultNotify::Broadcast;
	return std::nullopt;
}

QJsonObject CurrentSetting(Main::Session *session, const QString &name) {
	if (!DesktopSettingAvailable(name)) return {};
	if (name == u"night_mode"_q) {
		if (Window::Theme::Background()->editingTheme()) return {};
		const auto &settings = Core::App().settings();
		const auto available = settings.systemDarkMode().has_value();
		const auto automatic = settings.systemDarkModeEnabled();
		const auto night = Window::Theme::IsNightMode();
		return {{"value", automatic && available ? u"auto"_q : OnOff(night)},
			{"automatic", automatic}, {"night", night}, {"system_available", available}};
	} else if (const auto type = NotifyType(name)) {
		const auto &settings = session->data().notifySettings();
		const auto &current = settings.defaultSettings(*type);
		if (current.settingsUnknown() || !current.muteUntil()) return {};
		return {{"value", OnOff(!settings.isMuted(*type))},
			{"mute_until", current.muteUntil().value_or(0)}};
	} else if (name == u"ghost_mode"_q) {
		const auto &ghost = AyuSettings::ghost(session);
		return {{"value", OnOff(ghost.isGhostModeActive())},
			{"read_messages", ghost.sendReadMessages()}, {"read_messages_locked", ghost.sendReadMessagesLocked()},
			{"read_stories", ghost.sendReadStories()}, {"read_stories_locked", ghost.sendReadStoriesLocked()},
			{"online", ghost.sendOnlinePackets()}, {"online_locked", ghost.sendOnlinePacketsLocked()},
			{"upload", ghost.sendUploadProgress()}, {"upload_locked", ghost.sendUploadProgressLocked()},
			{"offline", ghost.sendOfflinePacketAfterOnline()}, {"offline_locked", ghost.sendOfflinePacketAfterOnlineLocked()}};
	}
	const auto &settings = AyuSettings::getInstance();
	const auto enabled = name == u"save_deleted"_q ? settings.saveDeletedMessages()
		: name == u"save_edits"_q ? settings.saveMessagesHistory() : settings.disableAds();
	return {{"value", OnOff(enabled)}};
}

QString SettingName(const QString &name) {
	if (name == u"night_mode"_q) return Text("Night mode", "Ночной режим");
	if (name == u"notify_people"_q) return Text("Notifications from people", "Уведомления от людей");
	if (name == u"notify_groups"_q) return Text("Group notifications", "Уведомления групп");
	if (name == u"notify_channels"_q) return Text("Channel notifications", "Уведомления каналов");
	if (name == u"ghost_mode"_q) return Text("Ghost mode", "Режим призрака");
	if (name == u"save_deleted"_q) return Text("Save deleted messages", "Сохранять удалённые сообщения");
	if (name == u"save_edits"_q) return Text("Save message edits", "Сохранять правки сообщений");
	return Text("Hide ads", "Скрывать рекламу");
}

QString SettingValue(const QString &value) {
	return value == u"on"_q ? Text("On", "Включено")
		: value == u"off"_q ? Text("Off", "Выключено") : Text("Automatic", "Автоматически");
}

void ApplySetting(Main::Session *session, const QString &name,
		const QJsonObject &target, bool undoing) {
	const auto enabled = target["value"] == u"on"_q;
	if (name == u"night_mode"_q) {
		auto &settings = Core::App().settings();
		settings.setSystemDarkModeEnabled(false);
		if (Window::Theme::IsNightMode() != target["night"].toBool()) {
			Window::Theme::ToggleNightMode();
			Window::Theme::KeepApplied();
		}
		settings.setSystemDarkModeEnabled(target["automatic"].toBool());
		Core::App().saveSettingsDelayed();
	} else if (const auto type = NotifyType(name)) {
		const auto until = target["mute_until"].toInt();
		const auto now = base::unixtime::now();
		session->data().notifySettings().defaultUpdate(*type, Data::MuteValue{
			.unmute = until <= now,
			.forever = until == std::numeric_limits<int>::max(),
			.period = until > now && until < std::numeric_limits<int>::max() ? until - now : 0,
		});
	} else if (name == u"ghost_mode"_q) {
		auto &ghost = AyuSettings::ghost(session);
		if (undoing) {
			ghost.setSendReadMessages(target["read_messages"].toBool());
			ghost.setSendReadStories(target["read_stories"].toBool());
			ghost.setSendOnlinePackets(target["online"].toBool());
			ghost.setSendUploadProgress(target["upload"].toBool());
			ghost.setSendOfflinePacketAfterOnline(target["offline"].toBool());
		} else {
			ghost.setGhostModeEnabled(enabled);
		}
	} else {
		auto &settings = AyuSettings::getInstance();
		if (name == u"save_deleted"_q) settings.setSaveDeletedMessages(enabled);
		else if (name == u"save_edits"_q) settings.setSaveMessagesHistory(enabled);
		else settings.setDisableAds(enabled);
	}
}

} // namespace

QJsonObject AssistantSettings(Main::Session *session) {
	auto result = QJsonObject();
	for (const auto &name : AssistantSettingNames()) {
		const auto state = CurrentSetting(session, name);
		result[name] = state.empty() ? QJsonValue() : state["value"];
	}
	return result;
}

QString PrepareSetting(Main::Session *session, const ToolLabels &, ActionCard &card) {
	if (card.name != u"change_setting"_q) return u"invalid action"_q;
	const auto error = SettingArgumentsError(card.args);
	if (!error.isEmpty()) return error;
	const auto name = card.args["setting"].toString();
	const auto before = CurrentSetting(session, name);
	const auto value = card.args["value"].toString();
	const auto after = AssistantSettingTarget(name, before, value);
	if (before.empty() || after.empty()) return u"unavailable"_q;
	card.chats.clear();
	card.sources.clear();
	card.text.clear();
	card.lines.clear();
	card.title = SettingName(name);
	card.detail = Text("Was: %1 → Will be: %2", "Было: %1 → Станет: %2").arg(
		SettingValue(before["value"].toString()), SettingValue(value));
	card.snapshot = {{"setting", name}, {"before", before}};
	return {};
}

void SubmitSetting(Main::Session *session, ActionCard card, ActionDone done) {
	if (card.name != u"change_setting"_q) {
		done({false, {}, u"invalid action"_q});
		return;
	}
	const auto error = SettingArgumentsError(card.args);
	if (!error.isEmpty()) {
		done({false, {}, error});
		return;
	}
	const auto name = card.args["setting"].toString();
	const auto undoing = !card.undo.empty();
	const auto state = undoing ? card.undo : card.snapshot;
	const auto before = CurrentSetting(session, name);
	const auto expected = state[undoing ? "expected" : "before"].toObject();
	if (state["setting"] != name || !SettingSnapshotMatches(name, expected, before)) {
		done({false, Text("Changed. Ask again.", "Изменилось, спросите ещё раз"), u"changed"_q});
		return;
	}
	auto target = undoing ? AssistantSettingUndo(name, state["before"].toObject(), expected, before)
		: AssistantSettingTarget(name, before, card.args["value"].toString());
	if (target.empty() || !AssistantSettingValueValid(name, target["value"].toString())) {
		done({false, {}, u"unavailable"_q});
		return;
	}
	if (undoing && NotifyType(name) && target["mute_until"].toInt() <= base::unixtime::now()) {
		target["mute_until"] = 0;
		target["value"] = u"on"_q;
	}
	ApplySetting(session, name, target, undoing);
	const auto after = CurrentSetting(session, name);
	if (!SettingSnapshotMatches(name, target, after)) {
		done({false, Text("Could not change the setting", "Не получилось изменить настройку"), u"setting unavailable"_q});
		return;
	}
	done({true, undoing ? Text("Restored", "Возвращено") : Text("Setting changed", "Настройка изменена"), {},
		undoing || SettingSnapshotMatches(name, before, after) ? QJsonObject()
			: QJsonObject{{"setting", name}, {"before", before}, {"expected", after}}});
}

} // namespace HqAi
