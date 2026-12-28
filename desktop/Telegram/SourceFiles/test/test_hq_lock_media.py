#!/usr/bin/env python3
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


class ClosedChatMediaTest(unittest.TestCase):
    def source(self, name):
        return (ROOT / name).read_text()

    def test_viewer_rejects_closed_source_before_opening(self):
        source = self.source('media/view/media_view_overlay_widget.cpp')
        body = source[source.index('void OverlayWidget::show(OpenRequest request)'):]
        self.assertLess(body.index('AyuLock::Closed('), body.index('_drawButtonEnabled ='))
        self.assertIn('AyuLock::Changes(session)', source)
        body = source[source.index('bool OverlayWidget::moveToEntity('):]
        self.assertLess(body.index('AyuLock::Closed('), body.index('setContext('))

    def test_player_checks_origin_and_closes_live_playback(self):
        source = self.source('media/player/media_player_instance.cpp')
        body = source[source.index('void Instance::play(\n'):]
        self.assertLess(body.index('ClosedPlayback(audioId)'), body.index('_pendingContext ='))
        self.assertIn('AyuLock::Changes(session)', source)
        self.assertIn('AyuLock::Closed(', source)
        pip = self.source('media/view/media_view_pip.cpp')
        self.assertIn('AyuLock::Changes(', pip)
        self.assertIn('_panel.widget()->hide()', pip)

    def test_download_views_preserve_but_hide_closed_entries(self):
        source = self.source('data/data_download_manager.cpp')
        loading = source[source.index('auto DownloadManager::loadingList()'):]
        loaded = source[source.index('auto DownloadManager::loadedList()'):]
        self.assertIn('AyuLock::Closed(', loading[:loading.index('loadingListChanges()')])
        self.assertIn('ClosedDownload(', loaded[:loaded.index('loadedResolveDone()')])
        self.assertIn('AyuLock::Changes(session)', source)
        self.assertIn('id.itemId.peer', source)

    def test_started_work_is_finished_after_the_chat_is_closed(self):
        # Reading, forwarding and saving start in an opened chat. Leaving it
        # closes the chat at once and must not lose any of them.
        for name in ('apiwrap.cpp', 'api/api_views.cpp', 'data/data_histories.cpp',
                     'data/data_replies_list.cpp', 'history/history.cpp',
                     'menu/menu_item_download_files.cpp', 'menu/menu_send.cpp',
                     'ayu/utils/telegram_helpers.cpp',
                     'ayu/features/forward/ayu_forward.cpp',
                     'ayu/features/forward/ayu_forward_rich.cpp',
                     'ayu/features/forward/ayu_sync.cpp'):
            with self.subTest(name=name):
                self.assertNotIn('AyuLock::', self.source(name))
        self.assertNotIn('cancelExportFast();\n\t\t\t\treturn false;',
                         self.source('export/export_controller.cpp'))

    def test_names_stay_in_search_and_texts_do_not(self):
        self.assertNotIn('AyuLock::', self.source('api/api_peer_search.cpp'))
        for name in ('api/api_messages_search.cpp', 'dialogs/dialogs_widget.cpp',
                     'dialogs/ui/dialogs_suggestions.cpp',
                     'dialogs/dialogs_search_posts.cpp'):
            with self.subTest(name=name):
                self.assertIn('AyuLock::Closed(', self.source(name))

    def test_news_never_show_protected_channels(self):
        source = self.source('dialogs/dialogs_news_list.cpp')
        self.assertIn('AyuLock::Locked(item->history()->peer)', source)
        self.assertIn('AyuLock::Changes(session)', source)
        self.assertEqual(source.count('FiltersController::filtered('), 1)

    def test_share_window_needs_an_opened_source(self):
        source = self.source('boxes/share_box.cpp')
        for name in ('void FastShareMessage(\n', 'void FastShareMessageToSelf('):
            body = source[source.index(name):]
            self.assertIn('AyuLock::Closed(item->history()->peer)', body[:1200])
        body = source[source.index('ShareBox::SubmitCallback ShareBox::DefaultForwardCallback('):]
        self.assertLess(body.index('AyuLock::Closed('), body.index('checkPaid()'))


if __name__ == '__main__':
    unittest.main()
