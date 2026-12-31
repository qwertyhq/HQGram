package com.radolyn.ayugram;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import androidx.recyclerview.widget.RecyclerView;
import org.telegram.ui.ActionBar.Theme;
import com.radolyn.ayugram.updates.UpdateState;

import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import com.radolyn.ayugram.updates.HqUpdates;

import java.util.ArrayList;

public final class AyuSettingsActivity extends AyuSettingsPage implements NotificationCenter.NotificationCenterDelegate {
    @Override
    protected CharSequence getTitle() {
        return getString(R.string.AyuTitle);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asButton(1, R.drawable.ayu_ghost, getString(R.string.AyuGhost)));
        items.add(UItem.asButton(7, R.drawable.msg_secret, getString(R.string.HqLocks)));
        items.add(UItem.asButton(8, R.drawable.msg_edit, getString(R.string.HqTyping)));
        items.add(UItem.asButton(9, R.drawable.msg_calendar2, getString(R.string.HqRotation)));
        items.add(UItem.asButton(10, R.drawable.msg_bot, getString(R.string.HqAiTitle)));
        items.add(UItem.asButton(11, R.drawable.msg_settings, getString(R.string.HqOptional)));
        items.add(UItem.asButton(2, R.drawable.msg_archive, getString(R.string.AyuArchiveSection)));
        items.add(UItem.asButton(3, R.drawable.msg_search, getString(R.string.AyuFilters)));
        items.add(UItem.asButton(4, R.drawable.msg_theme, getString(R.string.AyuAppearanceSection)));
        items.add(UItem.asCheck(5, getString(R.string.HqAutoUpdate)).setChecked(HqUpdates.enabled()));
        items.add(UItem.asButton(6, R.drawable.msg_download, HqUpdates.state == UpdateState.NONE
                ? getString(R.string.HqCheckUpdate) : HqUpdates.label(), HqUpdates.state == UpdateState.NONE ? HqUpdates.label() : null));
        items.add(UItem.asButton(12, R.drawable.msg_report, getString(R.string.HqReportTitle)));
        items.add(UItem.asShadow(org.telegram.messenger.AndroidUtilities.premiumText(
                getString(R.string.AyuCredits), () -> org.telegram.messenger.browser.Browser.openUrl(
                        getContext(), "https://github.com/exteraSquad/exteraGram"))));
    }

    @Override public View createView(Context context) {
        View root = super.createView(context);
        listView.addItemDecoration(new RecyclerView.ItemDecoration() {
            private final Paint paint = new Paint();
            @Override public void onDrawOver(Canvas canvas, RecyclerView parent, RecyclerView.State state) {
                if (!HqUpdates.state.busy()) return;
                for (int i = 0; i < parent.getChildCount(); i++) {
                    View row = parent.getChildAt(i);
                    UItem item = listView.adapter.getItem(parent.getChildAdapterPosition(row));
                    if (item == null || item.id != 6) continue;
                    paint.setColor(getThemedColor(Theme.key_featuredStickers_addButton));
                    float progress = HqUpdates.state == UpdateState.VERIFYING ? 1f : HqUpdates.percent / 100f;
                    canvas.drawRect(row.getX(),row.getY()+row.getHeight()-org.telegram.messenger.AndroidUtilities.dp(2),
                        row.getX()+row.getWidth()*progress,row.getY()+row.getHeight(),paint);
                }
            }
        });
        return root;
    }

    @Override
    public boolean onFragmentCreate() {
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.appUpdateAvailable);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.appUpdateAvailable);
        super.onFragmentDestroy();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.appUpdateAvailable && listView != null && listView.adapter != null) {
            listView.adapter.update(false);
            listView.invalidate();
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        AyuSettingsPage page = null;
        if (item.id == 8) { com.radolyn.ayugram.typing.Typing.list(this); return; }
        if (item.id == 7) { com.radolyn.ayugram.lock.LockedChats.show(this); return; }
        if (item.id == 12) page = new com.radolyn.ayugram.report.ReportActivity();
        else if (item.id == 11) page = new ExtraSettings();
        else if (item.id == 10) page = new com.radolyn.ayugram.ai.AiSettings();
        else if (item.id == 9) page = new com.radolyn.ayugram.rotation.RotationSettings();
        else if (item.id == 1) page = new AyuGhostSettingsActivity();
        else if (item.id == 2) page = new AyuArchiveSettingsActivity();
        else if (item.id == 3) page = new com.radolyn.ayugram.filters.AyuFilterSettingsActivity(currentAccount);
        else if (item.id == 4) page = new AyuAppearanceSettingsActivity();
        else if (item.id == 5) {
            HqUpdates.toggle();
            listView.adapter.update(true);
        } else if (item.id == 6) {
            if (HqUpdates.update != null) HqUpdates.show();
            else org.telegram.ui.LaunchActivity.instance.checkAppUpdate(true, null);
        }
        if (page != null) { page.setCurrentAccount(currentAccount); presentFragment(page); }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
