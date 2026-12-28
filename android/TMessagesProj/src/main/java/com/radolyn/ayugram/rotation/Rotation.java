package com.radolyn.ayugram.rotation;

import android.app.*;
import android.content.*;
import android.widget.Toast;
import com.google.gson.Gson;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tgnet.tl.TL_account;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class Rotation extends BroadcastReceiver {
    static final class State {
        ArrayList<String> values = new ArrayList<>();
        boolean random,active,restore;
        int interval = 2, position = -1;
        long due,backoff,blocked;
        String original,last,pending;
        transient int notice;
        long delay() { return Math.max(backoff,RotationPolicy.interval(interval)); }
    }

    private static final Gson gson = new Gson();
    private static final Map<String,State> states = new HashMap<>();
    private static final Set<String> busy = new HashSet<>();
    private static final Set<RotationSettings> pages = Collections.newSetFromMap(new WeakHashMap<>());
    static void watch(RotationSettings page,boolean visible) {
        if (visible) pages.add(page); else pages.remove(page);
    }

    private static Context context() { return ApplicationLoader.applicationContext; }
    private static long now() { return System.currentTimeMillis()/1000; }
    private static String key(long owner,boolean emoji) { return owner+(emoji ? "_status" : "_bio"); }
    private static SharedPreferences prefs() { return context().getSharedPreferences("hq_rotation",0); }
    static State state(long owner,boolean emoji) {
        return states.computeIfAbsent(key(owner,emoji),k -> {
            try {
                State data = gson.fromJson(prefs().getString(k,"{}"),State.class);
                if (data != null && data.values != null) return data;
            } catch (RuntimeException ignored) {}
            return new State();
        });
    }

    private static PendingIntent alarm(int a,long owner,boolean emoji) {
        Intent intent = new Intent(context(),Rotation.class).setAction(key(owner,emoji))
            .putExtra("account",a).putExtra("owner",owner).putExtra("emoji",emoji);
        return PendingIntent.getBroadcast(context(),0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void save(int a,long owner,boolean emoji) {
        State s = state(owner,emoji);
        prefs().edit().putString(key(owner,emoji),gson.toJson(s)).apply();
        AlarmManager alarms = (AlarmManager)context().getSystemService(Context.ALARM_SERVICE);
        if (!s.active) alarms.cancel(alarm(a,owner,emoji));
        else alarms.set(AlarmManager.RTC,s.due*1000,alarm(a,owner,emoji));
        for (var page : new ArrayList<>(pages)) page.refresh();
    }

    static void reschedule(int a,long owner,boolean emoji) {
        State s = state(owner,emoji);
        if (s.active) s.due = Math.max(s.blocked,now()+s.delay());
        save(a,owner,emoji);
    }

    public static void resume(int a,long owner) {
        AndroidUtilities.runOnUIThread(() -> {
            if (owner == 0 || UserConfig.getInstance(a).getClientUserId()!=owner) return;
            for (boolean emoji : new boolean[]{false,true}) {
                State s = state(owner,emoji);
                if (s.active && !busy.contains(key(owner,emoji))) {
                    s.due = s.restore ? Math.max(s.blocked,now()+30) : RotationPolicy.resume(now(),s.due,s.delay());
                    save(a,owner,emoji);
                }
            }
        },1500);
    }

    public static void logout(int a,long owner) {
        if (owner == 0) return;
        AndroidUtilities.runOnUIThread(() -> {
            for (boolean emoji : new boolean[]{false,true}) {
                State s = state(owner,emoji);
                s.active = s.restore = false;
                s.last = s.original = s.pending = null;
                save(a,owner,emoji);
                states.remove(key(owner,emoji));
                busy.remove(key(owner,emoji));
            }
        });
    }

    @Override public void onReceive(Context context,Intent intent) {
        ApplicationLoader.postInitApplication();
        int a = intent.getIntExtra("account",-1);
        long owner = intent.getLongExtra("owner",0);
        boolean emoji = intent.getBooleanExtra("emoji",false);
        if (a < 0 || a >= UserConfig.MAX_ACCOUNT_COUNT || owner == 0 || UserConfig.getInstance(a).getClientUserId()!=owner) return;
        State s = state(owner,emoji);
        if (!s.active) return;
        if (s.due > now()) { save(a,owner,emoji); return; }
        PendingResult result = goAsync();
        new Run(a,owner,emoji).begin(result);
    }

    static String status(TLRPC.EmojiStatus status) {
        if (status instanceof TLRPC.TL_emojiStatusCollectible gift) return "g"+gift.collectible_id+"/"+DialogObject.getEmojiStatusUntil(status);
        if (status instanceof TLRPC.TL_emojiStatus doc) return "e"+doc.document_id+"/"+DialogObject.getEmojiStatusUntil(status);
        return "";
    }

    public static void manual(int a,boolean emoji) {
        long owner = UserConfig.getInstance(a).getClientUserId();
        if (owner == 0) return;
        AndroidUtilities.runOnUIThread(() -> {
            State s = state(owner,emoji);
            if (s.active) {
                new Run(a,owner,emoji).stop(R.string.HqRotateStop);
                states.remove(key(owner,emoji));
                state(owner,emoji).notice = R.string.HqRotateStop;
            }
        });
    }

    static void toggle(int a,long owner,boolean emoji,String confirmed) {
        if (UserConfig.getInstance(a).getClientUserId()!=owner) return;
        State s = state(owner,emoji);
        if (!s.active && s.values.isEmpty()) { toast(R.string.HqRotateNeed); return; }
        if (s.active) {
            s.restore = true;
            if (s.blocked > now()) { s.due = s.blocked; save(a,owner,emoji); return; }
        }
        else {
            s.active = true;
            s.last = s.original = s.pending = null;
            s.notice = 0;
            s.position = -1;
            s.backoff = s.blocked = 0;
        }
        if (busy.contains(key(owner,emoji))) { save(a,owner,emoji); return; }
        Run run = new Run(a,owner,emoji);
        run.confirmed = confirmed;
        run.begin(null);
    }

    private static void toast(int id) { Toast.makeText(context(),getString(id),Toast.LENGTH_LONG).show(); }

    private static final class Run {
        final int a;
        final long owner;
        final boolean emoji;
        final String key;
        final State s;
        String confirmed;
        PendingResult result;

        Run(int a,long owner,boolean emoji) {
            this.a=a;
            this.owner=owner;
            this.emoji=emoji;
            key=key(owner,emoji);
            s=state(owner,emoji);
        }
        void finish() {
            if (result != null) { result.finish(); result = null; }
        }
        boolean valid() { return s.active && states.get(key)==s && owner==UserConfig.getInstance(a).getClientUserId(); }
        void begin(PendingResult pending) {
            result = pending;
            if (!valid() || !busy.add(key)) { finish(); return; }
            if (result != null) AndroidUtilities.runOnUIThread(this::finish,8000);
            reschedule(a,owner,emoji);
            TLRPC.TL_users_getFullUser read = new TLRPC.TL_users_getFullUser();
            read.id = new TLRPC.TL_inputUserSelf();
            request(read,data -> {
                if (!(data instanceof TLRPC.TL_users_userFull full) || full.full_user == null) { stop(R.string.HqRotateError); return; }
                TLRPC.User me = null;
                for (var user : full.users) if (user.id == owner) me=user;
                if (me == null || emoji && !me.premium) { stop(R.string.HqRotateError); return; }
                String current = emoji ? status(me.emoji_status) : Objects.toString(full.full_user.about,"");
                apply(current);
            });
        }
        void request(TLObject req,java.util.function.Consumer<TLObject> ok) {
            ConnectionsManager.getInstance(a).sendRequest(req,(response,error) -> AndroidUtilities.runOnUIThread(() -> {
                if (!valid()) { finish(); return; }
                if (error == null && response != null && !(response instanceof TLRPC.TL_boolFalse)) ok.accept(response);
                else if (error != null && error.text != null && error.text.matches("FLOOD_WAIT_[0-9]{1,9}")) {
                    long wait = Long.parseLong(error.text.substring(11));
                    s.backoff = RotationPolicy.backoff(s.delay(),wait);
                    s.blocked = now()+wait;
                    s.notice = R.string.HqRotateWait;
                    later(wait);
                } else if (error != null && RotationPolicy.temporary(error.code)) later(60);
                else stop(R.string.HqRotateError);
            }),ConnectionsManager.RequestFlagDoNotWaitFloodWait|ConnectionsManager.RequestFlagFailOnServerErrors);
        }
        /** Keeps the previous value for a later attempt, sooner when it only has to be returned. */
        void later(long wait) {
            busy.remove(key);
            s.due = Math.max(s.blocked,now()+(s.restore ? wait : s.delay()));
            save(a,owner,emoji);
            finish();
        }
        void stop(int reason) {
            busy.remove(key);
            s.active = s.restore = false;
            s.original = s.last = s.pending = null;
            s.notice = reason;
            if (reason != 0) toast(reason);
            save(a,owner,emoji);
            finish();
        }
        void apply(String current) {
            if (s.last == null) {
                if (s.restore) { stop(0); return; }
                if (emoji && current.startsWith("g") && !current.equals(confirmed)) { stop(R.string.HqRotateGift); return; }
                s.last = s.original = current;
            } else if (RotationPolicy.manual(s.last,current,s.pending)) { stop(R.string.HqRotateStop); return; }
            boolean restoring = s.restore;
            if (s.values.isEmpty() && !restoring) { stop(R.string.HqRotateError); return; }
            int index = restoring ? -1 : RotationPolicy.next(s.position,s.values.size(),s.random,Utilities.random.nextInt(Integer.MAX_VALUE));
            String value = restoring ? s.original : s.values.get(index);
            TLObject write;
            if (emoji) {
                TL_account.updateEmojiStatus update = new TL_account.updateEmojiStatus();
                update.emoji_status = input(value);
                write = update;
            } else {
                if (value.codePointCount(0,value.length()) > MessagesController.getInstance(a).getAboutLimit()) { stop(R.string.HqRotateError); return; }
                TL_account.updateProfile update = new TL_account.updateProfile();
                update.flags = 4;
                update.about = value;
                write = update;
            }
            s.pending = value;
            save(a,owner,emoji);
            request(write,data -> {
                s.last = value;
                s.pending = null;
                s.position = index;
                s.notice = 0;
                var me = UserConfig.getInstance(a).getCurrentUser();
                if (me != null) {
                    if (emoji && !value.startsWith("g")) {
                        me.emoji_status = input(value);
                        UserConfig.getInstance(a).saveConfig(true);
                        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.userEmojiStatusUpdated,me);
                    } else if (!emoji) {
                        var full = MessagesController.getInstance(a).getUserFull(owner);
                        if (full != null) {
                            full.about = value;
                            NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.userInfoDidLoad,owner,full);
                        }
                    }
                    MessagesController.getInstance(a).loadFullUser(me,0,true);
                }
                if (restoring) { stop(0); return; }
                busy.remove(key);
                reschedule(a,owner,emoji);
                finish();
                if (s.restore) new Run(a,owner,emoji).begin(null);
            });
        }
        TLRPC.EmojiStatus input(String value) {
            if (value.isEmpty()) return new TLRPC.TL_emojiStatusEmpty();
            int slash = value.indexOf('/');
            long id = Long.parseLong(value.substring(1,slash));
            int until = Integer.parseInt(value.substring(slash+1));
            if (until != 0 && until <= now()) return new TLRPC.TL_emojiStatusEmpty();
            if (value.startsWith("g")) {
                var gift = new TLRPC.TL_inputEmojiStatusCollectible();
                gift.collectible_id = id;
                if (until != 0) { gift.flags = 1; gift.until = until; }
                return gift;
            }
            var doc = new TLRPC.TL_emojiStatus();
            doc.document_id = id;
            if (until != 0) { doc.flags = 1; doc.until = until; }
            return doc;
        }
    }
}