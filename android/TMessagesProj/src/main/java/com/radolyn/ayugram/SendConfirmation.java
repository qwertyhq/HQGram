package com.radolyn.ayugram;

import android.content.SharedPreferences;
import org.telegram.messenger.*;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.ActionBar.AlertDialog;
import android.app.Dialog;
import java.lang.ref.WeakReference;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class SendConfirmation {
    public static final int VOICE = 0, ROUND = 1, STICKER = 2;
    public static final int[] LABEL = {R.string.HqVoice, R.string.HqRound, R.string.HqSticker};
    private static final int[] QUESTION = {R.string.HqSendVoice, R.string.HqSendRound, R.string.HqSendSticker};
    private static SharedPreferences prefs(int a) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_confirm_" + UserConfig.getInstance(a).getClientUserId(), 0);
    }
    public static int recording(boolean video, boolean audio, boolean asText) {
        return video ? ROUND : audio && !asText ? VOICE : -1;
    }
    public static boolean enabled(int a, int type) { return prefs(a).getBoolean("ask" + type, false); }
    public static void toggle(int a, int type) { prefs(a).edit().putBoolean("ask" + type, !enabled(a, type)).apply(); }

    /** Part of an album: the other files are already waiting for it, and the album was confirmed when it was sent. */
    public static boolean grouped(Map<String,String> params) {
        String group = params == null ? null : params.get("groupId");
        return group != null && !group.equals("0");
    }

    /** One question for stickers and GIFs sent together. */
    private static final class Question {
        final WeakReference<LaunchActivity> host;
        final Set<Object> batches = Collections.newSetFromMap(new WeakHashMap<>());
        final List<Runnable> sends = new ArrayList<>();
        WeakReference<Dialog> dialog;
        boolean sent;

        Question(LaunchActivity activity) { host = new WeakReference<>(activity); }

        void add(Object batch, Runnable send) {
            if (batch != null) batches.add(batch);
            sends.add(send);
        }

        boolean open(LaunchActivity activity) {
            Dialog shown = dialog == null ? null : dialog.get();
            return !sent && host.get() == activity && shown != null && shown.isShowing();
        }
    }
    private static Question last;

    public static void ask(int a, int type, Runnable send) { ask(a, type, null, send); }

    /** @param batch the same object for files sent in one go: those prepared later join the question or follow its answer */
    public static void ask(int a, int type, Object batch, Runnable send) {
        long user = UserConfig.getInstance(a).getClientUserId();
        Runnable checked = () -> {
            if (UserConfig.getInstance(a).getClientUserId() == user) send.run();
        };
        AndroidUtilities.runOnUIThread(() -> {
            LaunchActivity activity = LaunchActivity.instance;
            if (activity == null || activity.isFinishing() || user == 0 || UserConfig.getInstance(a).getClientUserId() != user) return;
            if (type == STICKER && last != null) {
                if (last.open(activity)) {
                    last.add(batch, checked);
                    return;
                }
                if (batch != null && last.batches.contains(batch)) {
                    if (last.sent) checked.run();
                    return;
                }
            }
            Question question = new Question(activity);
            question.add(batch, checked);
            Dialog shown = activity.showAlertDialog(new AlertDialog.Builder(activity)
                    .setTitle(getString(QUESTION[type]))
                    .setNegativeButton(getString(R.string.Cancel), null)
                    .setPositiveButton(getString(R.string.Send), (dialog, which) -> {
                        question.sent = true;
                        for (Runnable item : question.sends) item.run();
                        question.sends.clear();
                    }));
            question.dialog = new WeakReference<>(shown);
            if (type == STICKER) last = question;
        });
    }
}
