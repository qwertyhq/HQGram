package com.radolyn.ayugram.ghost;

import android.content.SharedPreferences;
import com.radolyn.ayugram.AyuConfig;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLObject;
import org.telegram.tlgen.*;
import java.util.*;

public final class StoryPrivacy {
    private static SharedPreferences prefs(long owner) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_private_stories_" + owner, 0);
    }
    private static final Map<TLObject, Long> owners = Collections.synchronizedMap(new WeakHashMap<>());
    /** Choice made in the viewer. "Hidden" covers everything in it, "visible" only the author it was made for. */
    static final class Choice {
        final boolean hidden;
        final long peer;
        Choice(boolean hidden, long peer) { this.hidden = hidden; this.peer = peer; }
        boolean applies(long author) { return hidden || author == peer; }
    }
    private static final Map<Long, Choice> override = new HashMap<>();

    public static synchronized void hide(long user) { override.put(user, new Choice(true, 0)); }
    public static synchronized void show(long user, long peer) { override.put(user, new Choice(false, peer)); }
    public static synchronized void clear(long user) { override.remove(user); }
    public static synchronized boolean hidden(int a, long peer) {
        Choice choice = override.get(UserConfig.getInstance(a).getClientUserId());
        return choice != null && choice.applies(peer) ? choice.hidden : AyuExclusions.hideStories(a, peer);
    }
    public static boolean notice(int a) {
        SharedPreferences p = prefs(UserConfig.getInstance(a).getClientUserId());
        if (p.getBoolean("notice", false)) return false;
        p.edit().putBoolean("notice", true).apply();
        return true;
    }
    public static void remember(int a, long peer, int id) {
        long user = UserConfig.getInstance(a).getClientUserId();
        if (user == 0 || peer == 0 || user == peer || id <= 0) return;
        SharedPreferences p = prefs(user);
        String key = peer + ":" + id;
        if (p.contains(key)) return;
        // A readStories receipt is cumulative. Once there is a gap use individual views only.
        p.edit().putBoolean(key, true).putBoolean("gap" + peer, true).commit();
    }
    public static boolean gap(int a, long peer) {
        return prefs(UserConfig.getInstance(a).getClientUserId()).getBoolean("gap" + peer, false);
    }
    public static void capture(int a, TLObject request) {
        if (!(request instanceof TLMethod_stories_readStories || request instanceof TLMethod_stories_incrementStoryViews)) return;
        long user = UserConfig.getInstance(a).getClientUserId();
        owners.put(request, user);
        if (request instanceof TLMethod_stories_readStories read) {
            long peer = DialogObject.getPeerDialogId(read.peer);
            if (hidden(a, peer)) remember(a, peer, read.max_id);
        } else if (request instanceof TLMethod_stories_incrementStoryViews views) {
            long peer = DialogObject.getPeerDialogId(views.peer);
            if (hidden(a, peer)) for (int id : views.id) remember(a, peer, id);
        }
    }
    static boolean block(int a, TLObject request) {
        Long captured = owners.get(request);
        long owner = UserConfig.getInstance(a).getClientUserId();
        if (owner == 0 || captured != null && captured != owner) return true;
        if (request instanceof TLMethod_stories_readStories read) {
            long peer = DialogObject.getPeerDialogId(read.peer);
            return peer == 0 || hidden(a, peer) || gap(a, peer);
        }
        TLMethod_stories_incrementStoryViews views = (TLMethod_stories_incrementStoryViews)request;
        long peer = DialogObject.getPeerDialogId(views.peer);
        if (peer == 0 || hidden(a, peer)) return true;
        SharedPreferences p = prefs(owner);
        filter(views.id, id -> p.contains(peer + ":" + id));
        return views.id.isEmpty();
    }
    static void filter(List<Integer> ids, java.util.function.IntPredicate hidden) {
        for (int i = ids.size() - 1; i >= 0; i--) if (hidden.test(ids.get(i))) ids.remove(i);
    }
}
