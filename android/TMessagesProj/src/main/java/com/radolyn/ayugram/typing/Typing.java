package com.radolyn.ayugram.typing;

import android.os.SystemClock;
import android.widget.Toast;
import com.radolyn.ayugram.lock.ChatLocks;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tlgen.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.ChatActivity;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class Typing implements Runnable {
    private static final TypingClock clock = new TypingClock();
    private static final List<Typing> active = new ArrayList<>();
    private static final Set<ChatActivity> views = Collections.newSetFromMap(new WeakHashMap<>());
    private static final int[] labels = {R.string.HqTypeText,R.string.HqTypeVoice,R.string.HqTypeRound,R.string.HqTypeSticker};
    private final int account,mode;
    private final long owner,peer,topic,until;
    private int token;

    private static final Map<TLMethod_messages_setTyping, Typing> explicitRequests =
        Collections.synchronizedMap(new WeakHashMap<>());

    private Typing(ChatActivity chat,long thread,int action,int duration) {
        account = chat.getCurrentAccount();
        owner = UserConfig.getInstance(account).getClientUserId();
        peer = chat.getDialogId();
        topic = thread;
        mode = action;
        until = TypingClock.end(SystemClock.elapsedRealtime(),duration);
    }

    public static boolean explicit(int a,TLObject req) {
        if (!(req instanceof TLMethod_messages_setTyping)) return false;
        Typing source = explicitRequests.get(req);
        return source != null && source.account == a &&
            source.owner == UserConfig.getInstance(a).getClientUserId() && source.live;
    }
    private volatile boolean live;

    private static Typing find(int a,long id) {
        for (Typing t : active) if (t.account == a && t.peer == id) return t;
        return null;
    }

    public static boolean running(int a,long id) { return find(a,id) != null; }

    public static String subtitle(ChatActivity chat) {
        views.add(chat);
        Typing t = find(chat.getCurrentAccount(),chat.getDialogId());
        return t == null ? null : "● "+getString(labels[t.mode]);
    }

    private void refresh() {
        for (ChatActivity chat : new ArrayList<>(views)) if (!chat.isFinished && chat.getCurrentAccount() == account &&
            chat.getDialogId() == peer && chat.getAvatarContainer() != null) chat.getAvatarContainer().updateSubtitle();
    }

    private static boolean available(int a,long id) {
        long user = UserConfig.getInstance(a).getClientUserId();
        MessagesController controller = MessagesController.getInstance(a);
        if (user == 0 || id == 0 || id == user || DialogObject.isEncryptedDialog(id) ||
                controller.blockePeers.indexOfKey(id) >= 0) return false;
        if (id > 0) {
            var other = controller.getUser(id);
            return other != null && !other.deleted && !other.bot;
        }
        var chat = controller.getChat(-id);
        var full = controller.getChatFull(-id);
        return chat != null && !ChatObject.isNotInChat(chat) && ChatObject.canSendMessages(chat) &&
            (!ChatObject.isChannel(chat) || chat.megagroup) &&
            (chat.admin_rights == null || !chat.admin_rights.anonymous) &&
            (full == null || full.default_send_as == null || full.default_send_as.user_id == user);
    }

    /** Telegram itself sends nothing to somebody who left more than half a minute ago. */
    private boolean away() {
        var controller = MessagesController.getInstance(account);
        var user = peer > 0 ? controller.getUser(peer) : null;
        return user != null && user.status != null && user.status.expires != -100 && !controller.onlinePrivacy.containsKey(peer) &&
            user.status.expires <= ConnectionsManager.getInstance(account).getCurrentTime()-30;
    }

    @Override public void run() {
        long now = SystemClock.elapsedRealtime();
        if (!live || until <= now || owner != UserConfig.getInstance(account).getClientUserId() || !available(account,peer)) {
            stop();
            return;
        }
        if (token == 0 && !away() && clock.allow(owner,peer,now)) {
            TLMethod_messages_setTyping req = new TLMethod_messages_setTyping();
            req.peer = MessagesController.getInstance(account).getInputPeer(peer);
            if (req.peer == null || req.peer instanceof TLGen_InputPeer_inputPeerEmpty) { stop(); return; }
            if (topic != 0) { req.flags = 1; req.top_msg_id = (int)topic; }
            req.action = switch (mode) {
                case 1 -> new TLGen_SendMessageAction_sendMessageRecordAudioAction();
                case 2 -> new TLGen_SendMessageAction_sendMessageRecordRoundAction();
                case 3 -> new TLGen_SendMessageAction_sendMessageChooseStickerAction();
                default -> new TLGen_SendMessageAction_sendMessageTypingAction();
            };
            explicitRequests.put(req,this);
            token = ConnectionsManager.getInstance(account).sendRequest(req,(response,error) ->
                AndroidUtilities.runOnUIThread(() -> {
                    token = 0;
                    if (error != null && error.code > 0 && error.code < 500) stop();
                }),ConnectionsManager.RequestFlagDoNotWaitFloodWait | ConnectionsManager.RequestFlagFailOnServerErrors);
        }
        AndroidUtilities.runOnUIThread(this,Math.min(5000,until-now));
    }

    private void stop() {
        live = false;
        if (!active.remove(this)) return;
        AndroidUtilities.cancelRunOnUIThread(this);
        if (token != 0) ConnectionsManager.getInstance(account).cancelRequest(token,true);
        refresh();
    }

    public static void logout(long owner) {
        AndroidUtilities.runOnUIThread(() -> {
            for (Typing t : new ArrayList<>(active)) if (t.owner == owner) t.stop();
        });
    }

    public static void choose(ChatActivity chat,long thread) {
        int a = chat.getCurrentAccount();
        long id = chat.getDialogId();
        long user = UserConfig.getInstance(a).getClientUserId();
        String[] actions = {getString(R.string.HqTypeOff),getString(labels[0]),getString(labels[1]),getString(labels[2]),getString(labels[3])};
        chat.showDialog(new AlertDialog.Builder(chat.getParentActivity()).setTitle(getString(R.string.HqTyping))
            .setMessage(getString(R.string.HqTypeHint)).setItems(actions,(d,i) -> {
                if (i == 0) {
                    Typing old = find(a,id);
                    if (old != null) old.stop();
                    return;
                }
                AndroidUtilities.runOnUIThread(() -> {
                    if (chat.getParentActivity() == null) return;
                    String[] durations = {LocaleController.formatTTLString(900),LocaleController.formatTTLString(3600),getString(R.string.HqTypeForever)};
                    chat.showDialog(new AlertDialog.Builder(chat.getParentActivity()).setTitle(actions[i])
                        .setItems(durations,(dialog,n) -> start(chat,user,thread,i-1,n))
                        .setNegativeButton(getString(R.string.Cancel),null).create());
                },200);
            }).create());
    }

    private static void start(ChatActivity chat,long user,long thread,int mode,int duration) {
        int a = chat.getCurrentAccount();
        long id = chat.getDialogId();
        if (user != UserConfig.getInstance(a).getClientUserId() || chat.isFinished) return;
        Typing old = find(a,id);
        if (!available(a,id) || !TypingClock.capacity(active.size(),old != null)) {
            Toast.makeText(ApplicationLoader.applicationContext,getString(available(a,id) ? R.string.HqTypeLimit : R.string.HqTypeUnavailable),Toast.LENGTH_LONG).show();
            return;
        }
        if (old != null) old.stop();
        Typing next = new Typing(chat,thread,mode,duration);
        active.add(next);
        next.live = true;
        next.refresh();
        next.run();
    }

    public static void list(BaseFragment screen) {
        List<Typing> snapshot = new ArrayList<>(active);
        var builder = new AlertDialog.Builder(screen.getParentActivity()).setTitle(getString(R.string.HqTyping));
        if (snapshot.isEmpty()) builder.setMessage(getString(R.string.HqTypeEmpty));
        else {
            String[] lines = new String[snapshot.size()];
            for (int i=0;i<lines.length;i++) {
                Typing t = snapshot.get(i);
                lines[i] = (ChatLocks.closed(t.account,t.peer) ? getString(R.string.HqLocks) : DialogObject.getName(t.account,t.peer))
                    +" · "+getString(labels[t.mode]);
            }
            builder.setItems(lines,(d,i) -> snapshot.get(i).stop())
                .setPositiveButton(getString(R.string.HqTypeAll),(d,i) -> snapshot.forEach(Typing::stop));
        }
        screen.showDialog(builder.setNegativeButton(getString(R.string.Close),null).create());
    }
}
