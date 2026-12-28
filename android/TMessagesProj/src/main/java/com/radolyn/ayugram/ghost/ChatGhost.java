package com.radolyn.ayugram.ghost;

import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.AlertDialog;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class ChatGhost {
    public static final int ACTION = 74608;
    private static final int[] LABEL = {R.string.HqDefault, R.string.HqEnabled, R.string.HqDisabled, R.string.HqCustom};
    private static final String[] KEYS = {AyuExclusions.READ, AyuExclusions.TYPING, AyuExclusions.STORY};
    public static String label(int a, long peer) {
        return getString(LABEL[AyuExclusions.state(a, peer)]);
    }
    public static void choose(BaseFragment f, long id, Runnable refresh) {
        choose(f, Collections.singletonList(id), refresh);
    }
    public static void choose(BaseFragment f, List<Long> ids, Runnable refresh) {
        if (ids.isEmpty() || f.getParentActivity() == null) return;
        int a = f.getCurrentAccount();
        long owner = UserConfig.getInstance(a).getClientUserId();
        int state = AyuExclusions.state(a, ids.get(0));
        for (long id : ids) if (AyuExclusions.state(a, id) != state) state = 3;
        CharSequence[] choices = new CharSequence[4];
        for (int i = 0; i < 3; i++) choices[i] = (i == state ? "✓  " : "") + getString(LABEL[i]);
        choices[3] = getString(R.string.HqDetails);
        f.showDialog(new AlertDialog.Builder(f.getParentActivity(), f.getResourceProvider())
                .setTitle(getString(R.string.HqHere)).setMessage(getString(R.string.HqOnlineGlobal))
                .setItems(choices, (dialog, i) -> {
                    if (UserConfig.getInstance(a).getClientUserId() != owner) return;
                    if (i == 3) {
                        AndroidUtilities.runOnUIThread(() -> details(f, ids, owner, refresh));
                        return;
                    }
                    AyuExclusions.setAll(a, ids, i);
                    refresh.run();
                }).setNegativeButton(getString(R.string.Cancel), null).create());
    }
    private static void details(BaseFragment f, List<Long> ids, long owner, Runnable refresh) {
        if (f.getParentActivity() == null) return;
        int a = f.getCurrentAccount();
        int[] titles = {R.string.AyuM3ChatReadReceipts, R.string.AyuM3ChatTyping, R.string.HqStoryRule};
        String[] options = {getString(R.string.HqDefault), getString(R.string.AyuM3ChatNever), getString(R.string.AyuM3ChatAlways)};
        String[] rows = new String[3];
        for (int i = 0; i < 3; i++) {
            int value = AyuExclusions.get(a, ids.get(0), KEYS[i]);
            for (long id : ids) if (AyuExclusions.get(a, id, KEYS[i]) != value) value = 3;
            rows[i] = getString(titles[i]) + " · " + (value == 3 ? getString(R.string.HqCustom) : options[value]);
        }
        f.showDialog(new AlertDialog.Builder(f.getParentActivity(), f.getResourceProvider())
                .setTitle(getString(R.string.HqDetails)).setItems(rows, (d, index) ->
                    AndroidUtilities.runOnUIThread(() -> {
                        if (f.getParentActivity() == null) return;
                        f.showDialog(new AlertDialog.Builder(f.getParentActivity(), f.getResourceProvider())
                                .setTitle(getString(titles[index])).setItems(options, (dialog, selected) -> {
                                    if (UserConfig.getInstance(a).getClientUserId() != owner) return;
                                    for (long id : ids) AyuExclusions.set(a, id, KEYS[index], selected);
                                    refresh.run();
                                }).create());
                    })).create());
    }
}
