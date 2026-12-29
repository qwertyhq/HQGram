package com.radolyn.ayugram.ai;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;
import android.widget.EditText;
import android.text.Editable;
import android.widget.Toast;
import org.telegram.messenger.*;
import org.telegram.messenger.voip.VoIPService;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Dictation.*;
import java.util.Locale;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.LocaleController.formatString;

/** Owns microphone eligibility and lifetime. The native controller owns recognition, editing and animation. */
public final class AssistantVoice implements NotificationCenter.NotificationCenterDelegate {
    public static final int PERMISSION_REQUEST=49371;
    private static AssistantVoice owner;
    private final AssistantChat host;
    private final DictationController controller;
    private final VoiceGuard guard=new VoiceGuard();
    private AudioManager audioManager;
    private EditText target;
    private boolean destroyed,observing,focus,prompt,paused,awaitingPermission,permissionGranted;
    private int generation;
    private long started;
    private final AudioManager.OnAudioFocusChangeListener focusChanged=change -> {
        if (change<0) AndroidUtilities.runOnUIThread(this::interrupt);
    };
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if (!controller.isListening()) { activeChanged(); return; }
            if (VoiceGuard.interrupted(SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter,
                    VoIPService.isAnyKindOfCallActive(),MediaController.getInstance().isRecordingAudio(),
                    ApplicationLoader.isScreenOn,started,SystemClock.elapsedRealtime())) {
                interrupt(); return;
            }
            AndroidUtilities.runOnUIThread(this,100);
        }
    };

    public AssistantVoice(AssistantChat host,DictationController controller) { this.host=host; this.controller=controller; }
    public static boolean available() {
        return Dictation.isSimulated() || DictationAsr.isSupported() && ApplicationLoader.applicationContext.getPackageManager()
                .hasSystemFeature(PackageManager.FEATURE_MICROPHONE);
    }
    public void toggle(EditText field) {
        if (destroyed || field==null) return;
        target=field;
        if (controller.isListening()) { controller.onStop(); return; }
        if (controller.isBusy() || !guard.request()) return;
        if (!available() || !Dictation.isSimulated() && !DictationAsr.isAllowed(host.getCurrentAccount())) {
            guard.cancel(); error(R.string.HqAiVoiceUnavailable); return;
        }
        Activity activity=host.getParentActivity();
        if (activity==null) { guard.cancel(); return; }
        if (!Dictation.isSimulated() && Build.VERSION.SDK_INT>=23
                && activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
            awaitingPermission=true;
            activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},PERMISSION_REQUEST); return;
        }
        prepare();
    }
    public boolean onPermissionResult(int code,String[] permissions,int[] results) {
        if (code!=PERMISSION_REQUEST) return false;
        if (!guard.pending() || destroyed) return true;
        boolean granted=false;
        for (int i=0;i<permissions.length && i<results.length;i++)
            if (Manifest.permission.RECORD_AUDIO.equals(permissions[i])) granted=results[i]==PackageManager.PERMISSION_GRANTED;
        awaitingPermission=false;
        if (granted) { permissionGranted=true; if (!paused) prepare(); }
        else { guard.cancel(); error(R.string.HqAiVoicePermission); }
        return true;
    }
    public void onPause() {
        paused=true;
        guard.pause(awaitingPermission);
        if (!awaitingPermission) interrupt();
    }
    public void onResume() { paused=false; if (permissionGranted && guard.pending()) prepare(); }
    private boolean visible() {
        return !paused && host.getParentActivity()!=null && host.getParentLayout()!=null
                && host.getParentLayout().getLastFragment()==host;
    }
    private void prepare() {
        if (destroyed || !guard.pending()) return;
        if (!visible() || SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter) { interrupt(); return; }
        permissionGranted=false;
        if (Dictation.isSimulated()) { begin(); return; }
        Activity activity=host.getParentActivity();
        DictationAsr.Route route=DictationAsr.route(DictationLanguages.collect(activity,host.getCurrentAccount(),0));
        if (route==null) { guard.cancel(); error(R.string.HqAiVoiceUnavailable); return; }
        String key="assistant_voice_pack_"+route.model.name;
        boolean missing=!DictationAsr.isDownloaded(route.model) && !DictationAsr.isLoaded(route.model);
        boolean notice=!MessagesController.getGlobalMainSettings().getBoolean("assistant_voice_local_notice",false);
        if ((missing && !MessagesController.getGlobalMainSettings().getBoolean(key,false)) || notice) {
            if (prompt) return;
            prompt=true;
            int expected=generation;
            String language=Locale.forLanguageTag(route.first()).getDisplayLanguage(Locale.getDefault());
            String message=missing?formatString(R.string.HqAiVoicePack,language,AndroidUtilities.formatFileSize(route.model.bytes)):getString(R.string.HqAiVoiceLocal);
            if (missing && notice) message+="\n\n"+getString(R.string.HqAiVoiceLocal);
            host.showDialog(new AlertDialog.Builder(activity,host.getResourceProvider()).setMessage(message)
                .setPositiveButton(getString(missing?R.string.HqAiVoiceGet:R.string.OK),(d,i)->{
                    if (destroyed || generation!=expected || !guard.pending()) return;
                    prompt=false;
                    MessagesController.getGlobalMainSettings().edit().putBoolean(key,true).putBoolean("assistant_voice_local_notice",true).apply();
                    begin();
                }).setNegativeButton(getString(R.string.Cancel),(d,i)->reject(expected))
                .setOnCancelListener(d->reject(expected)).create());
        } else begin();
    }
    private void reject(int expected) { if (generation==expected) { prompt=false; guard.cancel(); } }
    private void begin() {
        if (destroyed || !guard.pending()) return;
        if (!visible() || SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter) { interrupt(); return; }
        if (VoIPService.isAnyKindOfCallActive() || MediaController.getInstance().isRecordingAudio() || owner!=null && owner!=this) {
            guard.cancel(); error(R.string.HqAiVoiceBusy); return;
        }
        audioManager=(AudioManager)host.getParentActivity().getSystemService(Context.AUDIO_SERVICE);
        focus=Dictation.isSimulated() || audioManager!=null && audioManager.requestAudioFocus(focusChanged,
                AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        if (!focus) { guard.cancel(); error(R.string.HqAiVoiceBusy); return; }
        MediaController media=MediaController.getInstance();
        if (media.getPlayingMessageObject()!=null && !media.isMessagePaused()) media.pauseMessage(media.getPlayingMessageObject());
        guard.consume();
        owner=this;
        started=SystemClock.elapsedRealtime();
        try { controller.start(); activeChanged(); }
        catch (RuntimeException unavailable) { interrupt(); error(R.string.HqAiVoiceError); }
    }
    /** Called by the Host whenever the native controller changes state. */
    public void activeChanged() {
        if (controller.isListening()) {
            if (owner==null) owner=this;
            if (started==0) started=SystemClock.elapsedRealtime();
            observe(true);
            AndroidUtilities.cancelRunOnUIThread(tick);
            AndroidUtilities.runOnUIThread(tick,100);
        } else release();
    }
    public void interrupt() {
        guard.cancel();
        prompt=awaitingPermission=permissionGranted=false;
        generation++;
        controller.finishAll();
        clearAnimationSpans();
        release();
    }
    public void destroy() { if (!destroyed) { interrupt(); controller.onDestroy(); destroyed=true; } }
    private void clearAnimationSpans() {
        Editable text=target==null?null:target.getText();
        if (text==null) return;
        for (Object span:text.getSpans(0,text.length(),Object.class))
            if (span instanceof DictationTextAnimator.FormingSpan || span instanceof DictationTextAnimator.PopSpan
                    || span instanceof DictationTextAnimator.DraftSpan || span instanceof DictationTextAnimator.ShimmerSpan)
                text.removeSpan(span);
    }
    private void release() {
        AndroidUtilities.cancelRunOnUIThread(tick);
        observe(false);
        if (focus && audioManager!=null && !Dictation.isSimulated()) audioManager.abandonAudioFocus(focusChanged);
        focus=false; audioManager=null; started=0;
        if (owner==this) owner=null;
    }
    private void error(int string) { Toast.makeText(ApplicationLoader.applicationContext,getString(string),Toast.LENGTH_SHORT).show(); }
    private void observe(boolean value) {
        if (observing==value) return;
        observing=value;
        NotificationCenter global=NotificationCenter.getGlobalInstance();
        for (int id:new int[]{NotificationCenter.didStartedCall,NotificationCenter.screenStateChanged}) {
            if (value) global.addObserver(this,id); else global.removeObserver(this,id);
        }
        for (int slot=0;slot<UserConfig.MAX_ACCOUNT_COUNT;slot++) {
            NotificationCenter center=NotificationCenter.getInstance(slot);
            if (value) center.addObserver(this,NotificationCenter.recordStarted); else center.removeObserver(this,NotificationCenter.recordStarted);
        }
    }
    @Override public void didReceivedNotification(int id,int account,Object... args) {
        if (id!=NotificationCenter.screenStateChanged || !ApplicationLoader.isScreenOn) interrupt();
    }
}
