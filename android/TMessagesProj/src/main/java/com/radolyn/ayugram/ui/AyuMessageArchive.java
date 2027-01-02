/*
 * AyuGram message archive viewer, adapted from AyuGram in NagramXF.
 * Licensed under GNU GPL version 3 or later.
 */
package com.radolyn.ayugram.ui;

import android.content.Context;
import android.app.Dialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;

import com.radolyn.ayugram.lock.ChatLocks;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import org.telegram.ui.PhotoViewer;

import java.util.ArrayList;
import java.util.function.Consumer;

import static org.telegram.messenger.LocaleController.getString;

/** Local saved messages rendered with Telegram's message cells and media viewer. */
abstract class AyuMessageArchive extends BaseFragment implements com.radolyn.ayugram.lock.LockScreen.ProtectedScreen {
    @Override public long lockDialogId() { return archiveDialogId(); }
    private final java.util.Map<Dialog,Runnable> dialogBindings=new java.util.IdentityHashMap<>();
    private final int title;
    private final int emptyText;
    private final ArrayList<MessageObject> messages = new ArrayList<>();
    private RecyclerListView listView;
    private EmptyTextProgressView emptyView;
    private ArchiveAdapter adapter;
    private View changeFilters;
    private boolean destroyed;
    private boolean loading;
    private PageCursor cursor;
    private int loadGeneration;
    private final java.util.HashSet<Integer> selectedIds = new java.util.HashSet<>();
    private ActionBarMenuItem deleteSelectedItem;

    protected boolean supportsRemoval() { return false; }
    protected long archiveDialogId() { return 0; }

    protected int pageSize() { return Integer.MAX_VALUE; }
    protected int scannedRows(int visible) { return visible; }

    static final class PageCursor {
        int offset;
        boolean endReached;

        boolean needsNextPage(int scanned, int visible, int limit) {
            // SQL counts rows before locked or purged messages are filtered out.
            offset += scanned;
            endReached = scanned < limit;
            return visible == 0 && !endReached;
        }
    }

    AyuMessageArchive(int account, int title, int emptyText) {
        setCurrentAccount(account);
        this.title = title;
        this.emptyText = emptyText;
    }

