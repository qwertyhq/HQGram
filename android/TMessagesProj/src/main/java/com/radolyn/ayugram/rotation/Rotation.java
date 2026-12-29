package com.radolyn.ayugram.rotation;

import android.app.*;
import android.content.*;
import android.widget.Toast;
import com.google.gson.Gson;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tgnet.tl.TL_account;
import java.util.*;
import java.time.ZoneId;
import com.radolyn.ayugram.rotation.RotationSchedule.Entry;
import static org.telegram.messenger.LocaleController.getString;

public final class Rotation extends BroadcastReceiver {
    static final class State {
        // Read the original Gson layout once, including its interval index.
        ArrayList<String> values;
        int interval = 2;
        ArrayList<Entry> entries = new ArrayList<>();
        boolean random, active, restore, scheduled, reapply, displayingEntry;
        int position = -1;
        long due, backoff, blocked, written;
        String original, last, pending, confirmed;
        transient int notice, revision;
        transient long elapsedWrite;

        static State decode(String json) {
            State s = new Gson().fromJson(json, State.class);
            if (s.values != null) {
                for (String value : s.values) s.entries.add(new Entry(value, RotationPolicy.interval(s.interval)));
                s.displayingEntry = s.position >= 0;
                s.values = null;
            }
            return s;
        }

        long delay() {
            return Math.max(backoff, position >= 0 && position < entries.size()
                    ? entries.get(position).duration : RotationPolicy.interval(interval));
        }

        boolean ordinary() { return scheduled && !displayingEntry && position < 0 && pending == null; }

        boolean accept(String current) {
            if (RotationPolicy.manual(last, current, pending)) {
                if (!ordinary()) return false;
                last = original = current;
            }
            return true;
        }

        long earliest(long time, long elapsed) {
            long remaining = elapsedWrite > 0 ? 60000 - (elapsed - elapsedWrite)
                    : written == 0 ? 0 : Math.min(60000, written + 60000 - time);
            return remaining <= 0 ? blocked : Math.max(blocked, (time + remaining + 999) / 1000);
        }

        long retryAt(long time, long wait) {
            return Math.max(blocked, time + (restore || scheduled ? wait : delay()));
        }

        /** A failure of the network or the server must not keep an entry for its whole time again. */
        long recoverAt(long time) {
            return Math.max(blocked, time + (restore || scheduled ? 60 : 900));
        }

