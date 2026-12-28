/* AyuGram local display helpers, GNU GPL version 3 or later. */
package com.radolyn.ayugram.extras;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuExtras {
    public static final int PROFILE_ESTIMATE = 9120;
    private AyuExtras() {}

    public static boolean allowRestrictedCopy(MessageObject message) {
        return message != null && message.messageOwner != null && AyuExtrasConfig.restrictedCopy(message.currentAccount)
                && message.messageOwner.ttl == 0 && (MessageObject.getMedia(message.messageOwner) == null
                || MessageObject.getMedia(message.messageOwner).ttl_seconds == 0)
                && !message.isRoundOnce() && !message.isVoiceOnce()
                && message.type != MessageObject.TYPE_PAID_MEDIA && !message.hasRevealedExtendedMedia();
    }

    public static String day(int account, int date) {
        return (AyuExtrasConfig.Option.SECONDS.get(account)
                ? LocaleController.getInstance().getFormatterDayWithSeconds()
                : LocaleController.getInstance().getFormatterDay()).format(date * 1000L);
    }

    /** Keep Telegram's date context while replacing its clock with the seconds-enabled clock. */
    public static String specialTime(int account, String original, int date) {
        if (!AyuExtrasConfig.Option.SECONDS.get(account)) return original;
        String clock = LocaleController.getInstance().getFormatterDay().format(date * 1000L);
        return original.replace(clock, day(account, date));
    }

    public static String primaryEditedTime(int account, int date) {
        return AyuExtrasConfig.Option.EDITED_MARK.get(account) ? editedTime(account, date)
                : specialTime(account, LocaleController.formatPmEditedDate(date), date);
    }

    public static String editedTime(int account, int date) {
        return AyuExtrasPolicy.prefixMark(AyuExtrasConfig.editedMark(account), day(account, date));
    }

    public static String withMessageId(MessageObject message, String time) {
        return AyuExtrasPolicy.withMessageId(time, message.getId(), AyuExtrasConfig.Option.MESSAGE_IDS.get(message.currentAccount));
    }

    public static String deletedTime(MessageObject message, String time) {
        String mark = AyuExtrasConfig.deletedIcon(message.currentAccount) ? AyuDeletedMarkSpan.PLACEHOLDER : AyuExtrasConfig.deletedMark(message.currentAccount);
        return AyuExtrasPolicy.prefixMark(mark, time);
    }

    public static void showRegistration(BaseFragment fragment, long userId) {
        if (fragment.getParentActivity() == null) return;
        long[] range = AyuRegistrationEstimate.range(userId);
        String value = getString(R.string.AyuExtraEstimateUnknown);
        if (range != null) {
            String from = LocaleController.getInstance().getFormatterMonthYear().format(range[0] * 1000L);
            String until = LocaleController.getInstance().getFormatterMonthYear().format(range[1] * 1000L);
            value = from.equals(until) ? from : from + " – " + until;
        }
        fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity(), fragment.getResourceProvider())
                .setTitle(getString(R.string.AyuExtraRegistration))
                .setMessage(value + "\n\n" + getString(R.string.AyuExtraEstimateInfo))
                .setPositiveButton(getString(R.string.OK), null).create());
    }
}
