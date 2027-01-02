package com.radolyn.ayugram.ai;

import android.app.*;
import android.content.*;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import com.radolyn.ayugram.notifications.AyuNotificationIcons;
import java.util.function.Function;
import java.util.regex.*;
import org.telegram.messenger.*;
import org.telegram.messenger.simbinding.SimBindController;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.ActionBar.BaseFragment;
import static org.telegram.messenger.LocaleController.getString;

/** Tells the owner who has left about the answer, a question to them or a stop. One notification for a conversation. UI thread. */
public final class AssistantNotice {
    private static final String ACTION="com.radolyn.ayugram.ai.CHAT.",TAG="assistant-chat",CHANNEL="hq_assistant";
    private static final int LENGTH=200,ENOUGH=2000;
    private static String pending;
    private static int pendingSlot;
    static final String SLOT="hq.assistant.slot",DIGEST="assistant-digest",SUCCESS="hq.assistant.success";

    static boolean locked() {
        return AndroidUtilities.needShowPasscode() || SharedConfig.isWaitingForPasscodeEnter;
    }

    static boolean previews(int slot,java.util.Collection<Long> dialogs) {
        SharedPreferences settings=MessagesController.getNotificationsSettings(slot);
        return previews(dialogs,key->settings.getBoolean(key,true),id->{
            var chat=MessagesController.getInstance(slot).getChat(-id);
            if (chat==null) return null;
            return ChatObject.isChannel(chat) && !chat.megagroup;
        });
    }

    // An answer may combine several sources. Every source must allow a preview.
    static boolean previews(java.util.Collection<Long> dialogs,java.util.function.Predicate<String> enabled,Function<Long,Boolean> channel) {
        if (dialogs.isEmpty()) return enabled.test("EnablePreviewAll");
        for (long id:dialogs) {
            if (!enabled.test("content_preview_"+id)) return false;
            Boolean broadcast=id<0?channel.apply(id):Boolean.FALSE;
            if (broadcast==null || !enabled.test(id>0?"EnablePreviewAll":broadcast?"EnablePreviewChannel":"EnablePreviewGroup")) return false;
        }
        return true;
    }

    /** An answer may quote a chat which was closed while the model was writing, then only the title is shown. */
    static void ready(ChatSession s) {
        Conversation chat=s.chat;
        String answer=s.turn().answer;
        s.audit(()->s.chat==chat && s.valid(),allowed->{
            if (!s.closed && s.chat==chat && !s.visible()) show(s,R.string.HqAiNoticeReady,allowed?answer:"");
        });
    }
    static void decision(ChatSession s) { show(s,R.string.HqAiNoticeDecision,""); }
    static void stopped(ChatSession s,int reason) { show(s,R.string.HqAiNoticeStopped,AiSettings.destination(getString(reason))); }

    private static final Pattern LABEL=Pattern.compile("\\{\\{(c[0-9]+)\\}\\}"),
        // Own numbers of messages. A link [text](address) keeps its text.
        NUMBERS=Pattern.compile("[ \\t]*\\[[0-9]+(?:\\s*[,;–-]\\s*[0-9]+)*\\](?!\\()"),
        LINK=Pattern.compile("!?\\[([^\\]\\n]*)\\]\\([^)\\s]*\\)"),
        LINES=Pattern.compile("(?m)^[ \\t]*+(?:(?=[ :|]*+(?:-{1,2}[ :|]++)*+-{3})[ :|-]++$|(?:[*_-][ \\t]*+){3,}+$|#{1,6}\\s+|>\\s?|[-*+]\\s+(?:\\[[ xX]\\]\\s+)?|```.*$)"),
        MARKS=Pattern.compile("\\*\\*|__|~~|\\|\\||`|(?<![\\p{L}\\p{N}*])\\*(?=\\S)|(?<=\\S)\\*(?![\\p{L}\\p{N}*])");

