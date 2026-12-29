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

import android.view.*;
import android.widget.ImageView;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.PhotoViewer;
import org.telegram.utils.gallery.GalleryStore;
import org.telegram.utils.gallery.GallerySnapshot;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.telegram.messenger.AndroidUtilities.dp;

public final class QuickAttachMenu extends QuickTilesMenu {
    public interface Delegate {
        void gallery();
        void send(MediaController.PhotoEntry photo,boolean notify,int scheduleDate,int scheduleRepeatPeriod,boolean forceDocument);
    }
    private GalleryStore.Listener listener;
    public QuickAttachMenu(ChatActivity chat,View anchor,BooleanSupplier valid,Delegate delegate) {
        super(chat,anchor,valid);
        ImageView gallery=new ImageView(getContext());
        gallery.setImageResource(R.drawable.msg_photos);
        gallery.setColorFilter(Theme.getColor(Theme.key_actionBarDefaultSubmenuItemIcon,chat.getResourceProvider()));
        gallery.setContentDescription(LocaleController.getString(R.string.AllMedia));
        addTile(gallery,delegate::gallery);
        GalleryStore store=GalleryStore.getInstance();
        GallerySnapshot snapshot=store.snapshot();
        if(snapshot!=null) addPhotos(snapshot,valid,delegate);
        else {
            listener=(previous,current,prepared,guids)->{
                store.removeListener(listener);listener=null;
                if(!isClosed() && valid.getAsBoolean()) {addPhotos(current,valid,delegate);post(this::place);}
            };
            store.addListener(listener);
            MediaController.loadGalleryPhotosAlbums(0);
        }
        show();
    }
    private void addPhotos(GallerySnapshot snapshot,BooleanSupplier valid,Delegate delegate) {
        GalleryPhotoPool pool=new GalleryPhotoPool();
        int count=Math.min(Math.max(0,slots(5)-1),snapshot.photos.length);
        for(int i=0;i<count;i++) {
            MediaController.PhotoEntry photo=pool.get(snapshot.photos[i]);
            if(photo.path==null || photo.path.isEmpty()) continue;
            BackupImageView tile=new BackupImageView(getContext());
            tile.setRoundRadius(dp(12));tile.setOrientation(photo.orientation,photo.invert,true);
            tile.setImage("thumb://"+photo.imageId+":"+photo.path,null,Theme.chat_attachEmptyDrawable);
            tile.setContentDescription(LocaleController.getString(R.string.AttachPhoto)+" "+(i+1));
            addTile(tile,()->open(chat,photo,valid,delegate));
        }
    }
    @Override protected void onDismiss() {
        if(listener!=null) {GalleryStore.getInstance().removeListener(listener);listener=null;}
    }
    private static void open(ChatActivity chat,MediaController.PhotoEntry source,BooleanSupplier valid,Delegate delegate) {
        if(!valid.getAsBoolean() || chat.getParentActivity()==null || PhotoViewer.getInstance().isVisible()) return;
        MediaController.PhotoEntry selected=new MediaController.PhotoEntry(source.bucketId,source.imageId,source.dateTaken,source.path,source.orientation,false,source.width,source.height,source.size);
        selected.invert=source.invert;
        Runnable open=()->{
            if(!valid.getAsBoolean() || chat.getParentActivity()==null) return;
            AndroidUtilities.hideKeyboard(chat.getChatActivityEnterView().getEditField());
            selected.caption=chat.getChatActivityEnterView().getFieldText();
            ArrayList<Object> photos=new ArrayList<>();photos.add(selected);
            PhotoViewer viewer=PhotoViewer.getInstance();viewer.setParentActivity(chat,chat.getResourceProvider());
            viewer.openPhotoForSelect(photos,0,2,false,new PhotoViewer.EmptyPhotoViewerProvider() {
                @Override public boolean canCaptureMorePhotos(){return false;}
                @Override public void sendButtonPressed(int index,VideoEditedInfo edit,boolean notify,int date,int repeat,boolean forceDocument) {
                    if(!valid.getAsBoolean()) return;
                    selected.editedInfo=edit;
                    if(selected.entities==null && selected.caption!=null) {
                        // the viewer fills the entities only after the caption was edited in it
                        CharSequence[] caption={selected.caption};
                        selected.entities=MediaDataController.getInstance(chat.getCurrentAccount()).getEntities(caption,true);
                        selected.caption=caption[0];
                    }
                    delegate.send(selected,notify,date,repeat,forceDocument);
                }
            },chat);
        };
        if(selected.loadLivePhoto(open)) open.run();
    }
}
