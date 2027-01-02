package com.radolyn.ayugram.lock;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

/** Regression checks for Telegram entry points that bypass normal chat navigation. */
public class LockRoutesTest {
    private static String source(String relative) throws Exception {
        Path base = Paths.get("src/main/java/org/telegram");
        if (!Files.isDirectory(base)) base = Paths.get("TMessagesProj").resolve(base);
        return new String(Files.readAllBytes(base.resolve(relative+".java")),StandardCharsets.UTF_8);
    }

    @Test public void notificationActionsAndWidgetsCheckTheLock() throws Exception {
        for (String file : new String[]{"WearReplyReceiver","AutoMessageHeardReceiver","NotificationCallbackReceiver",
                "FeedWidgetService","ChatsWidgetService","ContactsWidgetService","TelegramMediaSession"}) {
            assertTrue(file,source("messenger/"+file).contains("ayugram.lock.ChatLocks."));
        }
    }

    @Test public void pushAndGroupedNotificationsUseFreshBuilders() throws Exception {
        String controller = source("messenger/NotificationsController");
        assertTrue(controller.contains("lockedNotification(dialogId, false)"));
        assertTrue(controller.contains("lockedNotification(pushDialogs.size()"));
        int start = controller.indexOf("private NotificationCompat.Builder lockedNotification");
        String builder = controller.substring(start,controller.indexOf("private void showExtraNotifications",start));
        assertTrue(builder.contains("R.string.HqLockMessage"));
        for (String action : new String[]{"setLargeIcon","setBubbleMetadata","addPerson","addAction","setStyle","setShortcutId"}) {
            assertFalse(action,builder.contains(action));
        }
    }

    @Test public void serverListsLeaveOutClosedChatsAndGoOn() throws Exception {
        for (String file : new String[]{"messenger/MediaController","ui/FilteredSearchView","ui/Adapters/DialogsSearchAdapter",
                "ui/Components/ChatAttachAlertAudioLayout","ui/Components/ChatAttachAlertDocumentLayout",
                "ui/Stories/recorder/SelectAudioAlert"}) {
            String code = source(file);
            assertTrue(file,code.contains("ayugram.lock.ChatLocks."));
            assertTrue(file,code.contains("ages.next("));
        }
    }

    @Test public void storageUsageDoesNotListFilesOfClosedChats() throws Exception {
        String list = source("ui/CachedMediaLayout");
        int files = list.indexOf("private abstract class BaseFilesAdapter");
        assertTrue(list.substring(files,list.indexOf("private class ItemInner",files)).contains("if (!shown("));
        String page = source("ui/CacheControlActivity");
        int sheet = page.indexOf("private void showClearCacheDialog");
        assertTrue(page.substring(sheet,page.indexOf("private void cleanupDialogFiles",sheet)).contains("ChatLocks.closed"));
    }

    @Test public void checkPrecedesHistoryCreation() throws Exception {
        String chat = source("ui/ChatActivity");
        int start = chat.indexOf("public boolean onFragmentCreate()");
        assertTrue(chat.substring(start,start+280).contains("ChatLocks.closed"));
        String layout = source("ui/ActionBar/ActionBarLayout");
        int present = layout.indexOf("public boolean presentFragment(NavigationParams params)");
        assertTrue(layout.indexOf("LockScreen.intercept",present) < layout.indexOf("fragment.onFragmentCreate()",present));
    }
}
