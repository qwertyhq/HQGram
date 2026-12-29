package com.radolyn.ayugram.ui;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.radolyn.ayugram.database.AyuDatabase;
import com.radolyn.ayugram.database.MessageSnapshotDao.Sender;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.UserCell;
import org.telegram.ui.Components.*;
import java.util.*;
import java.util.function.BiConsumer;
import static org.telegram.messenger.LocaleController.getString;

final class ArchiveSenders extends RecyclerListView.SelectionAdapter {
    private final BaseFragment fragment;
    private final ArrayList<Sender> shown = new ArrayList<>();
    private final Map<Long, Object> peers = new HashMap<>();
    private List<Sender> all = Collections.emptyList();

    private ArchiveSenders(BaseFragment fragment) { this.fragment = fragment; }

    static void show(BaseFragment f, long dialog, BiConsumer<Long, String> select) {
        int slot = f.getCurrentAccount();
        long owner = UserConfig.getInstance(slot).getClientUserId();
        ArchiveSenders adapter = new ArchiveSenders(f);
        LinearLayout form = new LinearLayout(f.getContext());
        form.setOrientation(LinearLayout.VERTICAL);
        EditTextBoldCursor query = ArchiveSearch.field(f);
        form.addView(query, LayoutHelper.createLinear(-1, 48, 22, 0, 22, 0));
        RecyclerListView list = new RecyclerListView(f.getContext());
        list.setLayoutManager(new LinearLayoutManager(f.getContext()));
        list.setAdapter(adapter);
        form.addView(list, LayoutHelper.createLinear(-1, 280));
        AlertDialog picker = new AlertDialog.Builder(f.getContext(), f.getResourceProvider())
                .setTitle(getString(R.string.HqSender)).setView(form)
                .setNegativeButton(getString(R.string.Cancel), null).create();
        list.setOnItemClickListener((v, position) -> {
            if (position < 0 || position >= adapter.getItemCount()) return;
            long id = position == 0 ? 0 : adapter.shown.get(position - 1).senderId;
            select.accept(id, adapter.name(id));
            picker.dismiss();
        });
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { adapter.filter(s.toString()); }
        });
        AyuPaneDialogs.show(f,picker);
        Utilities.globalQueue.postRunnable(() -> {
            try {
                ArrayList<Long> closed = new ArrayList<>(com.radolyn.ayugram.lock.ChatLocks.ids(slot));
                closed.removeIf(id -> !com.radolyn.ayugram.lock.ChatLocks.closed(slot,id));
                List<Sender> senders = com.radolyn.ayugram.lock.ChatLocks.unavailable(slot) ? java.util.Collections.emptyList() : closed.isEmpty() ? AyuDatabase.getInstance().messages().senders(owner,dialog)
                    : AyuDatabase.getInstance().messages().unlockedSenders(owner,dialog,closed);
                MessagesController mc = MessagesController.getInstance(slot);
                MessagesStorage storage = MessagesStorage.getInstance(slot);
                ArrayList<Long> users = new ArrayList<>(), chats = new ArrayList<>();
                Map<Long, Object> found = new HashMap<>();
                for (Sender row : senders) {
                    long id = row.senderId;
                    Object peer = id > 0 ? mc.getUser(id) : mc.getChat(-id);
                    if (peer != null) found.put(id, peer);
                    else if (id > 0) users.add(id);
                    else chats.add(-id);
                }
                storage.getStorageQueue().postRunnable(() -> {
                    for (TLRPC.User u : storage.getUsers(users)) found.put(u.id, u);
                    if (!chats.isEmpty()) for (TLRPC.Chat chat : storage.getChats(chats)) found.put(-chat.id, chat);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (!picker.isShowing() || UserConfig.getInstance(slot).getClientUserId() != owner) return;
                        adapter.all = senders;
                        adapter.peers.putAll(found);
                        adapter.filter(query.getText().toString());
                    });
                });
            } catch (Exception e) { FileLog.e(e); }
        });
    }

    private String name(long id) {
        if (id == 0) return getString(R.string.HqAnySender);
        Object peer = peers.get(id);
        if (peer instanceof TLRPC.User u) return UserObject.getUserName(u);
        if (peer instanceof TLRPC.Chat chat && chat.title != null) return chat.title;
        return Long.toString(id);
    }
    private void filter(String text) {
        String key = text.trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Sender row : all) {
            if (key.isEmpty() || name(row.senderId).toLowerCase(Locale.ROOT).contains(key)) shown.add(row);
        }
        notifyDataSetChanged();
    }
    @Override public int getItemCount() { return shown.size() + 1; }
    @Override public boolean isEnabled(RecyclerView.ViewHolder holder) { return true; }
    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
        return new RecyclerListView.Holder(new UserCell(parent.getContext(), 0, 0, false, fragment.getResourceProvider()));
    }
    @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        Sender row = position == 0 ? null : shown.get(position - 1);
        long id = row == null ? 0 : row.senderId;
        ((UserCell) holder.itemView).setData(peers.get(id), name(id),
                row == null ? "" : LocaleController.formatPluralString("TaggedMessages", row.count), 0, position < shown.size());
    }
}