    protected abstract void loadMessages(int offset, int limit, Consumer<ArrayList<MessageObject>> callback);

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(getString(title));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    if (!selectedIds.isEmpty()) { selectedIds.clear(); updateSelection(); }
                    else finishFragment();
                } else if (id == 4) {
                    ArchiveSearch.prompt(AyuMessageArchive.this, archiveDialogId());
                } else if (id == 2 && !selectedIds.isEmpty()) {
                    ArrayList<Integer> ids = new ArrayList<>(selectedIds);
                    AyuArchiveActions.confirm(AyuMessageArchive.this, R.string.AyuDeletePermanently, R.string.AyuDeletePermanentlyInfo,
                            () -> AyuArchiveActions.purge(currentAccount, archiveDialogId(), ids, null));
                } else if (id == 1 && supportsRemoval()) {
                    AyuArchiveActions.confirm(AyuMessageArchive.this, R.string.AyuClearChatArchive, R.string.AyuClearChatArchiveInfo,
                            () -> AyuArchiveActions.purge(currentAccount, archiveDialogId(), null, null));
                }
            }
        });

        if (supportsRemoval()) {
            actionBar.createMenu().addItem(4, R.drawable.msg_search).setContentDescription(getString(R.string.HqFind));
            deleteSelectedItem = actionBar.createMenu().addItem(2, R.drawable.msg_delete);
            deleteSelectedItem.setContentDescription(getString(R.string.AyuDeletePermanently));
            deleteSelectedItem.setVisibility(View.GONE);
            actionBar.createMenu().addItem(3, R.drawable.ic_ab_other).addSubItem(1, R.drawable.msg_delete, getString(R.string.AyuClearChatArchive));
        }
        AyuArchiveActions.register(this);

        SizeNotifierFrameLayout frame = new SizeNotifierFrameLayout(context);
        frame.setBackgroundImage(Theme.getCachedWallpaper(), Theme.isWallpaperMotion());
        fragmentView = frame;

        listView = new RecyclerListView(context);
        LinearLayoutManager layout = new LinearLayoutManager(context);
        layout.setReverseLayout(true);
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView view, int dx, int dy) {
                if (layout.findLastVisibleItemPosition() >= messages.size() - 10) loadNextPage();
            }
        });
        listView.setLayoutManager(layout);
        listView.setClipToPadding(false);
        listView.setPadding(0, AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8));
        if (this instanceof ArchiveSearch search) {
            listView.setOnItemClickListener((view, position) -> {
                if (position >= 0 && position < messages.size()) search.open(messages.get(position));
            });
        }
        listView.setAdapter(adapter = new ArchiveAdapter(context));
        frame.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        emptyView = new EmptyTextProgressView(context, null, getResourceProvider());
        emptyView.setText(getString(emptyText));
        frame.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER));
        if (this instanceof ArchiveSearch) {
            org.telegram.ui.Stories.recorder.ButtonWithCounterView button =
                    new org.telegram.ui.Stories.recorder.ButtonWithCounterView(context, getResourceProvider());
            button.setText(getString(R.string.HqChangeFilters), false);
            button.setOnClickListener(v -> ArchiveSearch.prompt(this, archiveDialogId()));
            button.setVisibility(View.GONE);
            frame.addView(button, LayoutHelper.createFrame(-1, 48, Gravity.CENTER, 24, 112, 24, 0));
            changeFilters = button;
        }
        emptyView.showProgress();
        messages.clear();
        selectedIds.clear();
        cursor = new PageCursor();
        loading = false;
        loadNextPage();
        return fragmentView;
    }

    void reloadArchive() {
        if (destroyed || adapter == null || fragmentView == null) return;
        loadGeneration++;
        if (this instanceof ArchiveSearch) listView.setVisibility(View.INVISIBLE);
        selectedIds.clear();
        updateSelection();
        messages.clear();
        cursor = new PageCursor();
        loading = false;
        adapter.notifyDataSetChanged();
        if (changeFilters != null) changeFilters.setVisibility(View.GONE);
        emptyView.setVisibility(View.VISIBLE);
        emptyView.showProgress();
        loadNextPage();
    }

    private void loadNextPage() {
        if (destroyed || loading || cursor == null || cursor.endReached || fragmentView == null) return;
        loading = true;
        ArchiveAdapter target = adapter;
        int generation = loadGeneration;
        loadMessages(cursor.offset, pageSize(), result -> {
            if (destroyed || target != adapter || generation != loadGeneration || fragmentView == null) return;
            loading = false;
            if (cursor.needsNextPage(scannedRows(result.size()), result.size(), pageSize())) {
                loadNextPage();
                return;
            }
            int offset = messages.size();
            messages.addAll(result);
            if (!result.isEmpty()) adapter.notifyItemRangeInserted(offset, result.size());
            if (this instanceof ArchiveSearch) listView.setVisibility(View.VISIBLE);
            emptyView.showTextView();
            if (changeFilters != null) changeFilters.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
            emptyView.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
        });
    }

    @Override
    public void onFragmentDestroy() {
        destroyed = true;
        for (Runnable clear:dialogBindings.values()) clear.run();
        dialogBindings.clear();
        super.onFragmentDestroy();
    }

    @Override public Dialog showDialog(Dialog dialog,boolean allowInTransition,Dialog.OnDismissListener dismiss) {
        Dialog shown=super.showDialog(dialog,allowInTransition,dismiss);
        if (shown!=null) dialogBindings.put(shown,AyuPaneDialogs.attach(this,shown));
        return shown;
    }

    @Override protected void onDialogDismiss(Dialog dialog) {
        Runnable clear=dialogBindings.remove(dialog);
        if (clear!=null) clear.run();
        super.onDialogDismiss(dialog);
    }

    private void openMedia(MessageObject message) {
        if (getParentActivity() == null || ChatLocks.hidden(message)) {
            return;
        }
        if (message.isPhoto() || message.isVideo() || message.isGif()) {
            PhotoViewer viewer = PhotoViewer.getInstance();
            viewer.setParentActivity(this);
            ArrayList<MessageObject> photos = new ArrayList<>();
            photos.add(message);
            // A local list prevents server history pagination from replacing archived versions.
            viewer.openPhoto(photos, 0, 0, 0, 0, new PhotoViewer.EmptyPhotoViewerProvider());
        } else if (message.isVoice() || message.isRoundVideo() || message.isMusic()) {
            MediaController.getInstance().playMessage(message);
        } else {
            AndroidUtilities.openDocument(message, getParentActivity(), this);
        }
    }

    private void toggleSelection(MessageObject message) {
        if (!selectedIds.add(message.getId())) selectedIds.remove(message.getId());
        updateSelection();
    }

    private void updateSelection() {
        if (deleteSelectedItem != null) deleteSelectedItem.setVisibility(selectedIds.isEmpty() ? View.GONE : View.VISIBLE);
        actionBar.setTitle(selectedIds.isEmpty() ? getString(title) : org.telegram.messenger.LocaleController.formatPluralString("MessagesSelected", selectedIds.size()));
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void showMessageMenu(MessageObject message) {
        if (getParentActivity() == null || ChatLocks.hidden(message)) {
            return;
        }
        if (!selectedIds.isEmpty()) { toggleSelection(message); return; }
        ArrayList<CharSequence> labels = new ArrayList<>();
        ArrayList<Runnable> actions = new ArrayList<>();
        if (!TextUtils.isEmpty(message.messageOwner.message)) {
            labels.add(getString(R.string.Copy));
            actions.add(() -> {
                AndroidUtilities.addToClipboard(message.messageOwner.message);
                BulletinFactory.of(this).createCopyBulletin(getString(R.string.MessageCopied)).show();
            });
        }
        if (message.getDocument() != null || message.isPhoto()) {
            labels.add(getString(R.string.Open));
            actions.add(() -> openMedia(message));
        }
        if (supportsRemoval()) {
            labels.add(getString(R.string.Select));
            actions.add(() -> toggleSelection(message));
            labels.add(getString(R.string.AyuDeletePermanently));
            actions.add(() -> AyuArchiveActions.confirm(this, R.string.AyuDeletePermanently, R.string.AyuDeletePermanentlyInfo,
                    () -> AyuArchiveActions.purge(currentAccount, message.getDialogId(), java.util.Collections.singletonList(message.getId()), null)));
        }
        if (!actions.isEmpty()) {
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setItems(labels.toArray(new CharSequence[0]), (dialog, index) -> {
                        if (!ChatLocks.hidden(message)) actions.get(index).run();
                    })
                    .create());
        }
    }

    private class ArchiveAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        ArchiveAdapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return AyuMessageArchive.this instanceof ArchiveSearch;
        }

        @Override
        public int getItemCount() {
            return messages.size();
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            ChatMessageCell cell = new ChatMessageCell(context, currentAccount, false, null, getResourceProvider());
            cell.setDelegate(new ChatMessageCell.ChatMessageCellDelegate() {
                @Override
                public boolean canPerformActions() {
                    return true;
                }

                @Override
                public boolean canPerformReply() {
                    return false;
                }

                @Override
                public void didPressImage(ChatMessageCell cell, float x, float y, boolean fullPreview) {
                    if (selectedIds.isEmpty()) openMedia(cell.getMessageObject());
                    else toggleSelection(cell.getMessageObject());
                }

                @Override
                public void didLongPress(ChatMessageCell cell, float x, float y) {
                    showMessageMenu(cell.getMessageObject());
                }

                @Override
                public boolean needPlayMessage(ChatMessageCell cell, MessageObject message, boolean muted) {
                    if (ChatLocks.hidden(message)) return false;
                    if (!selectedIds.isEmpty()) { toggleSelection(message); return false; }
                    return MediaController.getInstance().playMessage(message);
                }
            });
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            ChatMessageCell cell = (ChatMessageCell) holder.itemView;
            MessageObject message = messages.get(position);
            cell.isChat = message.getDialogId() < 0;
            cell.setMessageObject(message, null, false, false, false);
            cell.setCheckBoxVisible(!selectedIds.isEmpty(), false);
            cell.setChecked(selectedIds.contains(message.getId()), selectedIds.contains(message.getId()), false);
        }
    }
}
