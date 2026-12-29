#include "ayu/ai/hq_ai_action.h"

#include "ayu/ai/hq_ai_digest.h"
#include "ayu/ai/hq_ai_settings.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ui/settings/settings_main.h"
#include "boxes/connection_box.h"
#include "boxes/language_box.h"
#include "data/data_folder.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "main/main_session.h"
#include "settings/sections/settings_active_sessions.h"
#include "settings/sections/settings_advanced.h"
#include "settings/sections/settings_chat.h"
#include "settings/sections/settings_folders.h"
#include "settings/sections/settings_notifications.h"
#include "settings/sections/settings_privacy_security.h"
#include "window/window_session_controller.h"

#include <algorithm>
#include <array>

namespace HqAi {
namespace {

struct Screen {
	const char *key;
	const char *en;
	const char *ru;
};

constexpr auto Screens = std::array{
	Screen{ "folders", "Chat folders", "Папки чатов" },
	Screen{ "notifications", "Notifications", "Уведомления" },
	Screen{ "privacy", "Privacy and Security", "Конфиденциальность" },
	Screen{ "devices", "Devices", "Устройства" },
	Screen{ "data_and_storage", "Data and Storage", "Данные и память" },
	Screen{ "appearance", "Chat Settings", "Настройки чатов" },
	Screen{ "proxy", "Proxy Settings", "Настройки прокси" },
	Screen{ "language", "Language", "Язык" },
	Screen{ "hqgram", "HQGram Settings", "Настройки HQGram" },
	Screen{ "assistant", "AI assistant", "ИИ-помощник" },
	Screen{ "digests", "Digests", "Сводки" },
	Screen{ "saved_messages", "Saved Messages", "Избранное" },
	Screen{ "archive", "Archived Chats", "Архив" },
};

const Screen *FindScreen(const QString &key) {
	const auto found = std::find_if(Screens.begin(), Screens.end(), [&](const Screen &screen) {
		return key == QString::fromLatin1(screen.key);
	});
	return found == Screens.end() ? nullptr : &*found;
}

const Screen *CardScreen(const ActionCard &card) {
	return card.name == u"open_screen"_q && card.args.size() == 1
		&& card.args["screen"].isString()
		? FindScreen(card.args["screen"].toString()) : nullptr;
}

} // namespace

QString PrepareScreen(Main::Session*, const ToolLabels&, ActionCard &card) {
	const auto screen = CardScreen(card);
	if (!screen) {
		return u"unavailable"_q;
	}
	card.title = Text(screen->en, screen->ru);
	card.detail = Text("Open this screen to continue.", "Откройте этот экран, чтобы продолжить.");
	card.chats.clear();
	card.sources.clear();
	card.lines.clear();
	card.snapshot = {{ "screen", card.args["screen"] }};
	return {};
}

void SubmitScreen(Main::Session*, ActionCard card, ActionDone done) {
	if (!CardScreen(card) || card.snapshot["screen"] != card.args["screen"]) {
		done({ false, {}, u"unavailable"_q, {} });
		return;
	}
	done({ true, Text("Opened", "Открыто"), {}, {} });
}

void OpenScreen(Window::SessionController *controller, QString screen) {
	if (!controller || !FindScreen(screen)) {
		return;
	}
	if (screen == u"folders"_q) {
		controller->showSettings(Settings::FoldersId());
	} else if (screen == u"notifications"_q) {
		controller->showSettings(Settings::NotificationsId());
	} else if (screen == u"privacy"_q) {
		controller->showSettings(Settings::PrivacySecurityId());
	} else if (screen == u"devices"_q) {
		controller->showSettings(Settings::SessionsId());
	} else if (screen == u"data_and_storage"_q) {
		controller->showSettings(Settings::AdvancedId());
	} else if (screen == u"appearance"_q) {
		controller->showSettings(Settings::ChatId());
	} else if (screen == u"proxy"_q) {
		ProxiesBoxController::Show(controller);
	} else if (screen == u"language"_q) {
		LanguageBox::Show(controller);
	} else if (screen == u"hqgram"_q) {
		controller->showSettings(Settings::AyuMain::Id());
	} else if (screen == u"assistant"_q) {
		ShowSettings(controller);
	} else if (screen == u"digests"_q) {
		ShowDigests(controller);
	} else if (screen == u"saved_messages"_q) {
		controller->showPeerHistory(controller->session().user());
	} else if (screen == u"archive"_q) {
		controller->openFolder(controller->session().data().folder(Data::Folder::kId));
	}
}

} // namespace HqAi
