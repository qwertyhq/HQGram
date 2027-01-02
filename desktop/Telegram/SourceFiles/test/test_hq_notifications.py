#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


def source(path):
    return (ROOT / path).read_text()


def body(path, name):
    text = source(path)
    start = text.index(name)
    opening = text.index('{', start)
    depth = 1
    end = opening + 1
    while depth:
        depth += (text[end] == '{') - (text[end] == '}')
        end += 1
    return text[opening:end]


class NotificationPrivacy(unittest.TestCase):
    def test_actual_display_options_with_closed_chat_and_grouped_item(self):
        options = body('window/notifications_manager.cpp',
                       'Manager::DisplayOptions Manager::getNotificationOptions(')
        fields = body('window/notifications_manager.h', 'struct DisplayOptions')
        program = r'''
#include <cassert>
namespace Data { enum class ItemNotificationType { Message, Reaction }; }
struct Topic {};
struct PeerData {
 bool closed = false;
 bool secret = false;
 bool isSecretChat() const { return secret; }
 bool isSelf() const { return false; }
 bool isBroadcast() const { return false; }
 int slowmodeSecondsLeft() const { return 0; }
 int starsPerMessageChecked() const { return 0; }
 bool isNotificationsUser() const { return false; }
 bool isVerifyCodes() const { return false; }
};
namespace AyuLock { bool Locked(PeerData *peer) { return peer->closed; } }
struct PeerRef { PeerData *value; PeerData *get() const { return value; } };
struct History { PeerRef peer; };
struct HistoryItem {
 History *owner;
 History *history() const { return owner; }
 Topic *topic() const { return nullptr; }
 bool out() const { return false; }
 bool isFromScheduled() const { return false; }
};
namespace Data { template<class T> bool CanSendTexts(T*) { return true; } }
namespace Core {
struct Settings {
 enum class NotifyView { ShowPreview, ShowName, ShowNothing };
 NotifyView view = NotifyView::ShowPreview;
 NotifyView notifyView() const { return view; }
};
struct Application {
 Settings value;
 bool locked = false;
 bool passcodeLocked() const { return locked; }
 Settings &settings() { return value; }
};
Application &App() { static Application app; return app; }
}
struct Option { bool value() const { return false; } } HideReplyButtonOption;
struct Manager {
 struct DisplayOptions FIELDS;
 DisplayOptions getNotificationOptions(HistoryItem *item,
  Data::ItemNotificationType type, PeerData *peer = nullptr) const;
 bool forceHideDetails() const { return false; }
};
Manager::DisplayOptions Manager::getNotificationOptions(
 HistoryItem *item, Data::ItemNotificationType type, PeerData *contextPeer) const BODY
int main() {
 auto peer = PeerData();
 auto history = History{ { &peer } };
 auto item = HistoryItem{ &history };
 auto manager = Manager();
 const auto kind = Data::ItemNotificationType::Message;
 auto shown = manager.getNotificationOptions(&item, kind);
 assert(!shown.hideNameAndPhoto && !shown.hideMessageText);
 assert(!shown.hideReplyButton && !shown.hideMarkAsRead);
 peer.secret = true;
 auto secret = manager.getNotificationOptions(&item, kind);
 assert(secret.hideMessageText && secret.hideReplyButton && !secret.hideNameAndPhoto);
 peer.secret = false;
 peer.closed = true;
 auto hidden = manager.getNotificationOptions(&item, kind);
 assert(hidden.chatClosed && hidden.hideNameAndPhoto && hidden.hideMessageText);
 assert(hidden.hideReplyButton && hidden.hideMarkAsRead);
 auto grouped = manager.getNotificationOptions(nullptr, kind, &peer);
 assert(grouped.chatClosed && grouped.hideNameAndPhoto && grouped.hideMessageText);
 assert(grouped.hideReplyButton && grouped.hideMarkAsRead);
 peer.closed = false;
 Core::App().locked = true;
 auto appLocked = manager.getNotificationOptions(&item, kind);
 assert(appLocked.hideNameAndPhoto && appLocked.hideMessageText);
 assert(appLocked.hideReplyButton && appLocked.hideMarkAsRead);
 assert(!appLocked.chatClosed);
}
'''.replace('FIELDS', fields).replace('BODY', options)
        with tempfile.TemporaryDirectory(prefix='hq-notify-') as tmp:
            binary = str(pathlib.Path(tmp) / 'display-options')
            build = subprocess.run(['nice', '-n', '10', 'clang++', '-std=c++20',
                                    '-O0', '-x', 'c++', '-', '-o', binary],
                                   input=program, text=True, capture_output=True)
            self.assertEqual(build.returncode, 0, build.stderr)
            run = subprocess.run([binary], text=True, capture_output=True)
            self.assertEqual(run.returncode, 0, run.stderr)

    def test_windows_toast_template_omits_reply_and_read_actions(self):
        template = body('platform/win/notifications_manager_win.cpp',
                        'std::wstring NotificationTemplate(')
        fields = body('window/notifications_manager.h', 'struct DisplayOptions')
        program = r'''
#include <cassert>
#include <string>
struct QString {
 QString &replace(char, const char*) { return *this; }
 std::wstring toStdWString() const { return L"opaque-id"; }
};
struct Options FIELDS;
std::wstring NotificationTemplate(QString id, Options options) BODY
int main() {
 for (auto hideReply : {false, true}) {
  for (auto hideRead : {false, true}) {
   auto options = Options();
   options.hideReplyButton = hideReply;
   options.hideMarkAsRead = hideRead;
   const auto xml = NotificationTemplate({}, options);
   assert((xml.find(L"hint-inputId") == std::wstring::npos) == hideReply);
   assert((xml.find(L"action=mark") == std::wstring::npos) == hideRead);
  }
 }
}
'''.replace('FIELDS', fields).replace('BODY', template)
        with tempfile.TemporaryDirectory(prefix='hq-toast-') as tmp:
            binary = str(pathlib.Path(tmp) / 'toast-template')
            build = subprocess.run(['nice', '-n', '10', 'clang++', '-std=c++20',
                                    '-O0', '-x', 'c++', '-', '-o', binary],
                                   input=program, text=True, capture_output=True)
            self.assertEqual(build.returncode, 0, build.stderr)
            run = subprocess.run([binary], text=True, capture_output=True)
            self.assertEqual(run.returncode, 0, run.stderr)

    def test_native_payload_has_no_chat_details_or_account_name(self):
        text = body('window/notifications_manager.cpp',
                    'void NativeManager::doShowNotification(')
        self.assertGreaterEqual(text.count('options.chatClosed'), 4)
        self.assertIn('AyuLock::NotificationText()', text)
        self.assertIn('!options.hideMarkAsRead', text)

    def test_custom_popup_covers_grouped_messages_and_late_photo(self):
        text = body('window/notifications_manager_default.cpp',
                    'void Notification::updateNotifyDisplay(')
        self.assertIn('_peer);', text)
        self.assertGreaterEqual(text.count('options.chatClosed'), 2)
        late = body('window/notifications_manager_default.cpp',
                    'void Notification::updatePeerPhoto(')
        self.assertIn('AyuLock::Locked(', late)
        unlink = body('window/notifications_manager_default.cpp',
                      'bool Notification::unlinkHistory(')
        self.assertIn('AyuLock::Locked(', unlink)
        self.assertIn('hide();', unlink)

    def test_all_stale_actions_check_lock_before_sending(self):
        path = 'window/notifications_manager.cpp'
        for name in ['void Manager::notificationReplied(',
                     'void Manager::notificationActionActivated(',
                     'void Manager::notificationActivated(']:
            with self.subTest(name=name):
                self.assertRegex(body(path, name), r'AyuLock::(Closed|Locked)\(')
        self.assertIn('AyuLock::Locked(', body(
            'window/notifications_manager_default.cpp', 'bool Notification::canReply('))

    def test_protecting_chat_retracts_existing_notifications(self):
        text = body('window/notifications_manager.cpp', 'void System::watchHistory(')
        self.assertIn('AyuLock::Changes(', text)
        self.assertIn('AyuLock::Locked(', text)
        self.assertIn('clearFromHistory(', text)
        self.assertIn('watchHistory(', body('window/notifications_manager.cpp',
                                          'void System::schedule('))
        for path, methods in [
            ('platform/mac/notifications_manager_mac.mm', ['takeFromHistory']),
            ('platform/mac/notifications_manager_mac_un.mm', ['takeFromHistory', 'removeWhenDone']),
            ('platform/win/notifications_manager_win.cpp', ['clearFromHistory', 'tryHide']),
            ('platform/linux/notifications_manager_linux.cpp', ['clearFromHistory', 'withdraw_notification', 'call_close_notification']),
            ('window/notifications_manager_default.cpp', ['doClearFromHistory', 'unlinkHistory']),
        ]:
            for method in methods:
                with self.subTest(path=path, method=method):
                    self.assertIn(method, source(path))

    def test_native_backends_respect_common_privacy_flags(self):
        for path in [
            'platform/mac/notifications_manager_mac.mm',
            'platform/mac/notifications_manager_mac_un.mm',
            'platform/win/notifications_manager_win.cpp',
            'platform/linux/notifications_manager_linux.cpp',
        ]:
            with self.subTest(path=path):
                text = source(path)
                for flag in ['hideNameAndPhoto', 'hideReplyButton', 'hideMarkAsRead']:
                    self.assertIn(flag, text)
                self.assertIn('notificationReplied(', text)
                if '/win/' not in path:
                    self.assertIn('notificationActionActivated(', text)
                else:
                    self.assertIn('action == "mark"', text)

    def test_photo_helpers_cannot_export_locked_userpic(self):
        path = 'window/notifications_utilities.cpp'
        for name in ['QImage GenerateUserpic(', 'QString CachedUserpics::get(']:
            self.assertIn('AyuLock::Locked(', body(path, name))


if __name__ == '__main__':
    unittest.main()
