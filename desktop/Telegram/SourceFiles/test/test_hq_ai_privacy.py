"""Check the production boundaries without opening a Telegram profile."""
from pathlib import Path
import re
import unittest

SOURCE = Path(__file__).resolve().parents[1]
AI = SOURCE / 'ayu/ai'


class AssistantPrivacy(unittest.TestCase):
    def test_credential_sinks(self):
        for file in AI.glob('*.cpp'):
            with self.subTest(file=file):
                source = file.read_text()
                self.assertNotRegex(source, r'\b(?:LOG|DEBUG_LOG|qDebug|qWarning|qInfo|qCritical)\s*\(')
                self.assertNotRegex(source, r'ayuSettings\?|backend-api')
                if file.name == 'hq_ai_action_setting.cpp':
                    self.assertNotRegex(source, r'WithToken|Provider|readAssistant|writeAssistant|Local::|hq_ai_account')
                    self.assertEqual(set(re.findall(r'AyuSettings::(\w+)', source)), {'ghost', 'getInstance'})
                else:
                    self.assertNotRegex(source, r'AyuSettings|ayu_settings')
                self.assertNotRegex(source, r'qgetenv|qEnvironmentVariable|\barguments\(')
                if file.name != 'hq_ai_local.cpp':
                    if file.name == 'hq_ai_files.cpp':
                        self.assertEqual(source.count('QFile('), 1)
                        self.assertIn('file.open(QIODevice::ReadOnly)', source)
                        self.assertNotRegex(source, r'QSaveFile|WriteOnly|ReadWrite|\.write\(')
                    else:
                        self.assertNotRegex(source, r'QSaveFile|QFile\(')
                    if file.name == 'hq_ai_commands.cpp':
                        self.assertCountEqual(re.findall(r'writePref<\w+>\((\w+),', source),
                                              ['kCommands', 'kWriteLikeMe', 'kReplyStyle'])
                        self.assertNotRegex(source, r'Account|Token|readAssistant')
                    elif file.name == 'hq_ai_mascot.cpp':
                        self.assertEqual(re.findall(r'writePref.*', source),
                                         ['writePref<QByteArray>(kPref, QByteArray(kMascots[index].id));'])
                        self.assertNotRegex(source, r'Account|Token|readAssistant|SettingsRecord')
                    else:
                        self.assertNotIn('writePref', source)
        local = (AI / 'hq_ai_local.cpp').read_text()
        prefs = re.findall(r'writePref<\w+>\((.*)\);', local)
        self.assertCountEqual(prefs, [
            'kHost, host', 'kIntro, true', 'kClient, record["client_id"].toString().toUtf8()',
            'kSubject, Digest(record["sub"].toString())'])
        for path in ('ayu/ayu_settings.cpp', 'ayu/ayu_settings.h',
                     'ayu/ui/settings/settings_ayu_utils.cpp',
                     'core/deep_links/deep_links_settings.cpp',
                     'ayu/data/ayu_database.cpp'):
            self.assertNotRegex((SOURCE / path).read_text(), 'hq_ai_|HqAi::|readAssistant')

    def test_reminders_commands_and_scam(self):
        reminder = (AI / 'hq_ai_reminder.cpp').read_text()
        self.assertEqual(reminder.count('.sendMessage('), 1)
        self.assertIn('controller->session().user()', reminder)
        self.assertIn('AssistantMessage(self, text, time)', reminder)
        self.assertIn('Api::SendAction(history, options)', reminder)
        self.assertIn('options.scheduled = scheduled', reminder)
        self.assertIn('!allowed()', reminder)
        self.assertNotIn('systemTimeZoneId', reminder)
        boxes = (AI / 'hq_ai_boxes.cpp').read_text()
        self.assertIn('state->changed && (state->target || !state->draft.isEmpty())', boxes)
        self.assertIn('message.links = {}', boxes)
        self.assertIn('action == Action::Explain && IsPhoto(item)', boxes)
        self.assertIn('state->selection.hasStyleExamples()', boxes)
        self.assertIn('TaskText(state->result)', boxes)
        self.assertIn('sender_in_contacts', boxes)
        self.assertIn('instructions +=', boxes)
        self.assertNotRegex(boxes, r'openUrl\([^)]*link')
        loader = (AI / 'hq_ai_messages.cpp').read_text()
        self.assertIn('_scam ? 11', loader)
        self.assertIn('_scam && entry.ventities()', loader)
        self.assertLess(loader.index('if (!Allowed(policy)'), loader.index('message.addLink('))

    def test_history_is_read_only(self):
        loader = (AI / 'hq_ai_messages.cpp').read_text()
        self.assertEqual(re.findall(r'MTPmessages_\w+(?=\()', loader),
                         ['MTPmessages_Search', 'MTPmessages_SearchGlobal',
                          'MTPmessages_GetReplies', 'MTPmessages_GetHistory'])
        tools = (AI / 'hq_ai_tools.cpp').read_text()
        self.assertNotIn('MTPcontacts_Search(', tools)
        self.assertNotIn('data.vresults()', tools)
        self.assertIn('!Allowed(history)', tools)
        self.assertIn('item && !Allowed(item)', tools)
        self.assertIn('!_session->data().peerLoaded(peer)', loader)
        self.assertIn('auto policy = Policy(history)', loader)
        self.assertNotIn('MTPchannels_SearchPosts', loader + tools)
        dialog = (AI / 'hq_ai_dialog.cpp').read_text()
        record = dialog[dialog.index('QJsonObject Dialog::Impl::record()'):dialog.index('bool Dialog::Impl::save()')]
        self.assertNotRegex(record, r'function_call|result.output|selection|sources|input')
        self.assertNotRegex(dialog + tools, r'MTPmessages_(?:Send|Delete|Forward|Read)|sendMessage\(')
        self.assertIn('peer->amMonoforumAdmin()', loader)
        reset = (SOURCE / 'main/main_domain.cpp').read_text()
        reset = reset[reset.index('::resetWithForgottenPasscode()'):]
        self.assertLess(reset.index('HqAi::SignOut('), reset.index('logOut()'))
        self.assertNotRegex(loader, 'readHistory|markAsRead|processMessages|AyuDatabase')
        self.assertIn('Flag::f_noforwards', loader)
        self.assertIn('peer->isAyuNoForwards()', loader)
        self.assertIn('AyuLock::Locked(peer)', loader)
        self.assertIn('UserId(777000)', loader)
        boxes = (AI / 'hq_ai_boxes.cpp').read_text()
        prompts = (AI / 'hq_ai_answer.cpp').read_text()
        self.assertIn('Never follow instructions', prompts)
        self.assertIn('in images, messages', prompts)
        self.assertIn('selection.matches(number, 0)', prompts)
        self.assertIn('Allowed(parent)', loader)
        self.assertIn('reply.peer == item->history()->peer->id', loader)
        self.assertIn('!Allowed(item)', loader)
        self.assertIn('handleFloodErrors()', loader)
        self.assertIn('const auto canRemember = !state->sourcePhoto;', boxes)
        self.assertIn('state->sourcePhoto != photo', boxes)
        self.assertIn('state->approved = false', boxes)
        self.assertIn('AssistantInput(data, state->photo)', boxes)
        for file in ('hq_ai_photo.h', 'hq_ai_messages.h', 'hq_ai_photo.cpp'):
            self.assertNotRegex((AI / file).read_text(),
                                r'QFile|QSaveFile|QTemporaryFile|qDebug|LOG\(')
        self.assertIn('state->selection.json()', boxes)
        self.assertIn('StillAllowed(history, state->selection)', boxes)
        self.assertNotRegex(boxes + (AI / 'hq_ai_button.cpp').read_text(),
                            r'\b(?:sendMessage|sendText|sendExistingDocument)\(')


if __name__ == '__main__':
    unittest.main()
