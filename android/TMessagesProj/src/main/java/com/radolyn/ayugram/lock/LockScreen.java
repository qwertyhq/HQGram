package com.radolyn.ayugram.lock;

import android.app.Activity;
import android.app.Dialog;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Toast;
import org.telegram.messenger.*;
import org.telegram.ui.*;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.MediaActivity;
import org.telegram.ui.Components.PasscodeView;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class LockScreen {
    public static final int ACTION = 9747;
    private static final Set<BaseFragment> visible = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<BaseFragment> masked = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<Window,FlagSecureReason> reasons = new HashMap<>();
    private static Dialog prompt;

    public interface ProtectedScreen {
        long lockDialogId();
        default void onChatUnlocked() {}
    }

    public static long peer(BaseFragment screen) {
        if (screen == null) return 0;
        if (screen instanceof ProtectedScreen guarded) return guarded.lockDialogId();
        if (!(screen instanceof ChatActivity || screen instanceof TopicsFragment || screen instanceof ProfileActivity
                || screen instanceof MediaActivity || screen instanceof CalendarActivity)) return 0;
        Bundle args = screen.getArguments();
        if (args == null) return 0;
        if (screen instanceof ProfileActivity) {
            // A profile opened from Saved Messages shows their media; the owner's own profile is not a chat.
            long own = ChatLocks.user(screen.getCurrentAccount());
            if (args.getBoolean("saved")) return own;
            if (args.getLong("user_id") == own) return 0;
        }
        if (args.getInt("enc_id") != 0) return DialogObject.makeEncryptedDialogId(args.getInt("enc_id"));
        if (args.getLong("dialog_id") != 0) return args.getLong("dialog_id");
        if (args.getLong("chat_id") != 0) return -args.getLong("chat_id");
        return args.getLong("user_id");
    }

    public static int label(int a, long id) {
        return ChatLocks.configured(a,id) ? R.string.HqUnlockChat : R.string.HqLockChat;
    }

    public static void toggle(BaseFragment f, long id, Runnable done) {
        if (id == 0 || DialogObject.isFolderDialogId(id)) return;
        int a = f.getCurrentAccount();
        long user = ChatLocks.user(a);
        boolean adding = !ChatLocks.configured(a,id);
        Runnable change = () -> {
            if (user <= 0 || ChatLocks.user(a) != user) return;
            if (!ChatLocks.change(a,id,adding)) Toast.makeText(ApplicationLoader.applicationContext,getString(R.string.HqLockSaveError),Toast.LENGTH_LONG).show();
            secure();
            if (adding && peer(f) == id && !f.isPaused()) {
                mask(f);
                f.finishFragment();
            }
            if (done != null) done.run();
        };
        if (SharedConfig.passcodeHash.isEmpty()) {
            f.showDialog(new AlertDialog.Builder(f.getParentActivity(),f.getResourceProvider())
                .setTitle(getString(R.string.HqLockChat)).setMessage(getString(R.string.HqNeedCode))
                .setNegativeButton(getString(R.string.Cancel),null)
                .setPositiveButton(getString(R.string.Next),(d,w) -> {
                    PasscodeActivity setup = new PasscodeActivity(PasscodeActivity.TYPE_SETUP_CODE);
                    setup.setOnOpenedSettings(change);
                    f.presentFragment(setup);
                }).create());
        } else if (adding) change.run();
        else authenticate(f.getParentActivity(),a,change,null);
    }

    public static void authenticate(Activity host, int account, Runnable success, Runnable cancel) {
        long user = ChatLocks.user(account);
        if (host == null || host.isFinishing() || user == 0 || prompt != null) return;
        if (SharedConfig.passcodeHash.isEmpty() || SharedConfig.appLocked) {
            if (cancel != null) cancel.run();
            return;
        }
        Dialog dialog = new Dialog(host,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        prompt = dialog;
        PasscodeView input = new PasscodeView(host,getString(R.string.HqClosed),null) {
            @Override protected boolean isAppLock() { return false; }
        };
        dialog.setContentView(input);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnCancelListener(d -> { if (cancel != null) cancel.run(); });
        dialog.setOnDismissListener(d -> {
            input.onPause();
            if (prompt == dialog) prompt = null;
        });
        input.setDelegate(v -> {
            if (prompt != dialog || !dialog.isShowing()) return;
            prompt = null;
            dialog.dismiss();
            if (user == ChatLocks.user(account) && !SharedConfig.appLocked && !SharedConfig.passcodeHash.isEmpty()) success.run();
        });
        dialog.show();
        input.onShow(SharedConfig.useFingerprintLock,false);
        input.onResume(); // the fingerprint first, the passcode stays behind it
    }

    public static boolean intercept(BaseFragment f, Activity host, boolean preview, Runnable retry) {
        long id = peer(f);
        if (id == 0) return false;
        int a = f.getCurrentAccount();
        if (!ChatLocks.closed(a,id)) return false;
        if (!preview) AndroidUtilities.runOnUIThread(() -> authenticate(host,a,() -> {
            if (ChatLocks.open(a,id)) retry.run();
            else Toast.makeText(host,getString(R.string.HqLockError),Toast.LENGTH_LONG).show();
        },null));
        return true;
    }

    /** The screen is hidden until the passcode, so nothing on it counts as read. */
    public static boolean covered(BaseFragment f) { return masked.contains(f); }

    /** Screens moved between the panes of a foldable keep their place only while they are open. */
    public static boolean dropOnMove(BaseFragment f) {
        long id = peer(f);
        return id != 0 && ChatLocks.closed(f.getCurrentAccount(),id);
    }

    /** Protects the window while a protected chat is on it, together with Telegram's own reasons. */
    private static void secure() {
        Set<Window> windows = new HashSet<>(reasons.keySet());
        for (BaseFragment f : visible) if (f.getParentActivity() != null) windows.add(f.getParentActivity().getWindow());
        for (Window window : windows) {
            FlagSecureReason reason = reasons.get(window);
            if (needsSecure(window)) {
                if (reason == null) {
                    reasons.put(window,reason = new FlagSecureReason(window,() -> needsSecure(window)));
                    reason.attach();
                }
            } else if (reason != null) {
                reasons.remove(window);
                reason.detach();
            }
        }
    }

    private static boolean needsSecure(Window window) {
        for (BaseFragment f : visible) {
            Activity host = f.getParentActivity();
            if (host != null && host.getWindow() == window && ChatLocks.configured(f.getCurrentAccount(),peer(f))) return true;
        }
        return false;
    }

    private static void mask(BaseFragment f) {
        if (f.getFragmentView() != null) {
            masked.add(f);
            f.getFragmentView().setVisibility(View.INVISIBLE);
        }
    }

    private static void reveal(BaseFragment f) {
        if (!masked.remove(f) || f.getFragmentView() == null) return;
        f.getFragmentView().setVisibility(View.VISIBLE);
        if (f instanceof ChatActivity chat) AndroidUtilities.runOnUIThread(() -> {
            if (visible.contains(chat) && !covered(chat)) chat.updateMessagesVisiblePart(false);
        });
    }

    public static void resume(BaseFragment f) {
        long id = peer(f);
        if (id == 0) { if (!reasons.isEmpty()) secure(); return; }
        int a = f.getCurrentAccount();
        visible.add(f);
        secure();
        if (!ChatLocks.configured(a,id)) { reveal(f); return; }
        if (ChatLocks.closed(a,id)) {
            mask(f);
            AndroidUtilities.runOnUIThread(() -> ask(f));
        } else {
            ChatLocks.open(a,id);
            reveal(f);
        }
    }

    /** One answer serves every pane of this chat. A pane of another closed chat stays covered and asks after it. */
    private static void ask(BaseFragment f) {
        int a = f.getCurrentAccount();
        long id = peer(f);
        if (!visible.contains(f) || !ChatLocks.closed(a,id)) return;
        authenticate(f.getParentActivity(),a,() -> {
            if (!ChatLocks.open(a,id)) return;
            for (BaseFragment pane : panes(a,id)) {
                if (pane != f && !covered(pane)) continue;
                reveal(pane);
                if (pane instanceof ProtectedScreen screen) screen.onChatUnlocked();
            }
            askNext(a,id);
        },() -> {
            for (BaseFragment pane : panes(a,id)) if (visible.contains(pane)) pane.finishFragment();
            askNext(a,id);
        });
    }

    private static List<BaseFragment> panes(int a, long id) {
        List<BaseFragment> result = new ArrayList<>();
        for (BaseFragment f : visible) if (f.getCurrentAccount() == a && peer(f) == id) result.add(f);
        return result;
    }

    /** The answered chat is left out: its panes may still be sliding away. */
    private static void askNext(int a, long answered) {
        AndroidUtilities.runOnUIThread(() -> {
            if (SharedConfig.appLocked) return;
            for (BaseFragment f : new ArrayList<>(visible)) {
                int account = f.getCurrentAccount();
                long id = peer(f);
                if (account == a && id == answered || !covered(f) || !ChatLocks.closed(account,id)) continue;
                ask(f);
                return;
            }
        });
    }

    public static void pause(BaseFragment f) {
        if (!visible.remove(f)) return;
        int a = f.getCurrentAccount();
        long id = peer(f);
        if (id == 0 || !ChatLocks.configured(a,id)) return;
        mask(f);
        AndroidUtilities.runOnUIThread(() -> {
            // A permission request only covers the app: the chat is still on screen. If the app goes away instead,
            // onStop closes the chat, and the window stays protected for the picture in recent apps.
            if (f.getParentActivity() instanceof LaunchActivity && ApplicationLoader.mainInterfacePaused) return;
            secure();
            for (BaseFragment other : visible) if (other.getCurrentAccount() == a && peer(other) == id) return;
            ChatLocks.leave(a,id);
        });
    }

    /** @param strict the app passcode is being shown, not just the app minimised */
    public static void background(boolean strict) {
        if (prompt != null) { prompt.dismiss(); prompt = null; }
        ChatLocks.background(strict);
        for (BaseFragment f : visible) if (ChatLocks.configured(f.getCurrentAccount(),peer(f))) mask(f);
    }
}
