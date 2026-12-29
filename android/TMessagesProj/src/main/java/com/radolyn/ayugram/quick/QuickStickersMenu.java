/*
 This is the source code of exteraGram for Android.
 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.
 Copyright @exteraGram, 2022-2026
 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.
 Изменено для HQGram.
*/
package com.radolyn.ayugram.quick;

import android.view.View;
import android.widget.ImageView;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.ActionBar.Theme;
import java.util.*;
import java.util.function.*;

public final class QuickStickersMenu extends QuickTilesMenu {
    public QuickStickersMenu(ChatActivity chat,View anchor,BooleanSupplier valid,Consumer<TLRPC.Document> send) {
        super(chat,anchor,valid);
        List<TLRPC.Document> recent=MediaDataController.getInstance(chat.getCurrentAccount()).getRecentStickersNoCopy(MediaDataController.TYPE_IMAGE);
        ImageView picker=new ImageView(getContext());
        picker.setImageResource(R.drawable.msg_sticker);
        picker.setColorFilter(Theme.getColor(Theme.key_actionBarDefaultSubmenuItemIcon,chat.getResourceProvider()));
        picker.setContentDescription(LocaleController.getString(R.string.AccDescrEmojiButton));
        addTile(picker,anchor::performClick);
        int count=Math.min(Math.max(0,slots(5)-1),recent.size());

        for(int i=0;i<count;i++) {
            TLRPC.Document sticker=recent.get(i);
            if(MessageObject.isPremiumSticker(sticker) && !UserConfig.getInstance(chat.getCurrentAccount()).isPremium()) continue;
            BackupImageView tile=new BackupImageView(getContext());
            tile.setAspectFit(true);
            TLRPC.PhotoSize thumb=FileLoader.getClosestPhotoSizeWithSize(sticker.thumbs,90);
            tile.setImage(thumb==null?ImageLocation.getForDocument(sticker):ImageLocation.getForDocument(thumb,sticker),"66_66",DocumentObject.getSvgThumb(sticker,Theme.key_windowBackgroundGray,1f,1f,chat.getResourceProvider()),sticker);
            tile.setContentDescription(MessageObject.findAnimatedEmojiEmoticon(sticker,null));
            addTile(tile,()->{if(valid.getAsBoolean())send.accept(sticker);});
        }
        if(count==0) {
            MediaDataController.getInstance(chat.getCurrentAccount()).loadRecents(MediaDataController.TYPE_IMAGE,false,true,false);
        }
        show();
    }
}
