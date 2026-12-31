package com.radolyn.ayugram.report;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import androidx.core.content.FileProvider;
import androidx.core.widget.NestedScrollView;

import com.radolyn.ayugram.ui.AyuArchiveActions;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Consumer;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

public final class ReportActivity extends AyuSettingsPage {
    private static final int SEND = 1, COPY = 2, SHARE = 3, DELETE = 4;
    private EditText description;
    private TextView preview;
    private NestedScrollView scroll;
    private String report;
    private long owner;
    private ReportSender sending;
    private boolean busy;

    @Override public boolean onFragmentCreate() {
        owner = getUserConfig().getClientUserId();
        return owner != 0 && ProblemReports.unlocked() && super.onFragmentCreate();
    }

    @Override protected CharSequence getTitle() { return getString(R.string.HqReportTitle); }

    @Override public View createView(Context context) {
        CharSequence draft = description == null ? "" : description.getText().toString();
        description = new EditText(context);
        description.setSaveEnabled(false);
        description.setBackground(null);
        description.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        description.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1000)});
        description.setGravity(Gravity.TOP | Gravity.START);
        description.setPadding(dp(20), dp(8), dp(20), dp(12));
        description.setMinLines(3);
        description.setTextSize(16);
        description.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        description.setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText));
        description.setHint(getString(R.string.HqReportHint));
        description.setText(draft);
        preview = new TextView(context);
        preview.setTypeface(Typeface.MONOSPACE);
        preview.setTextSize(13);
        preview.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        preview.setTextIsSelectable(true);
        preview.setTextDirection(View.TEXT_DIRECTION_LTR);
        preview.setPadding(dp(20), dp(8), dp(20), dp(12));
        preview.setText(report != null ? report : getString(R.string.Loading));
        scroll = new NestedScrollView(context) {
            private float lastY;

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    getParent().requestDisallowInterceptTouchEvent(canScrollVertically(-1) || canScrollVertically(1));
                } else if (action == MotionEvent.ACTION_MOVE && event.getY() != lastY) {
                    getParent().requestDisallowInterceptTouchEvent(canScrollVertically(event.getY() < lastY ? 1 : -1));
                }
                lastY = event.getY();
                return super.dispatchTouchEvent(event);
            }

            @Override protected void onMeasure(int width, int height) {
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(dp(260), MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(preview);
        View root = super.createView(context);
        if (report == null) root.post(() -> load(false));
        return root;
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.HqReportQuestion)));
        items.add(UItem.asCustom(description));
        items.add(UItem.asHeader(getString(R.string.HqReportPreview)));
        items.add(UItem.asCustom(scroll));
        items.add(UItem.asShadow(getString(R.string.HqReportPrivacy)));
        boolean ready = !busy && report != null;
        items.add(UItem.asButton(SEND, R.drawable.msg_send, getString(sending == null ? R.string.HqReportSend : R.string.Loading)).setEnabled(ready));
        items.add(UItem.asButton(COPY, R.drawable.msg_copy, getString(R.string.HqReportCopy)).setEnabled(ready));
        items.add(UItem.asButton(SHARE, R.drawable.msg_share, getString(R.string.HqReportShare)).setEnabled(ready));
        items.add(UItem.asShadow(null));
        items.add(UItem.asButton(DELETE, R.drawable.msg_delete, getString(R.string.HqReportDelete)).red().setEnabled(!busy));
    }

    private void busy(boolean value) {
        busy = value;
        description.setEnabled(!value);
        listView.adapter.update(false);
    }

    private void load(boolean clear) {
        if (busy || isFinished || getParentActivity() == null) return;
        busy(true);
        DeviceInfo.fold(getParentActivity(), folded -> {
            if (isFinished || getParentActivity() == null) return;
            String metadata = DeviceInfo.header(getParentActivity(), currentAccount, folded);
            ProblemReports.io.execute(() -> {
                try {
                    if (clear) {
                        ProblemReports.clear();
                        ReportStore.cleanShares(ApplicationLoader.applicationContext.getCacheDir(), true);
                    }
                    String text = Report.build(metadata, ProblemReports.store.read());
                    AndroidUtilities.runOnUIThread(() -> {
                        if (isFinished) return;
                        report = text;
                        preview.setText(text);
                        scroll.scrollTo(0, 0);
                        busy(false);
                    });
                } catch (IOException | RuntimeException e) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (isFinished) return;
                        report = null;
                        preview.setText(getString(R.string.HqReportFileError));
                        busy(false);
                    });
                }
            });
        });
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (!active() || busy) return;
        if (item.id == DELETE) {
            AyuArchiveActions.confirm(this, R.string.HqReportDelete, R.string.HqReportConfirm, () -> load(true));
        } else if (report != null) {
            if (item.id == COPY) copy();
            if (item.id == SHARE) {
                busy(true);
                file(true, this::share);
            }
            if (item.id == SEND) {
                sending = new ReportSender(this);
                busy(true);
                sending.start();
            }
        }
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }

    @Override public void onPause() {
        if (sending != null) {
            sending.cancel();
            done();
        }
        super.onPause();
    }

    @Override public void onFragmentDestroy() {
        if (sending != null) sending.cancel();
        sending = null;
        super.onFragmentDestroy();
    }

    boolean active() {
        return !isFinished && !isFinishing() && !isPaused() && isLastFragment() && getParentActivity() != null
                && currentAccount == UserConfig.selectedAccount && getUserConfig().getClientUserId() == owner
                && ProblemReports.unlocked() && !ApplicationLoader.mainInterfacePaused;
    }

    String caption() { return description.getText().toString(); }

    void done() {
        sending = null;
        busy(false);
    }

    void failed() {
        done();
        if (!active()) return;
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setMessage(getString(R.string.HqReportError))
                .setPositiveButton(getString(R.string.HqReportCopy), (d, i) -> copy())
                .setNegativeButton(getString(R.string.Cancel), null).create());
    }

    private void copy() {
        if (active() && AndroidUtilities.addToClipboard(report)) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.HqReportCopied)).show();
        }
    }

    void file(boolean share, Consumer<File> ready) {
        String snapshot = report;
        ReportSender request = sending;
        ProblemReports.io.execute(() -> {
            Context context = ApplicationLoader.applicationContext;
            try {
                File file;
                if (share) {
                    ReportStore.cleanShares(context.getCacheDir(), true);
                    File dir = new File(context.getCacheDir(), "report-share/" + UUID.randomUUID());
                    if (!dir.mkdirs()) throw new IOException();
                    file = new File(dir, ReportStore.NAME);
                } else {
                    file = File.createTempFile("report-", ".txt", FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE));
                }
                ReportStore.export(file, snapshot);
                AndroidUtilities.runOnUIThread(() -> {
                    if (request == sending && active()) ready.accept(file);
                    else {
                        ProblemReports.io.execute(file::delete);
                        if (!isFinished && request == sending) done();
                    }
                });
            } catch (IOException | RuntimeException e) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished || request != sending) return;
                    done();
                    if (active()) fileError();
                });
            }
        });
    }

    private void fileError() {
        BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.HqReportFileError)).show();
    }

    private void share(File file) {
        done();
        try {
            Context context = getParentActivity();
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".provider", file);
            Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (!caption().isEmpty()) intent.putExtra(Intent.EXTRA_TEXT, caption());
            context.startActivity(Intent.createChooser(intent, getString(R.string.HqReportShare)));
        } catch (RuntimeException e) {
            fileError();
        }
    }
}
