package com.radolyn.ayugram.messages;

import android.content.SharedPreferences;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;

public final class ArchivePolicy {
    private static SharedPreferences prefs(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_archive_" + UserConfig.getInstance(account).getClientUserId(), 0);
    }
    public static boolean enabled(int account, int type) { return prefs(account).getBoolean("type" + type, true); }
    public static void toggle(int account, int type) { prefs(account).edit().putBoolean("type"+type, !enabled(account,type)).apply(); }
    public static long limit(int account, boolean wifi) { return prefs(account).getLong(wifi ? "wifi" : "mobile", 0); }
    public static void limit(int account, boolean wifi, long bytes) { prefs(account).edit().putLong(wifi ? "wifi" : "mobile", bytes).apply(); }
    public static boolean allows(int account, long id) {
        MessagesController mc = MessagesController.getInstance(account);
        if (id < 0) {
            TLGen_Chat chat = mc.getChat(-id);
            return enabled(account, ChatObject.isChannel(chat) && !chat.megagroup ? 2 : 1);
        }
        TLGen_User user = mc.getUser(id);
        return enabled(account, user != null && user.bot ? 3 : 0);
    }
    static void fetch(int account, long owner, TLRPC.Message message) {
        long limit = limit(account, ApplicationLoader.isConnectedToWiFi());
        if (limit == 0 || !ApplicationLoader.isNetworkOnline()) return;
        TLRPC.Document doc = MessageObject.getDocument(message);
        TLRPC.Photo photo = MessageObject.getPhoto(message);
        TLRPC.PhotoSize size = photo == null ? null : FileLoader.getClosestPhotoSizeWithSize(photo.sizes, AndroidUtilities.getPhotoSize());
        long bytes = doc != null ? doc.size : size != null ? size.size : 0;
        if (bytes <= 0 || bytes > limit) return;
        FileLoader loader = FileLoader.getInstance(account);
        if (loader.getPathToAttach(doc != null ? doc : size).isFile() || loader.getPathToAttach(doc != null ? doc : size, true).isFile()
                || AyuMessagesController.getSavedAttachment(account, MessageObject.getFileName(message)) != null) return;
        AndroidUtilities.runOnUIThread(() -> {
            if (owner != UserConfig.getInstance(account).getClientUserId() || bytes > limit(account, ApplicationLoader.isConnectedToWiFi())) return;
            MessageObject parent = new MessageObject(account, message, false, false);
            if (doc != null) loader.loadFile(doc, parent, FileLoader.PRIORITY_LOW, 1);
            else loader.loadFile(ImageLocation.getForPhoto(size, photo), parent, "jpg", FileLoader.PRIORITY_LOW, 1);
        });
    }
}