        int target(long time, ZoneId zone, int randomNumber) {
            if (restore || entries.isEmpty()) return -1;
            if (scheduled) return RotationSchedule.at(entries, time, zone).index;
            if (reapply && position >= 0) return position;
            return RotationPolicy.next(position, entries.size(), random, randomNumber);
        }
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
                return State.decode(prefs().getString(k,"{}"));
            } catch (RuntimeException ignored) {}
            return new State();
        });
    }

    static boolean running(long owner,boolean emoji) { return busy.contains(key(owner,emoji)); }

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
        else if (s.scheduled) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,s.due*1000,alarm(a,owner,emoji));
        else alarms.set(AlarmManager.RTC,s.due*1000,alarm(a,owner,emoji));
        for (var page : new ArrayList<>(pages)) page.refresh();
    }

    static void changed(int a, long owner, boolean emoji, boolean currentChanged) {
        State s = state(owner, emoji);
        if (!s.active || !s.scheduled && !currentChanged && !s.entries.isEmpty() && !busy.contains(key(owner,emoji))) {
            save(a, owner, emoji);
            return;
        }
        if (s.entries.isEmpty()) s.restore = true;
        s.reapply = true;
        s.revision++;
        if (busy.contains(key(owner, emoji))) {
            save(a,owner,emoji);
            return;
        }
        // Collect a burst of edits. The alarm is the fallback if the app closes.
        int revision = s.revision;
        s.due = Math.max(s.blocked, now()+2);
        save(a,owner,emoji);
        AndroidUtilities.runOnUIThread(() -> {
            if (s.revision == revision && states.get(key(owner,emoji)) == s)
                new Run(a,owner,emoji).begin(null);
        }, 1000);
    }

    public static void wake(boolean clockChanged) {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            long owner = UserConfig.getInstance(a).getClientUserId();
            if (owner == 0) continue;
            for (boolean emoji : new boolean[]{false,true}) {
                State s = state(owner, emoji);
                if (!s.active || busy.contains(key(owner,emoji))) continue;
                if (s.due <= now() || clockChanged && s.scheduled) new Run(a,owner,emoji).begin(null);
                else if (clockChanged) save(a,owner,emoji); // A restart drops the alarms.
            }
        }
    }

    public static void resume(int a,long owner) {
        AndroidUtilities.runOnUIThread(() -> {
            if (owner == 0 || UserConfig.getInstance(a).getClientUserId()!=owner) return;
            for (boolean emoji : new boolean[]{false,true}) {
                State s = state(owner,emoji);
                if (s.active && !busy.contains(key(owner,emoji))) {
                    if (s.scheduled || s.restore || s.due <= now()) new Run(a,owner,emoji).begin(null);
                    else save(a,owner,emoji);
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
                s.last = s.original = s.pending = s.confirmed = null;
                save(a,owner,emoji);
                states.remove(key(owner,emoji));
                busy.remove(key(owner,emoji));
            }
        });
    }

    @Override public void onReceive(Context context,Intent intent) {
        ApplicationLoader.postInitApplication();
        if (!intent.hasExtra("owner")) {
            PendingResult wait = goAsync();
            AndroidUtilities.runOnUIThread(wait::finish,RotationPolicy.RECEIVER_TIMEOUT_MS);
            wake(true);
            return;
        }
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
            if (owner == UserConfig.getInstance(a).getClientUserId() && s.active && !s.ordinary()) {
                new Run(a,owner,emoji).stop(R.string.HqRotateStop);
                states.remove(key(owner,emoji));
                state(owner,emoji).notice = R.string.HqRotateStop;
            }
        });
    }

    static void toggle(int a,long owner,boolean emoji,String confirmed) {
        if (UserConfig.getInstance(a).getClientUserId()!=owner) return;
        State s = state(owner,emoji);
        if (!s.active && s.entries.isEmpty()) { toast(R.string.HqRotateNeed); return; }
        if (s.active) {
            s.restore = true;
            s.revision++;
        }
        else {
            s.active = true;
            s.last = s.original = s.pending = s.confirmed = null;
            s.notice = 0;
            s.position = -1;
            s.displayingEntry = false;
            s.backoff = 0;
            s.confirmed = confirmed;
            s.reapply = false;
        }
        if (busy.contains(key(owner,emoji))) { save(a,owner,emoji); return; }
        Run run = new Run(a,owner,emoji);
        run.begin(null);
    }

    private static void toast(int id) { Toast.makeText(context(),getString(id),Toast.LENGTH_LONG).show(); }

    private static final class Run {
        final int a;
        final long owner;
        final boolean emoji;
        final String key;
        final State s;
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
        boolean valid() {
            return RotationPolicy.valid(s.active, states.get(key)==s, owner, UserConfig.getInstance(a).getClientUserId());
        }
        void begin(PendingResult pending) {
            result = pending;
            if (!valid()) { finish(); return; }
            if (result != null) AndroidUtilities.runOnUIThread(this::finish,RotationPolicy.RECEIVER_TIMEOUT_MS);
            // In the background tgnet sleeps after 30 seconds and leaves new requests in the queue.
            ConnectionsManager.getInstance(a).resumeNetworkMaybe();
            if (!busy.add(key)) {
                // The earlier request still waits for the network. The process may end before the answer.
                if (result != null) {
                    s.due = now()+600;
                    save(a,owner,emoji);
                }
                return;
            }
            long allowed = s.earliest(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime());
            if (allowed > now() && (s.last != null || s.blocked > now())) {
                laterAt(allowed);
                return;
            }
            // Persist a retry before leaving the process for either request.
            s.due = now()+60;
            save(a,owner,emoji);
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
                    if (!s.scheduled) s.backoff = RotationPolicy.backoff(s.delay(),wait);
                    s.blocked = now()+wait;
                    s.notice = R.string.HqRotateWait;
                    later(wait);
                } else if (error != null && RotationPolicy.temporary(error.code)) laterAt(s.recoverAt(now()));
                else stop(R.string.HqRotateError);
            }),ConnectionsManager.RequestFlagDoNotWaitFloodWait|ConnectionsManager.RequestFlagFailOnServerErrors);
        }
        /** Keeps the previous value for a later attempt, sooner when it only has to be returned. */
        void later(long wait) {
            laterAt(s.retryAt(now(),wait));
        }
        void laterAt(long time) {
            busy.remove(key);
            s.due = time;
            save(a,owner,emoji);
            finish();
        }
        void stop(int reason) {
            busy.remove(key);
            s.active = s.restore = false;
            s.original = s.last = s.pending = s.confirmed = null;
            s.notice = reason;
            if (reason != 0) toast(reason);
            save(a,owner,emoji);
            finish();
        }
        void apply(String current) {
            if (s.last == null) {
                if (s.restore) { stop(0); return; }
                if (emoji && current.startsWith("g") && !current.equals(s.confirmed)) { stop(R.string.HqRotateGift); return; }
                s.last = s.original = current;
                s.confirmed = null;
            } else if (!s.accept(current)) { stop(R.string.HqRotateStop); return; }
            if (s.entries.isEmpty()) s.restore = true;
            int index = s.target(now(), ZoneId.systemDefault(), Utilities.random.nextInt(Integer.MAX_VALUE));
            Entry entry = index < 0 ? null : s.entries.get(index);
            String value = entry == null ? s.original : entry.value;
            int revision = s.revision;
            if (!RotationPolicy.manual(value,current,null)) {
                complete(entry,value,revision);
                return;
            }
            long allowed = s.earliest(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime());
            if (allowed > now()) { laterAt(allowed); return; }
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
            s.written = System.currentTimeMillis();
            s.elapsedWrite = android.os.SystemClock.elapsedRealtime();
            s.pending = value;
            save(a,owner,emoji);
            request(write,data -> {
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
                complete(entry,value,revision);
            });
        }
        void complete(Entry entry, String value, int revision) {
            s.last = value;
            s.pending = null;
            s.position = s.entries.indexOf(entry);
            s.displayingEntry = entry != null;
            s.notice = 0;
            if (revision != s.revision) {
                busy.remove(key);
                finish();
                new Run(a,owner,emoji).begin(null);
                return;
            }
            if (s.restore) { stop(0); return; }
            s.reapply = false;
            if (!s.scheduled) { laterAt(now()+s.delay()); return; }
            RotationSchedule due = RotationSchedule.at(s.entries,now(),ZoneId.systemDefault());
            if (due.index != s.position) { laterAt(now()+1); return; }
            // Even a permanently empty or all-week schedule should notice manual changes.
            laterAt(due.change == 0 ? now()+86400 : due.change);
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