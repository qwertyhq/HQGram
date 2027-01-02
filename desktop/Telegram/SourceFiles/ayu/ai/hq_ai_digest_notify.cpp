#include "ayu/ai/hq_ai_digest_notify.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_chat.h"
#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_digest.h"
#include "ayu/ai/hq_ai_markdown.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/weak_ptr.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "data/data_user.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "mainwindow.h"
#include "platform/platform_notifications_manager.h"
#include "ui/rp_widget.h"
#include "ui/toast/toast.h"
#include "window/notifications_manager.h"
#include "window/window_controller.h"
#include "window/window_session_controller.h"

#include <QtCore/QUuid>
#include <QtWidgets/QApplication>

#include <algorithm>
#include <map>
#include <set>

namespace HqAi {
namespace {

constexpr auto kDigestToastDuration = crl::time(10000);

struct Notice {
	base::weak_ptr<Main::Session> session;
	QString conversation;
	QString title;
	QString body;
#ifndef Q_OS_MACOS
	Window::Notifications::Manager::NotificationId native;
#endif // !Q_OS_MACOS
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
	if (Core::App().passcodeLocked()) {
		if (const auto window = NoticeWindow(session)) {
			window->widget()->showFromTray();
			window->widget()->setInnerFocus();
		}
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
	const auto window = session->tryResolveWindow();
	if (!window || &window->session() != session) return;
	window->widget()->showFromTray();
	window->widget()->setInnerFocus();
	if (conversation.isEmpty()) {
		ShowDigests(window);
	} else {
		const auto dialog = AssistantDialog(session);
		const auto list = dialog->conversations();
		if (dialog->conversationId() != conversation && std::none_of(list.begin(), list.end(), [&](const DialogConversation &item) {
			return item.id == conversation;
		})) {
			ShowDigests(window);
			return;
		}
		dialog->selectConversation(std::move(conversation));
		ShowChat(window);
	}
}

void Forget(const QString &token) {
	const auto found = Notices.find(token);
	if (found == Notices.end()) return;
	ClearDigestNotification(token);
	Notices.erase(found);
}

void Dismiss(const QString &token) {
	const auto found = Notices.find(token);
	if (found == Notices.end()) return;
	if (const auto toast = found->second.toast.get()) toast->hide();
	Forget(token);
}

void ShowToast(const QString &token) {
	const auto found = Notices.find(token);
	if (found == Notices.end()) {
		return;
	}
	auto &notice = found->second;
	const auto session = notice.session.get();
	const auto window = session ? Core::App().activePrimaryWindow() : nullptr;
	if (!window) {
		Dismiss(token);
		return;
	}
	auto text = tr::marked(window->maybeSession() == session
		? DigestNotificationBody(token)
		: QString());
	if (!text.text.isEmpty()) text.append('\n');
	text.append(tr::link(Text("Open", "Открыть"), 1));
	notice.toast = Ui::Toast::Show(window->widget(), {
		.title = notice.title,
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
	if (const auto toast = notice.toast.get()) {
		QObject::connect(toast->widget().get(), &QObject::destroyed, [token] {
			Forget(token);
		});
	} else {
		Forget(token);
	}
}

void ShowNotice(const QString &token) {
	const auto active = QApplication::activeWindow();
	if (active && !active->isMinimized()) {
		ShowToast(token);
	} else if (!PostDigestNotification(
			token,
			DigestNotificationBody(token),
			[token] { ShowToast(token); })) {
		ShowToast(token);
	}
}

bool EnabledFor(Main::Session *session) {
	return session && Enabled() && !SigningIn()
		&& Core::App().settings().desktopNotify()
		&& Core::App().notifications().allowsNotifications(session);
}

void Notify(Main::Session *session, QString conversation, QString title, QString body) {
	if (!EnabledFor(session)) return;
	ClearDialogNotification(session, conversation);
	const auto token = QUuid::createUuid().toString(QUuid::WithoutBraces);
	auto &notice = Notices[token];
	notice.session = base::make_weak(session);
	notice.conversation = std::move(conversation);
	notice.title = std::move(title);
	notice.body = std::move(body);
	static auto sessions = std::set<Main::Session*>();
	if (sessions.emplace(session).second) {
		session->lifetime().add([session] {
			sessions.erase(session);
			for (auto i = Notices.begin(); i != Notices.end();) {
				const auto current = i++->first;
				const auto owner = Notices.at(current).session.get();
				if (!owner || owner == session) Dismiss(current);
			}
		});
	}
	ProviderChanges() | rpl::on_next([=] { Dismiss(token); }, notice.lifetime);
	Changes() | rpl::on_next([=] {
		if (!EnabledFor(session)) Dismiss(token);
	}, notice.lifetime);
	Core::App().notifications().settingsChanged() | rpl::on_next([=] {
		if (!EnabledFor(session)) Dismiss(token);
	}, notice.lifetime);
	Core::App().passcodeLockValue() | rpl::skip(1) | rpl::on_next(
		[token](bool locked) {
			if (locked) {
				Dismiss(token);
			}
		}, notice.lifetime);
	ShowNotice(token);
}

} // namespace

#ifndef Q_OS_MACOS
bool PostDigestNotification(const QString &token, const QString &text, Fn<void()>) {
	const auto manager = dynamic_cast<Platform::Notifications::Manager*>(
		Core::App().notifications().nativeManager());
	if (!manager) return false;
	if (manager->skipToast()) {
		Forget(token);
		return true;
	}
	auto &notice = Notices.at(token);
	const auto session = notice.session.get();
	if (!session) return false;
	const auto peer = session->user();
	static auto nextId = qint64(-1);
	notice.native = {
		.contextId = { .sessionId = session->uniqueId(), .peerId = peer->id },
		.msgId = MsgId(--nextId),
	};
	auto view = peer->createUserpicView();
	manager->doShowNativeNotification({
		.peer = peer,
		.itemId = notice.native.msgId,
		.title = notice.title,
		.message = text,
		.options = {
			.hideNameAndPhoto = true,
			.hideMarkAsRead = true,
			.hideReplyButton = true,
		},
	}, view);
	return true;
}

void ClearDigestNotification(const QString &token) {
	auto &notice = Notices.at(token);
	if (!notice.native.msgId) return;
	if (const auto manager = dynamic_cast<Platform::Notifications::Manager*>(
			Core::App().notifications().nativeManager())) {
		manager->hideNotification(notice.native);
	}
	notice.native = {};
}

bool ActivateAssistantNotification(quint64 sessionId, qint64 messageId) {
	for (const auto &[token, notice] : Notices) {
		if (notice.native.contextId.sessionId == sessionId
			&& notice.native.msgId.bare == messageId && messageId) {
			ActivateDigestNotification(token);
			return true;
		}
	}
	return false;
}
#endif // !Q_OS_MACOS

QString DigestNotificationTitle(const QString &token) {
	const auto found = Notices.find(token);
	return found != Notices.end() && EnabledFor(found->second.session.get())
		? found->second.title : QString();
}

QString DigestNotificationBody(const QString &token) {
	const auto found = Notices.find(token);
	return found != Notices.end() && !Core::App().passcodeLocked()
		&& !Core::App().screenIsLocked()
		&& Core::App().settings().notifyView() == Core::Settings::NotifyView::ShowPreview
		? found->second.body : QString();
}

void ClearDialogNotification(Main::Session *session, const QString &conversation) {
	for (auto i = Notices.begin(); i != Notices.end();) {
		const auto &notice = i->second;
		if (notice.session.get() == session
			&& (conversation.isNull() || notice.conversation == conversation)) {
			const auto token = i++->first;
			Dismiss(token);
		} else {
			++i;
		}
	}
}

void ActivateDigestNotification(QString token) {
	const auto found = Notices.find(token);
	if (found == Notices.end()) {
		return;
	}
	const auto session = found->second.session;
	const auto conversation = found->second.conversation;
	Dismiss(token);
	if (const auto strong = session.get()) {
		Open(strong, conversation);
	}
}

void NotifyDigest(Main::Session *session, QString title, QString conversationId) {
	Notify(session, conversationId.isEmpty() ? u""_q : conversationId,
		HiddenText(), std::move(title));
}

void NotifyDialog(Main::Session *session, const QString &conversation,
		DialogNotice kind, QString text, const ToolLabels &labels) {
	if (!EnabledFor(session)) return;
	if (!Core::App().passcodeLocked() && ChatInFocus(session)
		&& AssistantDialog(session)->conversationId() == conversation) {
		ClearDialogNotification(session, conversation);
		return;
	}
	const auto title = kind == DialogNotice::Answer
		? Text("Answer ready", "Ответ готов")
		: kind == DialogNotice::Failure
		? Text("The assistant stopped", "Помощник остановился")
		: Text("The assistant needs your decision", "Помощник ждёт вашего решения");
	if (Core::App().passcodeLocked() || kind == DialogNotice::Decision) {
		text.clear();
	} else if (kind == DialogNotice::Answer) {
		auto data = MarkdownInput{ .text = text.left(1000), .messageCount = INT_MAX };
		for (const auto history : labels.chats) {
			data.chatNames.push_back(Allowed(history)
				? ChatTitle(history, Ayu::UseRussian()) : QString());
		}
		text = MarkdownForSending(data).text.simplified();
		if (text.size() > 200) text.truncate(text[199].isHighSurrogate() ? 199 : 200);
	}
	Notify(session, conversation, title, std::move(text));
}

} // namespace HqAi
