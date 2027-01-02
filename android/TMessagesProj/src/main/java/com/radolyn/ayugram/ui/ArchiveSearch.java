package com.radolyn.ayugram.ui;

import android.view.View;
import android.widget.LinearLayout;
import com.radolyn.ayugram.lock.ChatLocks;
import com.radolyn.ayugram.messages.AyuMessagesController;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.*;
import java.util.*;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.ActionBar.Theme;
import java.text.DateFormat;
import java.util.function.Consumer;
import static org.telegram.messenger.LocaleController.getString;

public final class ArchiveSearch extends AyuMessageArchive implements NotificationCenter.NotificationCenterDelegate {
    private final long dialog, sender, from, until;
    private final String query, senderName;
    private Set<Long> closedDialogs = Collections.emptySet();
    private boolean locksUnavailable;
    private int scanned;

    private ArchiveSearch(int slot, long dialog, long sender, long from, long until, String query, String senderName) {
        super(slot, R.string.HqFind, R.string.NoResult);
        this.dialog = dialog;
        this.sender = sender;
        this.from = from;
        this.until = until;
        this.query = query;
        this.senderName = senderName;
    }
    public static void prompt(BaseFragment f, long dialog) {
        ArchiveSearch previous = f instanceof ArchiveSearch ? (ArchiveSearch) f : null;
        long[] sender = {previous == null ? 0 : previous.sender};
        String[] name = {previous == null ? getString(R.string.HqAnySender) : previous.senderName};
        Calendar day = Calendar.getInstance();
        boolean[] selected = {previous != null && previous.until != Long.MAX_VALUE};
        if (selected[0]) day.setTimeInMillis(previous.from * 1000);
        LinearLayout form = new LinearLayout(f.getContext());
        form.setOrientation(LinearLayout.VERTICAL);
        EditTextBoldCursor query = field(f);
        if (previous != null) query.setText(previous.query);
        form.addView(query, LayoutHelper.createLinear(-1, 48, 22, 0, 22, 0));
        TextSettingsCell who = new TextSettingsCell(f.getContext(), f.getResourceProvider());
        TextSettingsCell when = new TextSettingsCell(f.getContext(), f.getResourceProvider());
        form.addView(who);
        form.addView(when);
        Runnable refresh = () -> {
            who.setTextAndValue(getString(R.string.HqSender), name[0], true);
            when.setTextAndValue(getString(R.string.HqDate), selected[0]
                    ? DateFormat.getDateInstance().format(day.getTime()) : getString(R.string.HqAnyDate), false);
        };
        refresh.run();
        who.setOnClickListener(v -> ArchiveSenders.show(f, dialog, (id, label) -> {
            sender[0] = id;
            name[0] = label;
            refresh.run();
        }));
        when.setOnClickListener(v -> AyuPaneDialogs.show(f, AlertsCreator.createDatePickerDialog(f.getContext(),
                2013 - Calendar.getInstance().get(Calendar.YEAR), 0, 0,
                day.get(Calendar.DAY_OF_MONTH), day.get(Calendar.MONTH), day.get(Calendar.YEAR),
                getString(R.string.HqDate), false, (year, month, date) -> {
                    day.clear();
                    day.set(year, month, date);
                    selected[0] = true;
                    refresh.run();
                }).setNeutralButton(getString(R.string.Reset), (d, w) -> {
                    selected[0] = false;
                    refresh.run();
                }).create()));
        f.showDialog(new AlertDialog.Builder(f.getContext(), f.getResourceProvider()).setTitle(getString(R.string.HqFind))
                .setView(form).setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(R.string.Search), (d, w) -> {
                    Calendar next = (Calendar) day.clone();
                    next.add(Calendar.DATE, 1);
                    f.presentFragment(new ArchiveSearch(f.getCurrentAccount(), dialog, sender[0],
                            selected[0] ? day.getTimeInMillis() / 1000 : 0,
                            selected[0] ? next.getTimeInMillis() / 1000 : Long.MAX_VALUE,
                            query.getText().toString().trim(), name[0]), previous != null);
                }).create());
    }
    static EditTextBoldCursor field(BaseFragment f) {
        EditTextBoldCursor field = new EditTextBoldCursor(f.getContext());
        field.setHint(getString(R.string.Search));
        field.setSingleLine(true);
        field.setTextColor(f.getThemedColor(Theme.key_dialogTextBlack));
        field.setHintTextColor(f.getThemedColor(Theme.key_dialogTextHint));
        return field;
    }
    @Override protected long archiveDialogId() { return dialog; }
    @Override public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        if (dialog == 0) {
            refreshLocks();
            getNotificationCenter().addObserver(this, NotificationCenter.dialogsNeedReload);
        }
        return true;
    }
    @Override public void onFragmentDestroy() {
        if (dialog == 0) getNotificationCenter().removeObserver(this, NotificationCenter.dialogsNeedReload);
        super.onFragmentDestroy();
    }
    @Override public void onResume() {
        if (dialog == 0) refreshLocks();
        super.onResume();
    }
    @Override public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.dialogsNeedReload) refreshLocks();
    }
    private void refreshLocks() {
        Set<Long> closed = ChatLocks.ids(currentAccount);
        closed.removeIf(id -> !ChatLocks.closed(currentAccount, id));
        boolean unavailable = ChatLocks.unavailable(currentAccount);
        if (closed.equals(closedDialogs) && unavailable == locksUnavailable) return;
        closedDialogs = closed;
        locksUnavailable = unavailable;
        reloadArchive();
    }
    @Override public View createView(android.content.Context context) {
        View view = super.createView(context);
        actionBar.setSubtitle(senderName + " · " + (until == Long.MAX_VALUE ? getString(R.string.HqAnyDate)
                : DateFormat.getDateInstance().format(new Date(from * 1000))));
        actionBar.createMenu().addItem(4, R.drawable.msg_search).setContentDescription(getString(R.string.HqChangeFilters));
        return view;
    }
    @Override protected int pageSize() { return 40; }
    @Override protected int scannedRows(int visible) { return scanned; }
    @Override protected void loadMessages(int offset, int limit, Consumer<ArrayList<MessageObject>> callback) {
        AyuMessagesController.search(currentAccount, dialog, sender, from, until, query, offset, limit, (rows, count) -> {
            scanned = count;
            callback.accept(rows);
        });
    }
    void open(MessageObject value) {
        if (ChatLocks.hidden(value)) return;
        presentFragment(new AyuMessageArchive(currentAccount, R.string.HqFind, R.string.NoResult) {
            @Override protected long archiveDialogId() { return value.getDialogId(); }
            @Override protected void loadMessages(int offset, int limit, Consumer<ArrayList<MessageObject>> callback) {
                callback.accept(new ArrayList<>(Collections.singletonList(value)));
            }
        });
    }
}
