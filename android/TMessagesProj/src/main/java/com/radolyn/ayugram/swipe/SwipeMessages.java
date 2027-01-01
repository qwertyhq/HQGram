package com.radolyn.ayugram.swipe;

import com.radolyn.ayugram.lock.ChatLocks;
import com.radolyn.ayugram.ui.AyuChatActions;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;

/** Live checks shared by the gesture, destination picker and final native forward. */
public final class SwipeMessages {
    private SwipeMessages() {}
    public static boolean exportable(int account,MessageObject message) {
        if (message==null || message.messageOwner==null || message.currentAccount!=account) return false;
        long dialog=message.getDialogId();
        TLRPC.Message raw=message.messageOwner;
        TLRPC.MessageMedia media=MessageObject.getMedia(raw);
        MessagesController controller=MessagesController.getInstance(account);
        TLGen_Chat group=dialog<0?controller.getChat(-dialog):null;
        if (dialog==0 || dialog<0 && group==null) return false;
        boolean expires=message.isEphemeral() || message.isExpiredStory() || message.isVoiceOnce() || message.isRoundOnce() || message.isSecretMedia() || raw.ttl_period!=0 || raw.ttl!=0
            || raw.destroyTime!=0 || raw.destroyTimeMillis!=0 || media!=null && media.ttl_seconds!=0;
        boolean paid=raw.paid_message_stars!=0 || raw.paid_suggested_post_stars || raw.paid_suggested_post_ton
            || message.isPaidSuggestedPostProtected() || media instanceof TLRPC.TL_messageMediaPaidMedia
            || media!=null && media.extended_media!=null && !media.extended_media.isEmpty();
        return SwipePolicy.exportable(DialogObject.isEncryptedDialog(dialog),ChatLocks.configured(account,dialog),
            controller.isPeerNoForwards(dialog) || raw.noforwards || group!=null && group.noforwards,
            expires,paid,message.deleted || AyuChatActions.isDeleted(message),
            MessageObject.getPeerId(raw.peer_id)!=dialog,
            raw.id<=0 || message.isSending() || message.isEditing() || message.isSponsored(),message.scheduled);
    }
}
