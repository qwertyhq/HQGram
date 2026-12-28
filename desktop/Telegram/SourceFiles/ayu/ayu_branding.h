#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QRegularExpression>
#include <map>

namespace Ayu {

[[nodiscard]] const std::map<QByteArray, QByteArray> &RussianTranslations();

[[nodiscard]] inline QByteArray BrandedTranslation(
		const QByteArray &key,
		const QByteArray &value) {
	if (key == "ayu_SettingsDescription"
		|| key == "ayu_ReduceNetworkActivityDescription"
		|| key == "ayu_SettingsWatermark"
		|| key == "ayu_ExteraChatsAlert"
		|| key == "lng_intro_about") {
		return {};
	}
	if (key == "ayu_SupporterPopup"
		|| key == "ayu_OfficialResourcePopup"
		|| key.startsWith("ayu_Support")) {
		return value;
	}
	if (key == "ayu_AyuPreferences" && value == "AyuGram Preferences") {
		return "HQGram Settings";
	}
	if (key.startsWith("ayu_")) {
		static const auto brand = QRegularExpression(
			QString::fromLatin1(
				R"((?:[a-z]+://|www\.)\S+(*SKIP)(*F)|(?<![\w@./])AyuGram(?: Desktop)?(?![\w-]|\.[a-z]))"),
			QRegularExpression::CaseInsensitiveOption);
		return QString::fromUtf8(value).replace(
			brand,
			QString::fromLatin1("HQGram")).toUtf8();
	}
	if (!value.contains("Telegram")) {
		return value;
	}
	auto result = value;
	if (key == "lng_open_from_tray"
		|| key == "lng_quit_from_tray"
		|| key == "lng_tray_icon_text"
		|| key == "lng_update_telegram"
		|| key == "lng_message_unsupported"
		|| key == "lng_unsupported_message_text"
		|| key == "lng_unsupported_block_text"
		|| key == "lng_mac_menu_show"
		|| key == "lng_settings_auto_start"
		|| key == "lng_settings_add_sendto"
		|| key == "lng_settings_passcode_lock_app"
		|| key == "lng_settings_use_winhello_about"
		|| key == "lng_settings_use_touchid_about"
		|| key == "lng_settings_use_applewatch_about"
		|| key == "lng_settings_use_systempwd_about"
		|| key == "lng_passcode_winhello_unlock"
		|| key == "lng_passcode_unlock_about"
		|| key == "lng_bad_photo"
		|| key == "lng_bad_video"
		|| key == "lng_sure_save_language"
		|| key == "lng_download_path_default_radio"
		|| key == "lng_local_storage_device_usage"
		|| key == "lng_proxy_web_fallback"
		|| key == "lng_theme_editor_need_unlock"
		|| key == "lng_group_call_mac_accessibility"
		|| key == "lng_no_mic_permission"
		|| key == "lng_passport_app_out_of_date"
		|| key == "lng_export_progress"
		|| key == "lng_screen_reader_confirm_text"
		|| key == "lng_stories_unsupported"
		|| key == "lng_wallet_protection_passcode_about"
		|| key == "lng_wallet_protection_open_about"
		|| key == "lng_wallet_protection_create_about"
		|| key == "lng_open_link_unsupported") {
		result.replace("Telegram Desktop", "HQGram");
		result.replace("Telegram", "HQGram");
	} else if (key != "lng_settings_passkeys_unsigned_error"
		&& key != "lng_terms_delete_warning"
		&& key != "lng_language_not_ready_about") {
		result.replace("Telegram Desktop", "HQGram");
	}
	return result;
}

} // namespace Ayu
