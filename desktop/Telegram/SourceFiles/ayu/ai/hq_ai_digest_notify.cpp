#include "ayu/ai/hq_ai_digest_notify.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_chat.h"
#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_digest.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/weak_ptr.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "mainwindow.h"
#include "ui/toast/toast.h"
#include "window/notifications_manager.h"
#include "window/window_controller.h"
#include "window/window_session_controller.h"

#include <QtCore/QUuid>

#include <algorithm>
#include <map>

namespace HqAi {
namespace {

constexpr auto kDigestToastDuration = crl::time(10000);

struct Notice {
	base::weak_ptr<Main::Session> session;
	QString conversation;
	QString title;
	base::weak_ptr<Ui::Toast::Instance> toast;
	rpl::lifetime lifetime;
};

std::map<QString, Notice> Notices;

QString HiddenText() {
	return Text("Digest ready", "Сводка готова");
}

Window::Controller *NoticeWindow(Main::Session *session) {
	auto result = static_cast<Window::Controller*>(nullptr);
	Core::App().enumerateWindows([&](not_null<Window::Controller*> window) {
		if (window->maybeSession() == session
			&& (!result || window->isPrimary())) {
			result = window;
		}
	});
	return result ? result : Core::App().activePrimaryWindow();
}

void Open(Main::Session *session, QString conversation) {
	if (!Enabled() || SigningIn()) {
		return;
	}
	const auto window = session->tryResolveWindow();
	if (!window || &window->session() != session) {
		return;
	}
	window->widget()->showFromTray();
	window->widget()->setInnerFocus();
	if (Core::App().passcodeLocked()) {
		Core::App().passcodeLockValue() | rpl::filter([](bool locked) {
			return !locked;
		}) | rpl::take(1) | rpl::on_next(
			[weak = base::make_weak(session), conversation](bool) {
				if (const auto session = weak.get()) {
					Open(session, conversation);
				}
			}, session->lifetime());
		return;
	}
	if (conversation.isEmpty()) {
		ShowDigests(window);
	} else {
		const auto dialog = AssistantDialog(session);
		const auto list = dialog->conversations();
		if (std::none_of(list.begin(), list.end(), [&](const DialogConversation &item) {
			return item.id == conversation;
		})) {
			ShowDigests(window);
			return;
		}
		dialog->selectConversation(std::move(conversation));
		ShowChat(window);
	}
}

void ShowToast(const QString &token) {
	const auto found = Notices.find(token);
	if (found == Notices.end()) {
		return;
	}
	auto &notice = found->second;
	const auto session = notice.session.get();
	const auto window = session ? NoticeWindow(session) : nullptr;
	if (!window) {
		return;
	}
	if (const auto toast = notice.toast.get()) {
		toast->hide();
	}
	const auto hidden = Core::App().passcodeLocked() || window->maybeSession() != session;
	auto text = tr::marked(hidden ? HiddenText() : notice.title);
	text.append('\n');
	text.append(tr::link(Text("Open", "Открыть"), 1));
	notice.toast = Ui::Toast::Show(window->widget(), {
		.title = Text("AI assistant", "ИИ-помощник"),
		.text = std::move(text),
		.filter = [token](const ClickHandlerPtr &, Qt::MouseButton button) {
			if (button == Qt::LeftButton) {
				ActivateDigestNotification(token);
			}
			return false;
		},
		.acceptinput = true,
		.duration = kDigestToastDuration,
	});
}

void ShowNotice(const QString &token) {
	const auto found = Notices.find(token);
	if (found == Notices.end()) {
		return;
	}
	if (const auto toast = found->second.toast.get()) {
		toast->hide();
		found->second.toast = {};
	}
	const auto text = Core::App().passcodeLocked()
		? HiddenText() : found->second.title;
	if (!PostDigestNotification(token, text, [token] { ShowToast(token); })) {
		ShowToast(token);
	}
}

} // namespace

#ifndef Q_OS_MAC
bool PostDigestNotification(const QString &, const QString &, Fn<void()>) {
	return false;
}

void ClearDigestNotification(const QString &) {
}
#endif // !Q_OS_MAC

QString DigestNotificationBody(const QString &token) {
	const auto found = Notices.find(token);
	if (found == Notices.end() || !found->second.session || !Enabled() || SigningIn()) {
		return {};
	}
	return Core::App().passcodeLocked() ? HiddenText() : found->second.title;
}

void ActivateDigestNotification(QString token) {
	const auto found = Notices.find(token);
	if (found == Notices.end()) {
		return;
	}
	const auto session = found->second.session;
	const auto conversation = found->second.conversation;
	if (const auto toast = found->second.toast.get()) {
		toast->hide();
	}
	Notices.erase(found);
	ClearDigestNotification(token);
	if (const auto strong = session.get()) {
		Open(strong, conversation);
	}
}

void NotifyDigest(Main::Session *session, QString title, QString conversationId) {
	if (!session || !Enabled() || SigningIn()
		|| !Core::App().settings().desktopNotify()
		|| !Core::App().notifications().accountSelected(session)) {
		return;
	}
	const auto token = QUuid::createUuid().toString(QUuid::WithoutBraces);
	auto &notice = Notices[token];
	notice.session = base::make_weak(session);
	notice.conversation = std::move(conversationId);
	notice.title = title.trimmed().isEmpty() ? HiddenText() : std::move(title);
	session->lifetime().add([token] {
		const auto found = Notices.find(token);
		if (found != Notices.end()) {
			if (const auto toast = found->second.toast.get()) {
				toast->hide();
			}
			Notices.erase(found);
		}
		ClearDigestNotification(token);
	});
	Core::App().passcodeLockValue() | rpl::skip(1) | rpl::on_next(
		[token](bool locked) {
			if (locked) {
				ClearDigestNotification(token);
				ShowNotice(token);
			}
		}, notice.lifetime);
	ShowNotice(token);
}

} // namespace HqAi