    /** The beginning of an answer without its markup. */
    static String text(String answer,Function<String,String> names) {
        if (answer.length()>ENOUGH) {
            int end=answer.lastIndexOf(' ',ENOUGH);
            answer=answer.substring(0,end>ENOUGH/2?end:ENOUGH);
        }
        Matcher m=LABEL.matcher(answer);
        StringBuffer named=new StringBuffer();
        while (m.find()) {
            String name=names.apply(m.group(1));
            m.appendReplacement(named,Matcher.quoteReplacement(name==null?"":name));
        }
        m.appendTail(named);
        String clean=NUMBERS.matcher(named).replaceAll("");
        clean=LINK.matcher(clean).replaceAll("$1");
        clean=LINES.matcher(clean).replaceAll("");
        clean=MARKS.matcher(clean).replaceAll("");
        clean=clean.replaceAll("[ \\t]*\\|[ \\t]*"," ").replaceAll("\\s+"," ").trim();
        if (clean.codePointCount(0,clean.length())<=LENGTH) return clean;
        clean=clean.substring(0,clean.offsetByCodePoints(0,LENGTH-1));
        int space=clean.lastIndexOf(' ');
        return (space>LENGTH/2?clean.substring(0,space):clean).trim()+"…";
    }

    private static void show(ChatSession s,int title,String body) {
        if (SimBindController.isFrozen(s.tools.account)) return;
        try {
            Context c=ApplicationLoader.applicationContext;
            NotificationManager manager=c.getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT>=26) manager.createNotificationChannel(
                new NotificationChannel(CHANNEL,getString(R.string.HqAiTitle),NotificationManager.IMPORTANCE_HIGH));
            Conversation chat=s.chat;
            boolean[] hidden={locked() || !body.isEmpty() && !s.previewsAllowed()};
            String text=hidden[0]?"":text(body,label->{
                Long dialog=chat.chats.get(label);
                String name=dialog==null?"":s.tools.title(dialog);
                if (dialog!=null && (name.isEmpty() || !previews(s.tools.account,java.util.Collections.singleton(dialog)))) hidden[0]=true;
                return name;
            });
            if (hidden[0]) text="";
            int request=chat.id().hashCode();
            Intent open=new Intent(c,LaunchActivity.class).setAction(ACTION+chat.id()).putExtra("currentAccount",s.tools.account)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            NotificationCompat.Builder note=note(c,getString(title),
                PendingIntent.getActivity(c,request,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT))
                .setDefaults(NotificationCompat.DEFAULT_ALL);
            if (!text.isEmpty()) note.setContentText(text).setStyle(new NotificationCompat.BigTextStyle().bigText(text));
            note.getExtras().putInt(SLOT,s.tools.account);
            manager.notify(TAG+chat.id(),0,note.build());
        } catch (RuntimeException denied) { /* The conversation keeps everything. */ }
    }

    /** It goes away when its conversation opens, not by the tap itself: another one may be at work then. */
    private static NotificationCompat.Builder note(Context c,CharSequence title,PendingIntent open) {
        return new NotificationCompat.Builder(c,CHANNEL)
            .setSmallIcon(AyuNotificationIcons.smallIcon()).setContentTitle(title)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(new NotificationCompat.Builder(c,CHANNEL).setSmallIcon(AyuNotificationIcons.smallIcon())
                .setContentTitle(title).build())
            .setContentIntent(open);
    }

    /** The app asks for its passcode from now on, so the shade must not show answers any more. */
    public static void lock() {
        try {
            Context c=ApplicationLoader.applicationContext;
            NotificationManager manager=c.getSystemService(NotificationManager.class);
            for (android.service.notification.StatusBarNotification shown:manager.getActiveNotifications()) {
                Notification n=shown.getNotification();
                if (DIGEST.equals(shown.getTag())) {
                    boolean success=n.extras.getBoolean(SUCCESS,true);
                    String channel=Build.VERSION.SDK_INT>=26?n.getChannelId():NotificationsController.OTHER_NOTIFICATIONS_CHANNEL;
                    NotificationCompat.Builder hidden=new NotificationCompat.Builder(c,channel)
                        .setSmallIcon(AyuNotificationIcons.smallIcon()).setAutoCancel(true).setSilent(true)
                        .setVisibility(NotificationCompat.VISIBILITY_SECRET).setContentIntent(n.contentIntent)
                        .setContentTitle(getString(success?R.string.HqAiDigestReady:R.string.HqAiDigestFailed));
                    hidden.getExtras().putBoolean(SUCCESS,success);
                    hidden.getExtras().putInt(SLOT,n.extras.getInt(SLOT,-1));
                    manager.notify(DIGEST,shown.getId(),hidden.build());
                    continue;
                }
                if (shown.getTag()==null || !shown.getTag().startsWith(TAG) || n.extras.getCharSequence(Notification.EXTRA_TEXT)==null) continue;
                NotificationCompat.Builder hidden=note(c,n.extras.getCharSequence(Notification.EXTRA_TITLE),n.contentIntent).setSilent(true);
                hidden.getExtras().putInt(SLOT,n.extras.getInt(SLOT,-1));
                manager.notify(shown.getTag(),shown.getId(),hidden.build());
            }
        } catch (RuntimeException unavailable) { }
    }

    static void clear(Conversation c) { clear(c.id()); }

    public static void freeze(int slot) {
        if (pendingSlot==slot) pending=null;
        DigestManager.freeze(slot);
        try {
            NotificationManager manager=ApplicationLoader.applicationContext.getSystemService(NotificationManager.class);
            for (android.service.notification.StatusBarNotification shown:manager.getActiveNotifications()) {
                String tag=shown.getTag();
                if (tag==null || !tag.startsWith(TAG) && !DIGEST.equals(tag)) continue;
                int owner=shown.getNotification().extras.getInt(SLOT,-1);
                if (owner==slot || owner<0 && legacy(slot,tag,shown.getId())) manager.cancel(tag,shown.getId());
            }
        } catch (RuntimeException unavailable) { }
    }

    // Notifications posted before the update have no slot in their extras.
    private static boolean legacy(int slot,String tag,int id) {
        long owner=UserConfig.getInstance(slot).getClientUserId();
        String saved=AiSettings.account.get("chat_"+owner);
        boolean chat=tag.startsWith(TAG);
        if (!chat) for (Digest d:DigestManager.list(slot)) if (d.id.hashCode()==id) return true;
        for (Conversation c:Conversation.load(saved)) {
            if (chat?tag.equals(TAG+c.id()):c.digest!=null && c.digest.hashCode()==id) return true;
        }
        return false;
    }

    private static void clear(String id) {
        try { ApplicationLoader.applicationContext.getSystemService(NotificationManager.class).cancel(TAG+id,0); }
        catch (RuntimeException unavailable) { }
    }

    /** From a tap on the notification. The account is already switched and the passcode is entered. */
    public static boolean open(String action) {
        if (action==null || !action.startsWith(ACTION)) return false;
        pendingSlot=UserConfig.selectedAccount;
        if (SimBindController.isFrozen(pendingSlot)) { pending=null; return true; }
        pending=action.substring(ACTION.length());
        AndroidUtilities.runOnUIThread(AssistantNotice::deliver,350);
        return true;
    }

    /** Also called when the app comes to the front: the window may be not ready for the first time. */
    public static void deliver() {
        BaseFragment host=pending==null?null:LaunchActivity.getLastFragment();
        if (pending!=null && SimBindController.isFrozen(pendingSlot)) { pending=null; return; }
        if (host==null || SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter || !Assistant.enabled()) return;
        String id=pending;
        pending=null;
        if (host.getCurrentAccount()!=pendingSlot) return;
        ChatSession s=ChatSession.get(host.getCurrentAccount());
        Conversation asked=null;
        for (Conversation c:s.history) if (id.equals(c.id())) asked=c;
        // The conversation was deleted.
        if (asked==null) { clear(id); return; }
        if (asked!=s.chat) {
            // Another conversation of the same account may be at work, a tap on an old notification must not stop it.
            if (s.busy()) {
                android.widget.Toast.makeText(ApplicationLoader.applicationContext,getString(R.string.HqAiDigestBusy),android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            s.select(asked);
        }
        if (host instanceof AssistantChat) clear(s.chat);
        else AssistantChat.open(host,0);
    }
}
