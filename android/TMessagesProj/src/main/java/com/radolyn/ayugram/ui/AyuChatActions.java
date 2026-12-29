/* AyuGram chat actions, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ui;

import android.util.SparseArray;
import android.view.View;

import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.filters.AyuFilterSettingsActivity;
import com.radolyn.ayugram.ghost.AyuExclusions;
import com.radolyn.ayugram.ghost.AyuGhost;
import com.radolyn.ayugram.messages.AyuMessagesController;
import com.radolyn.ayugram.messages.AyuDeletion;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.ActionBarPopupWindow;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;

import java.util.ArrayList;

import static org.telegram.messenger.LocaleController.getString;

public final class AyuChatActions {
    public static final int OPTION_HISTORY = 9104;
    public static final int OPTION_PURGE = 9105;
    public static final int OPTION_SELECT = 9106;
    public static final int OPTION_READ_UNTIL = 9107;
    private static final int TOGGLE_GHOST = 9101;
    private final int account;
    private final long dialogId;
    private final ActionBarMenuItem.Item ghost;
    private ActionBarMenuSubItem read;
    private final ArrayList<Runnable> refreshers = new ArrayList<>();

    public AyuChatActions(ChatActivity chat, ActionBarMenuItem header, long topicId, Runnable markRead) {
        account = chat.getCurrentAccount();
        dialogId = chat.getDialogId();
        AyuArchiveActions.register(chat);
        refreshers.add(com.radolyn.ayugram.ai.Assistant.menu(chat, header));
        ghost = header.lazilyAddSubItem(TOGGLE_GHOST, R.drawable.ayu_ghost, "");
        ghost.setOnClickListener(view -> {
            AyuConfig.toggle(account);
            refresh();
            header.toggleSubMenu();
        });
        header.lazilyAddSwipeBackItem(R.drawable.msg_settings, null, getString(R.string.AyuM3ChatMenu), () -> {
            ActionBarPopupWindow.ActionBarPopupWindowLayout layout =
                    new ActionBarPopupWindow.ActionBarPopupWindowLayout(chat.getContext(), 0, chat.getResourceProvider());
            layout.setFitItems(true);
            addItem(chat, layout, R.drawable.msg_arrow_back, R.string.Back,
                    () -> header.getPopupLayout().getSwipeBack().closeForeground());
            addItem(chat, layout, R.drawable.msg_secret, com.radolyn.ayugram.lock.LockScreen.label(account, dialogId), () -> {
                header.toggleSubMenu();
                com.radolyn.ayugram.lock.LockScreen.toggle(chat, dialogId, null);
            });
            if (!org.telegram.messenger.DialogObject.isEncryptedDialog(dialogId)) {
                addItem(chat, layout, R.drawable.msg_edit, R.string.HqTyping, () -> {
                    header.toggleSubMenu();
                    com.radolyn.ayugram.typing.Typing.choose(chat, topicId);
                });
                addItem(chat, layout, R.drawable.msg_download, R.string.HqChatExport, () -> {
                    header.toggleSubMenu();
                    com.radolyn.ayugram.export.ExportChat.show(chat, dialogId);
                });
            }
            read = addItem(chat, layout, R.drawable.msg_check_s, R.string.AyuMarkRead, () -> {
                header.toggleSubMenu();
                markRead.run();
            });
            addItem(chat, layout, R.drawable.msg_recent, R.string.AyuDeletedMessages, () -> {
                header.toggleSubMenu();
                chat.presentFragment(new AyuViewDeleted(account, dialogId, topicId));
            });
            addItem(chat, layout, R.drawable.msg_search, R.string.AyuM3ChatFilters, () -> {
                header.toggleSubMenu();
                chat.presentFragment(new AyuFilterSettingsActivity(account, dialogId));
            });
            if (dialogId < 0) addItem(chat, layout, R.drawable.msg_view_file,
                    chat.showsHiddenPeers() ? R.string.HqHideAgain : R.string.HqShowHidden, () -> {
                        header.toggleSubMenu();
                        chat.toggleHiddenPeers();
                    });
            ActionBarMenuSubItem here = addItem(chat, layout, R.drawable.ayu_ghost, R.string.HqHere, () -> {
                header.toggleSubMenu();
                com.radolyn.ayugram.ghost.ChatGhost.choose(chat, dialogId, () -> {
                    refresh();
                    chat.refreshGhostIcon();
                });
            });
            refreshers.add(() -> here.setSubtext(com.radolyn.ayugram.ghost.ChatGhost.label(account, dialogId)));
            addExclusion(chat, header, layout, R.drawable.msg_archive, R.string.AyuM3ChatSaving, AyuExclusions.SAVE);
            ActionBarMenuSubItem clear = addItem(chat, layout, R.drawable.msg_delete,
                    R.string.AyuM3ClearChatArchive, () -> {
                        header.toggleSubMenu();
                        AyuArchiveActions.confirm(chat, R.string.AyuM3ClearChatArchive, R.string.AyuClearChatArchiveInfo,
                                () -> AyuArchiveActions.purge(account, dialogId, null, null));
                    });
            clear.setColorKeys(Theme.key_text_RedBold, Theme.key_text_RedBold);
            refresh();
            return layout;
        });
        refresh();
    }

    private ActionBarMenuSubItem addItem(ChatActivity chat, ActionBarPopupWindow.ActionBarPopupWindowLayout layout,
                                         int icon, int label, Runnable action) {
        ActionBarMenuSubItem item = ActionBarMenuItem.addItem(layout, icon, getString(label), false, chat.getResourceProvider());
        item.setOnClickListener(view -> action.run());
        return item;
    }

    private void addExclusion(ChatActivity chat, ActionBarMenuItem header,
                              ActionBarPopupWindow.ActionBarPopupWindowLayout layout, int icon, int label, String key) {
        ActionBarMenuSubItem item = addItem(chat, layout, icon, label, () -> {
            if (chat.getParentActivity() == null) return;
            header.toggleSubMenu();
            CharSequence[] options = {getString(R.string.AyuM3ChatDefault), getString(R.string.AyuM3ChatNever),
                    getString(R.string.AyuM3ChatAlways)};
            chat.showDialog(new AlertDialog.Builder(chat.getParentActivity(), chat.getResourceProvider())
                    .setTitle(getString(label))
                    .setItems(options, (dialog, selected) -> {
                        AyuExclusions.set(account, dialogId, key, selected);
                        refresh();
                    })
                    .setNegativeButton(getString(R.string.Cancel), null)
                    .create());
        });
        refreshers.add(() -> {
            int value = AyuExclusions.get(account, dialogId, key);
            item.setSubtext(getString(value == 1 ? R.string.AyuM3ChatNever : value == 2 ? R.string.AyuM3ChatAlways : R.string.AyuM3ChatDefault));
        });
    }

    public void refresh() {
        boolean enabled = AyuConfig.enabled(account);
        ghost.setText(getString(enabled ? R.string.AyuDisableGhost : R.string.AyuEnableGhost));
        if (read != null) read.setVisibility(AyuExclusions.hideRead(account, dialogId) ? View.VISIBLE : View.GONE);
        for (Runnable refresher : refreshers) refresher.run();
    }

    public static boolean isDeleted(MessageObject message) {
        return message != null && AyuMessagesController.isDeleted(message.currentAccount, message.getDialogId(), message.getId());
    }

    /** Returns true when the archive supplied the complete menu for a deleted message. */
    public static boolean fillMessageMenu(MessageObject message, ArrayList<Integer> icons,
                                          ArrayList<CharSequence> items, ArrayList<Integer> options) {
        boolean deleted = isDeleted(message);
        if (deleted || AyuMessagesController.hasHistory(message.currentAccount, message.getDialogId(), message.getId())) {
            items.add(getString(R.string.AyuHistory));
            icons.add(R.drawable.msg_recent);
            options.add(OPTION_HISTORY);
        }
        if (!deleted) {
            return false;
        }
        items.add(getString(R.string.AyuDeletePermanently));
        icons.add(R.drawable.msg_delete);
        options.add(OPTION_PURGE);
        items.add(getString(R.string.Select));
        icons.add(R.drawable.msg_select);
        options.add(OPTION_SELECT);
        if (message.messageOwner.message != null && !message.messageOwner.message.isEmpty()) {
            items.add(getString(R.string.Copy));
            icons.add(R.drawable.msg_copy);
            options.add(ChatActivity.OPTION_COPY);
        }
        if (message.isPhoto() || message.isVideo() || message.isGif()) {
            items.add(getString(R.string.SaveToGallery));
            icons.add(R.drawable.msg_gallery);
            options.add(ChatActivity.OPTION_SAVE_TO_GALLERY);
        } else if (message.getDocument() != null) {
            items.add(getString(R.string.SaveToDownloads));
            icons.add(R.drawable.msg_download);
            options.add(ChatActivity.OPTION_SAVE_TO_DOWNLOADS_OR_MUSIC);
        }
        return true;
    }

    /** Adds local copy/save entries after Telegram has built the ordinary message menu. */
    public static void fillRestrictedMenu(MessageObject message, ArrayList<Integer> icons,
                                         ArrayList<CharSequence> items, ArrayList<Integer> options) {
        if (!com.radolyn.ayugram.extras.AyuExtras.allowRestrictedCopy(message)) return;
        if (!(message.messageOwner.noforwards || org.telegram.messenger.MessagesController
                .getInstance(message.currentAccount).isPeerNoForwards(message.getDialogId()))) return;
        if (!android.text.TextUtils.isEmpty(message.messageText) || !android.text.TextUtils.isEmpty(message.caption)) {
            addLocalAction(ChatActivity.OPTION_COPY, R.drawable.msg_copy, R.string.Copy, icons, items, options);
        }
        if (message.isPhoto() || message.isVideo() || message.isGif()) {
            addLocalAction(ChatActivity.OPTION_SAVE_TO_GALLERY, R.drawable.msg_gallery, R.string.SaveToGallery, icons, items, options);
        } else if (message.getDocument() != null) {
            addLocalAction(ChatActivity.OPTION_SAVE_TO_DOWNLOADS_OR_MUSIC, R.drawable.msg_download, R.string.SaveToDownloads, icons, items, options);
        }
    }

    private static void addLocalAction(int option, int icon, int title, ArrayList<Integer> icons,
                                       ArrayList<CharSequence> items, ArrayList<Integer> options) {
        if (options.contains(option)) return;
        options.add(option);
        icons.add(icon);
        items.add(getString(title));
    }

    public static void addReadUntil(boolean regularChat, boolean thread, boolean topic, MessageObject message,
                                    ArrayList<Integer> icons, ArrayList<CharSequence> items, ArrayList<Integer> options) {
        if (message == null || !AyuChatMenuPolicy.canReadUntil(regularChat, thread, topic,
                AyuGhost.canReadUntil(message.currentAccount, message))) return;
        addLocalAction(OPTION_READ_UNTIL, R.drawable.msg_check_s, R.string.AyuM3ReadUntil, icons, items, options);
    }

    public static ArrayList<Integer> keepDeletedMessages(int account, ArrayList<Integer> ids,
                                                         SparseArray<MessageObject> visibleMessages) {
        ArrayList<Integer> remaining = new ArrayList<>();
        for (int id : ids) {
            MessageObject message = visibleMessages.get(id);
            // Call log actions use Telegram's account-wide non-channel ID namespace.
            if (message != null && !AyuDeletion.isPermitted(account, message.getDialogId(), id, ids)
                    && !(message.getDialogId() > 0 && AyuDeletion.isPermitted(account, 0, id, ids))
                    && (id > 0 || message.messageOwner.random_id != 0)) {
                AyuMessagesController.saveDeletedVisible(account, message);
                message.forceUpdate = true;
            } else {
                remaining.add(id);
            }
        }
        return remaining;
    }

    public static void keepDialogMessages(int account, ArrayList<MessageObject> messages) {
        for (MessageObject message : messages) {
            if (!message.isDateObject && !message.isSponsored()
                    && (message.getId() > 0 || message.messageOwner.random_id != 0)) {
                AyuMessagesController.saveDeletedVisible(account, message);
                message.forceUpdate = true;
            }
        }
    }

    public static String deletedTime(MessageObject message, String time) {
        if (isDeleted(message)) {
            return com.radolyn.ayugram.extras.AyuExtras.deletedTime(message, time);
        }
        return time;
    }
}
