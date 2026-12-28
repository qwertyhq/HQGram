package com.radolyn.ayugram.voice;

import android.content.DialogInterface;
import android.media.MediaPlayer;
import android.net.Uri;
import android.webkit.MimeTypeMap;
import android.widget.Toast;
import com.radolyn.ayugram.LocalDocument;
import com.radolyn.ayugram.SendConfirmation;
import com.radolyn.ayugram.lock.ChatLocks;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.AlertsCreator;
import java.io.*;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class VoiceFile {
    public static final int ACTION = 74703;

    public static boolean audio(String path,String mime) {
        if (mime != null && mime.startsWith("audio/")) return true;
        if (path == null) return false;
        String ext = path.substring(path.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return type != null && type.startsWith("audio/") || Arrays.asList("opus","oga","flac","m4a","ogg","wav").contains(ext);
    }

    public static boolean allowed(ChatActivity chat) {
        return chat != null && !chat.isFinished && !chat.isInScheduleMode() &&
            (chat.getCurrentUserInfo() == null || !chat.getCurrentUserInfo().voice_messages_forbidden) &&
            !ChatLocks.closed(chat.getCurrentAccount(),chat.getDialogId()) &&
            (chat.getCurrentChat() == null || ChatObject.canSendVoice(chat.getCurrentChat()));
    }

    public static void received(ChatActivity chat,MessageObject object) {
        File file = FileLoader.getInstance(chat.getCurrentAccount()).getPathToMessage(object.messageOwner);
        if (!file.isFile()) file = FileLoader.getInstance(chat.getCurrentAccount()).getPathToMessage(object.messageOwner,true,true);
        if (!file.isFile() && object.messageOwner.attachPath != null) file = new File(object.messageOwner.attachPath);
        if (!file.isFile()) { error(R.string.HqVoiceFail); return; }
        start(chat,Uri.fromFile(file));
    }

    public static void share(ChatActivity chat,Uri input,Runnable original) {
        new AlertDialog.Builder(chat.getParentActivity()).setTitle(getString(R.string.Send))
            .setItems(new String[]{getString(R.string.HqAsVoice),getString(R.string.HqVoiceOriginal)},(d,i) -> {
                if (!allowed(chat)) return;
                if (i == 0) start(chat,input);
                else original.run();
            }).setNegativeButton(getString(R.string.Cancel),null).show();
    }

    private static void error(int id) {
        Toast.makeText(ApplicationLoader.applicationContext,getString(id),Toast.LENGTH_LONG).show();
    }

    public static void start(ChatActivity chat,Uri input) {
        if (!allowed(chat) || chat.getParentActivity() == null) return;
        int account = chat.getCurrentAccount();
        long owner = UserConfig.getInstance(account).getClientUserId();
        VoiceEncoder job = new VoiceEncoder();
        AlertDialog loading = new AlertDialog(chat.getParentActivity(),AlertDialog.ALERT_TYPE_LOADING);
        loading.setMessage(getString(R.string.HqVoiceConvert));
        loading.setButton(DialogInterface.BUTTON_NEGATIVE,getString(R.string.Cancel),(d,i) -> job.cancelled = true);
        loading.setOnCancelListener(d -> job.cancelled = true);
        chat.showDialog(loading);
        File file = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE),"voice-"+UUID.randomUUID()+".ogg");
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try {
                job.convert(input,file,p -> AndroidUtilities.runOnUIThread(() -> {
                    if (!loading.isShowing()) job.cancelled = true;
                    else if (p < 0) loading.setMessage(getString(R.string.HqVoiceConvert)+" "+AndroidUtilities.formatShortDuration(-1-p));
                    else loading.setProgress(p);
                }));
                AndroidUtilities.runOnUIThread(() -> {
                    boolean show = loading.isShowing() && !job.cancelled && allowed(chat) && chat.getParentActivity() != null
                            && UserConfig.getInstance(account).getClientUserId() == owner;
                    loading.dismiss();
                    if (show) preview(chat,owner,file,job);
                    else file.delete();
                });
            } catch (Exception failure) {
                file.delete();
                AndroidUtilities.runOnUIThread(() -> {
                    if (!job.cancelled && loading.isShowing()) error(failure instanceof Pcm.TooLong ? R.string.HqVoiceHour : R.string.HqVoiceFail);
                    loading.dismiss();
                });
            }
        },"HQGram voice").start();
    }

    private static void preview(ChatActivity chat,long owner,File file,VoiceEncoder job) {
        MediaPlayer player = new MediaPlayer();
        try {
            player.setDataSource(file.getPath());
        } catch (Exception e) {
            player.release();
            file.delete();
            error(R.string.HqVoiceFail);
            return;
        }
        int account = chat.getCurrentAccount();
        boolean[] keep = {false};
        AlertDialog dialog = new AlertDialog.Builder(chat.getParentActivity())
            .setTitle(getString(R.string.HqAsVoice))
            .setMessage(AndroidUtilities.formatShortDuration((int)Math.ceil(job.duration)))
            .setNeutralButton(getString(R.string.HqVoiceListen),null)
            .setNegativeButton(getString(R.string.Cancel),null)
            .setPositiveButton(getString(R.string.Send),(d,i) -> {
                keep[0] = true;
                Runnable send = () -> {
                    if (!allowed(chat) || UserConfig.getInstance(account).getClientUserId() != owner) return;
                    AlertsCreator.ensurePaidMessageConfirmation(account,chat.getDialogId(),1,stars -> {
                        if (allowed(chat) && UserConfig.getInstance(account).getClientUserId() == owner) send(chat,file,job,stars);
                    });
                };
                if (SendConfirmation.enabled(account,SendConfirmation.VOICE)) SendConfirmation.ask(account,SendConfirmation.VOICE,send);
                else send.run();
            }).create();
        chat.showDialog(dialog,d -> {
            player.release();
            if (!keep[0]) file.delete();
        });
        android.view.View listen = dialog.isShowing() ? dialog.getButton(DialogInterface.BUTTON_NEUTRAL) : null;
        if (listen == null) { // the chat has left the screen meanwhile
            player.release();
            file.delete();
            return;
        }
        listen.setEnabled(false);
        listen.setOnClickListener(v -> {
            if (player.isPlaying()) player.pause(); else player.start();
        });
        player.setOnPreparedListener(p -> listen.setEnabled(true));
        player.setOnErrorListener((p,what,extra) -> { dialog.dismiss(); error(R.string.HqVoiceFail); return true; });
        player.prepareAsync();
    }

    private static void send(ChatActivity chat,File file,VoiceEncoder job,long stars) {
        TLRPC.TL_document doc = LocalDocument.of(chat.getCurrentAccount(),file,"audio/ogg");
        TLRPC.TL_documentAttributeAudio attr = new TLRPC.TL_documentAttributeAudio();
        attr.voice = true;
        attr.duration = job.duration;
        attr.waveform = job.waveform;
        attr.flags |= 4;
        doc.attributes.add(attr);
        LocalDocument.send(chat,doc,file,stars);
    }
}
