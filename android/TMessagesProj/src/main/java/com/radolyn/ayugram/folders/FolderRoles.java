/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

 Изменено для HQGram.

*/
package com.radolyn.ayugram.folders;

import android.content.Context;
import android.content.SharedPreferences;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import java.util.*;

/** Local role rules belong to a Telegram user, never to a reused account slot. */
public final class FolderRoles {
    private static final Map<Integer,Long> owners=new java.util.concurrent.ConcurrentHashMap<>();
    /** The dialog list asks for every chat in every folder, so answers must not go through preferences. */
    private static final Map<Integer,Roles> cache=new java.util.concurrent.ConcurrentHashMap<>();
    private static final class Roles {
        final long owner;
        final Set<Integer> admin;
        Roles(long owner,Set<Integer> admin) { this.owner=owner;this.admin=admin; }
    }
    private FolderRoles() {}
    private static Set<Integer> admin(int account) {
        long owner=UserConfig.getInstance(account).getClientUserId();
        if (owner==0) return Collections.emptySet();
        Roles known=cache.get(account);
        return known!=null && known.owner==owner?known.admin:load(account,owner);
    }
    private static synchronized Set<Integer> load(int account,long owner) {
        Set<Integer> ids=new HashSet<>();
        for (var entry:preferences(account).getAll().entrySet()) {
            if (!entry.getKey().startsWith("role_") || !Integer.valueOf(FolderPolicy.ADMIN).equals(entry.getValue())) continue;
            try { ids.add(Integer.parseInt(entry.getKey().substring(5))); } catch (NumberFormatException ignored) {}
        }
        cache.put(account,new Roles(owner,ids));
        return ids;
    }
    private static synchronized void changed(int account) { cache.remove(account); }
    static SharedPreferences preferences(int account) {
        long owner=UserConfig.getInstance(account).getClientUserId();
        if (owner>0) owners.put(account,owner);
        return preferencesFor(owner);
    }
    private static SharedPreferences preferencesFor(long owner) {
        return ApplicationLoader.applicationContext.getSharedPreferences(FolderPolicy.storageName(owner),Context.MODE_PRIVATE);
    }
    public static int getMode(int account,int filter) {
        return filter>1 && admin(account).contains(filter)?FolderPolicy.ADMIN:FolderPolicy.NONE;
    }
    public static boolean hasAny(int account) {
        return !admin(account).isEmpty();
    }
    public static boolean allows(int account,int filter,TLRPC.Chat chat) {
        return chat!=null && FolderPolicy.role(getMode(account,filter),chat.creator,ChatObject.hasAdminRights(chat));
    }
    public static void setMode(int account,int filter,int flags,int requested) {
        int mode=FolderPolicy.effective(flags,requested);
        if (filter<=1 || mode==getMode(account,filter)) return;
        SharedPreferences.Editor editor=preferences(account).edit();
        if (mode==FolderPolicy.NONE) editor.remove("role_"+filter);
        else editor.putInt("role_"+filter,mode);
        editor.apply();
        changed(account);
        MessagesController.getInstance(account).sortDialogs(null);
        FolderCounters.scheduleRecount(account);
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.dialogFiltersUpdated);
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.dialogsNeedReload);
    }
    public static void forget(int account,int filter) {
        if (getMode(account,filter)==FolderPolicy.NONE) return;
        preferences(account).edit().remove("role_"+filter).apply();
        changed(account);
        FolderCounters.scheduleRecount(account);
    }
    public static void onFiltersChanged(int account) {
        MessagesController mc=MessagesController.getInstance(account);
        if (!mc.dialogFiltersLoaded) return;
        SharedPreferences.Editor editor=null;
        for (String key:preferences(account).getAll().keySet()) {
            if (!key.startsWith("role_")) continue;
            int id;
            try { id=Integer.parseInt(key.substring(5)); } catch (NumberFormatException invalid) { continue; }
            var filter=mc.dialogFiltersById.get(id);
            if (filter==null || filter.isChatlist() || !FolderPolicy.supports(filter.flags)) {
                if (editor==null) editor=preferences(account).edit();
                editor.remove(key);
            }
        }
        if (editor!=null) { editor.apply();changed(account); }
        FolderCounters.scheduleRecount(account);
    }
    public static void clear(int account) {
        changed(account);
        Long remembered=owners.remove(account);
        long current=UserConfig.getInstance(account).getClientUserId();
        long owner=current>0?current:remembered==null?0:remembered;
        if (owner>0) preferencesFor(owner).edit().clear().apply();
        FolderCounters.clear(account);
    }
}
