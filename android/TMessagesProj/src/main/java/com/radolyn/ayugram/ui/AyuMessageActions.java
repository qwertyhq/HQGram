/* HQGram chat integration, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ui;

import android.content.Context;
import android.util.SparseArray;
import android.view.View;
import androidx.recyclerview.widget.RecyclerView;
import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.extras.AyuExtras;
import com.radolyn.ayugram.filters.AyuMessageFilters;
import com.radolyn.ayugram.forward.AyuForward;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.ui.Cells.EmptyCell;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.Comparator;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuMessageActions {
    private AyuMessageActions() {}
    public static final int HIDDEN = 9180;

    public static Object filterState(int account) {
        return AyuMessageFilters.enabled(account) ? AyuMessageFilters.get(account) : null;
    }

    public static RecyclerView.ViewHolder hiddenHolder(Context context) {
        EmptyCell cell = new EmptyCell(context, 0);
        cell.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        cell.setLayoutParams(new RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, 0));
        return new RecyclerListView.Holder(cell);
    }

    public static void addForward(ChatActivity chat, MessageObject message, ArrayList<Integer> icons,
                                  ArrayList<CharSequence> items, ArrayList<Integer> options) {
        if (chat.getDialogId() == UserObject.VERIFY || !AyuForward.canCopy(chat.getCurrentAccount(), message)
                || !(chat.isPeerNoForwards() || message.messageOwner.noforwards)) return;
        icons.add(R.drawable.msg_forward);
        items.add(getString(R.string.AyuForwardAction));
        options.add(AyuForward.OPTION_SEND_COPY);
    }

    public static boolean forwardSelection(ChatActivity chat, SparseArray<MessageObject>[] selected) {
        int account = chat.getCurrentAccount();
        if (!AyuConfig.forward(account) || chat.getDialogId() == UserObject.VERIFY) return false;
        ArrayList<MessageObject> batch = new ArrayList<>();
        for (SparseArray<MessageObject> group : selected) {
            for (int i = 0; i < group.size(); i++) {
                MessageObject message = group.valueAt(i);
                if (!AyuForward.canCopy(account, message)) return false;
                batch.add(message);
            }
        }
        if (batch.isEmpty()) return false;
        batch.sort(Comparator.comparingInt((MessageObject row) -> row.messageOwner.date).thenComparingInt(MessageObject::getId));
        AyuForward.showPicker(chat, batch);
        return true;
    }

    public static boolean canCopy(SparseArray<MessageObject>[] selected) {
        for (SparseArray<MessageObject> group : selected) {
            for (int i = 0; i < group.size(); i++) if (!AyuExtras.allowRestrictedCopy(group.valueAt(i))) return false;
        }
        return true;
    }
}
