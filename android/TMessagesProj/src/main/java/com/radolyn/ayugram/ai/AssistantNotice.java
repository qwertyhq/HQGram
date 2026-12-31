package com.radolyn.ayugram.ai;

import android.app.*;
import android.content.*;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import com.radolyn.ayugram.notifications.AyuNotificationIcons;
import java.util.function.Function;
import java.util.regex.*;
import org.telegram.messenger.*;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.ActionBar.BaseFragment;
import static org.telegram.messenger.LocaleController.getString;

/** Tells the owner who has left about the answer, a question to them or a stop. One notification for a conversation. UI thread. */
public final class AssistantNotice {
    private static final String ACTION="com.radolyn.ayugram.ai.CHAT.",TAG="assistant-chat",CHANNEL="hq_assistant";
    private static final int LENGTH=200,ENOUGH=2000;
    private static String pending;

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
        try {
            Context c=ApplicationLoader.applicationContext;
            NotificationManager manager=c.getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT>=26) manager.createNotificationChannel(
                new NotificationChannel(CHANNEL,getString(R.string.HqAiTitle),NotificationManager.IMPORTANCE_HIGH));
            Conversation chat=s.chat;
            boolean[] hidden={SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter || AndroidUtilities.needShowPasscode(false)};
            String text=hidden[0]?"":text(body,label->{
                Long dialog=chat.chats.get(label);
                String name=dialog==null?"":s.tools.title(dialog);
                if (dialog!=null && name.isEmpty()) hidden[0]=true;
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
                if (shown.getTag()==null || !shown.getTag().startsWith(TAG) || n.extras.getCharSequence(Notification.EXTRA_TEXT)==null) continue;
                manager.notify(shown.getTag(),shown.getId(),
                    note(c,n.extras.getCharSequence(Notification.EXTRA_TITLE),n.contentIntent).setSilent(true).build());
            }
        } catch (RuntimeException unavailable) { }
    }

    static void clear(Conversation c) { clear(c.id()); }
    private static void clear(String id) {
        try { ApplicationLoader.applicationContext.getSystemService(NotificationManager.class).cancel(TAG+id,0); }
        catch (RuntimeException unavailable) { }
    }

    /** From a tap on the notification. The account is already switched and the passcode is entered. */
    public static boolean open(String action) {
        if (action==null || !action.startsWith(ACTION)) return false;
        pending=action.substring(ACTION.length());
        AndroidUtilities.runOnUIThread(AssistantNotice::deliver,350);
        return true;
    }

    /** Also called when the app comes to the front: the window may be not ready for the first time. */
    public static void deliver() {
        BaseFragment host=pending==null?null:LaunchActivity.getLastFragment();
        if (host==null || SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter || !Assistant.enabled()) return;
        String id=pending;
        pending=null;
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
