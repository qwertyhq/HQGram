/*
 * Chat translation integration adapted from exteraGram's ChatTranslationBridge.
 * Copyright @exteraGram, 2022-2026. GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.translator;

import android.app.Dialog;
import android.content.SharedPreferences;
import com.radolyn.ayugram.ai.TranslationBridge;
import com.radolyn.ayugram.ui.AyuPaneDialogs;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Components.Bulletin;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.LocaleController.formatString;

/** UI-thread queue. Translations are saved only in Telegram's local message parameters. */
public final class ChatTranslation {
    private static final String KEY="hq_translation_service_";
    private static final Map<String,Queue> queues=new HashMap<>();
    private static final Map<Integer,Long> failures=new HashMap<>();
    /** How many times a message failed, and when it may be tried again. */
    private static final Map<String,long[]> failed=recent();
    /** The latest edit of a message. The chat may still hold an older copy of it for a moment. */
    private static final Map<String,Long> edits=Collections.synchronizedMap(recent());
    private static final Map<String,Pause> pauses=new HashMap<>();
    private ChatTranslation() {}
    private static <T> Map<String,T> recent() {
        return new LinkedHashMap<>() { protected boolean removeEldestEntry(Map.Entry<String,T> eldest) { return size()>300; } };
    }
    private static long owner(int slot) { return UserConfig.getInstance(slot).getClientUserId(); }
    private static SharedPreferences prefs(int slot) { return MessagesController.getMainSettings(slot); }
    public static boolean selected(int slot) { return !service(slot).isEmpty(); }
    private static String service(int slot) {
        String value=prefs(slot).getString(KEY+owner(slot),"");
        return Set.of("google","assistant").contains(value)?value:"";
    }
    private static String identity(int slot) {
        return "assistant".equals(service(slot))?"assistant/"+TranslationBridge.identity():service(slot);
    }
    private static String permission(int slot,long dialog) {
        try {
            byte[] data=MessageDigest.getInstance("SHA-256").digest(identity(slot).getBytes(StandardCharsets.UTF_8));
            StringBuilder id=new StringBuilder();for(byte b:data)id.append(String.format(Locale.ROOT,"%02x",b&255));
            return "hq_translation_consent_"+owner(slot)+"_"+dialog+"_"+id;
        }catch(Exception impossible){throw new IllegalStateException(impossible);}
    }
    public static boolean consented(int slot,long dialog) {
        return selected(slot) && (!"assistant".equals(service(slot)) || TranslationBridge.modelAvailable())
            && TranslationBridge.available(slot,dialog) && prefs(slot).getBoolean(permission(slot,dialog),false);
    }
    public static String title(int slot) {
        return switch(service(slot)) {
            case "google" -> "Google";
            case "assistant" -> getString(R.string.HqTranslateAssistant)+" · "+TranslationBridge.recipient();
            default -> getString(R.string.HqTranslateOff);
        };
    }
    public static void show(BaseFragment host) {
        if(host==null || host.getParentActivity()==null)return;
        int slot=host.getCurrentAccount();long owner=owner(slot);
        android.widget.LinearLayout rows=new android.widget.LinearLayout(host.getParentActivity());
        rows.setOrientation(android.widget.LinearLayout.VERTICAL);
        String[] names={getString(R.string.HqTranslateOff),"Google",getString(R.string.HqTranslateAssistant)};
        String current=service(slot);
        int selected="google".equals(current)?1:"assistant".equals(current)?2:0;
        android.widget.ScrollView scroll=new android.widget.ScrollView(host.getParentActivity());
        scroll.setFillViewport(true);
        scroll.addView(rows,new android.widget.ScrollView.LayoutParams(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(host.getParentActivity(),host.getResourceProvider())
            .setTitle(getString(R.string.HqTranslateTitle)).setView(scroll)
            .setNegativeButton(getString(R.string.Cancel),null).create();
        for (int n=0;n<names.length;n++) {
            final int index=n;
            org.telegram.ui.Cells.RadioCell cell=new org.telegram.ui.Cells.RadioCell(host.getParentActivity(),true,21,host.getResourceProvider());
            cell.setText(names[n],n==selected,n<names.length-1);
            cell.setBackground(Theme.getSelectorDrawable(false));
            cell.setOnClickListener(v->{
                if(owner==0 || owner!=owner(slot))return;
                if(index==2 && !TranslationBridge.modelAvailable()) {dialog.dismiss();notice(R.string.HqTranslateSignIn);return;}
                cancel(slot,0);
                MessagesController.getInstance(slot).getTranslateController().cancelAllTranslations();
                prefs(slot).edit().putString(KEY+owner,index==1?"google":index==2?"assistant":"").apply();
                NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.updateInterfaces,0);
                dialog.dismiss();
            });
            rows.addView(cell,new android.widget.LinearLayout.LayoutParams(-1,-2));
        }
        org.telegram.ui.Cells.TextInfoPrivacyCell info=new org.telegram.ui.Cells.TextInfoPrivacyCell(host.getParentActivity(),host.getResourceProvider());
        info.setText(getString(R.string.HqTranslateAssistant)+" · "+TranslationBridge.recipient());
        rows.addView(info,new android.widget.LinearLayout.LayoutParams(-1,-2));
        pane(host,dialog);
    }
    private static void pane(BaseFragment host,Dialog dialog) {
        Dialog shown=host.showDialog(dialog);
        if(shown!=null) {
            Runnable clear=AyuPaneDialogs.attach(host,shown);
            // BaseFragment owns this listener. Preserve its callback by clearing from the decor on detachment.
            shown.getWindow().getDecorView().addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener(){
                public void onViewAttachedToWindow(android.view.View view){}
                public void onViewDetachedFromWindow(android.view.View view){clear.run();view.removeOnAttachStateChangeListener(this);}
            });
        }
    }
    /** True means the toggle was deferred or denied. A successful confirmation repeats the native toggle. */
    public static boolean beforeEnable(int slot,long dialog,Runnable enable) {
        if(!selected(slot))return false;
        failed.keySet().removeIf(key->key.startsWith(key(slot,dialog)+"/"));
        if(consented(slot,dialog)) {if(paused(identity(slot))!=null)error(slot);return false;}
        if(!TranslationBridge.available(slot,dialog))return true;
        BaseFragment host=LaunchActivity.getLastFragment();
        if(host==null || host.getCurrentAccount()!=slot || host.getParentActivity()==null)return true;
        if("assistant".equals(service(slot)) && !TranslationBridge.modelAvailable()){notice(R.string.HqTranslateSignIn);return true;}
        long owner=owner(slot);String identity=identity(slot),permission=permission(slot,dialog);
        AlertDialog consent=new AlertDialog.Builder(host.getParentActivity(),host.getResourceProvider())
            .setTitle(getString(R.string.HqTranslateTitle)).setMessage(formatString(R.string.HqTranslateConsent,title(slot)))
            .setPositiveButton(getString(R.string.HqTranslateAllow),(d,i)->{
                if(owner!=owner(slot) || !identity.equals(identity(slot)) || !TranslationBridge.available(slot,dialog))return;
                prefs(slot).edit().putBoolean(permission,true).apply();enable.run();
            }).setNegativeButton(getString(R.string.Cancel),null).create();
        pane(host,consent);return true;
    }
    private static String key(int slot,long dialog) { return slot+"/"+dialog; }
    private static final class Item {
        final MessageObject source;final Consumer<TranslationDocument.Result> done;final String attempt;
        TranslationBridge.Job job;
        Item(MessageObject source,Consumer<TranslationDocument.Result> done,String attempt){this.source=source;this.done=done;this.attempt=attempt;}
        /** Tried again after 30 seconds, after 5 minutes and then no more, unless translation is turned on anew. */
        void failed(boolean forever) {
            long[] state=failed.computeIfAbsent(attempt,k->new long[2]);
            if(forever)state[0]=2;
            state[1]=++state[0]>2?Long.MAX_VALUE:android.os.SystemClock.elapsedRealtime()+(state[0]==1?30000:300000);
        }
    }
    /** The service itself does not answer. All chats leave it alone, then those that were waiting ask again. */
    private static final class Pause {
        final Map<String,Queue> waiting=new HashMap<>();
        int failures;long until;
        void resume() {
            if(android.os.SystemClock.elapsedRealtime()<until)return;
            List<Queue> queues=new ArrayList<>(waiting.values());waiting.clear();
            for(Queue queue:queues)if(queue.valid())NotificationCenter.getInstance(queue.slot).postNotificationName(NotificationCenter.dialogTranslate,queue.dialog,true);
        }
    }
    private static Pause paused(String identity) {
        Pause pause=pauses.get(identity);
        return pause!=null && android.os.SystemClock.elapsedRealtime()<pause.until?pause:null;
    }
    private static final class Queue {
        final int slot;final long dialog,owner;final String identity;
        final LinkedHashMap<Integer,Item> pending=new LinkedHashMap<>();
        final Map<Integer,Item> loading=new HashMap<>();
        final Runnable next=this::next;
        TranslationBridge.Task task;
        long asked;
        Queue(int slot,long dialog){this.slot=slot;this.dialog=dialog;owner=owner(slot);identity=identity(slot);}
        boolean valid(){return owner==owner(slot) && identity.equals(identity(slot)) && consented(slot,dialog)
            && MessagesController.getInstance(slot).getTranslateController().isTranslatingDialog(dialog);}
        void next() {
            if(task!=null)return;
            if(!valid()){cancel(slot,dialog);return;}
            Pause pause=paused(identity);
            if(pause!=null) {release();pause.waiting.put(key(slot,dialog),this);return;}
            if(!known()) {
                if(android.os.SystemClock.elapsedRealtime()-asked<10000)AndroidUtilities.runOnUIThread(next,250);else release();
                return;
            }
            boolean model="assistant".equals(service(slot));
            List<Item> batch=new ArrayList<>(),broken=new ArrayList<>();List<TranslationBridge.Job> jobs=new ArrayList<>();int texts=0,chars=0;
            Iterator<Item> iterator=pending.values().iterator();
            while(iterator.hasNext() && batch.size()<20) {
                Item item=iterator.next();
                try{if(item.job==null)item.job=new TranslationBridge.Job(item.source);}
                catch(RuntimeException impossible){iterator.remove();broken.add(item);continue;}
                // A message larger than one request goes alone and takes several.
                if(!batch.isEmpty() && (texts+item.job.texts>TranslationBridge.maxTexts(model) || chars+item.job.chars>TranslationBridge.maxChars(model)))break;
                iterator.remove();texts+=item.job.texts;chars+=item.job.chars;batch.add(item);jobs.add(item.job);
            }
            for(Item item:broken) {
                item.failed(true);loading.remove(item.source.getId(),item);
                NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.messageTranslating,item.source);
            }
            if(batch.isEmpty()){release();return;}
            // The assignment is posted because an all-literal request can complete synchronously.
            final boolean[] finished={false};
            TranslationBridge.Task started=TranslationBridge.translate(slot,dialog,jobs,
                MessagesController.getInstance(slot).getTranslateController().getDialogTranslateTo(dialog),model,outcome->{
                    finished[0]=true;task=null;
                    boolean active=valid(),refused=false,translated=false;
                    for(int i=0;i<batch.size();i++) {
                        Item item=batch.get(i);loading.remove(item.source.getId(),item);
                        boolean ready=active && outcome.results[i]!=null;
                        if(outcome.failed.contains(i)) {item.failed(false);refused=true;}
                        if(ready) {translated=true;item.done.accept(outcome.results[i]);}
                        NotificationCenter.getInstance(slot).postNotificationName(ready?NotificationCenter.messageTranslated:NotificationCenter.messageTranslating,item.source);
                    }
                    if(active && outcome.stopped) {stop(outcome.retryAfter);return;}
                    Pause over=translated && paused(identity)==null?pauses.remove(identity):null;
                    if(over!=null)over.resume();
                    if(refused)error(slot);
                    AndroidUtilities.runOnUIThread(next,100);
                });
            if(!finished[0])task=started;
        }
        /** Only the full profile says whether a private chat is protected, so nothing is sent before it. */
        boolean known() {
            MessagesController controller=MessagesController.getInstance(slot);
            if(dialog<0 || controller.getUserFull(dialog)!=null)return true;
            if(asked==0) {asked=android.os.SystemClock.elapsedRealtime();controller.loadFullUser(controller.getUser(dialog),0,false);}
            return false;
        }
        void stop(int retryAfter) {
            if(!pauses.containsKey(identity))error(slot);
            Pause pause=pauses.computeIfAbsent(identity,k->new Pause());
            // Without a connection the service was not even asked, so the pause stays short.
            if(!ApplicationLoader.isNetworkOnline())pause.failures=0;
            long wait=TranslationBatch.pause(++pause.failures,retryAfter)*1000L;
            pause.until=Math.max(pause.until,android.os.SystemClock.elapsedRealtime()+wait);
            if(pause.failures<=5)AndroidUtilities.runOnUIThread(pause::resume,wait);
            next();
        }
        void release() {
            MessageObject any=loading.isEmpty()?null:loading.values().iterator().next().source;
            queues.remove(key(slot,dialog),this);loading.clear();pending.clear();
            if(any!=null)NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.messageTranslating,any);
        }
    }
    public static void enqueue(int slot,MessageObject source,String language,Consumer<TranslationDocument.Result> done) {
        if(!consented(slot,source.getDialogId()) || !TranslationBridge.allowed(slot,source.getDialogId(),source.messageOwner)
            || source.currentAccount!=slot || source.scheduled || source.deleted || outdated(slot,source))return;
        String key=key(slot,source.getDialogId()),identity=identity(slot);
        String attempt=key+"/"+source.getId()+"/"+source.messageOwner.edit_date+"/"+language+"/"+identity;
        long[] state=failed.get(attempt);
        if(state!=null && state[1]>android.os.SystemClock.elapsedRealtime())return;
        Pause pause=paused(identity);
        if(pause!=null) {pause.waiting.put(key,new Queue(slot,source.getDialogId()));return;}
        Queue queue=queues.computeIfAbsent(key,k->new Queue(slot,source.getDialogId()));
        Item loading=queue.loading.get(source.getId());
        if(!queue.valid() || loading!=null && !outdated(slot,loading.source) || queue.pending.size()>=60)return;
        Item item=new Item(source,done,attempt);
        queue.loading.put(source.getId(),item);queue.pending.put(source.getId(),item);
        NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.messageTranslating,source);
        AndroidUtilities.cancelRunOnUIThread(queue.next);AndroidUtilities.runOnUIThread(queue.next,120);
    }
    private static long version(MessageObject source) {
        return (long)source.messageOwner.edit_date<<32 | Objects.hashCode(source.messageOwner.message)&0xffffffffL;
    }
    public static boolean outdated(int slot,MessageObject source) {
        Long edit=edits.get(key(slot,source.getDialogId())+"/"+source.getId());
        return edit!=null && (edit>>32>source.messageOwner.edit_date || edit>>32==source.messageOwner.edit_date && edit!=version(source));
    }
    /** Called before the open chat receives the new copy, so it is asked to look again a moment later. */
    public static void edited(int slot,MessageObject source) {
        if(!selected(slot))return;
        edits.put(key(slot,source.getDialogId())+"/"+source.getId(),version(source));
        AndroidUtilities.runOnUIThread(()->{
            if(consented(slot,source.getDialogId()) && !outdated(slot,source))
                NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.messageTranslated,source,false,true);
        },500);
    }
    public static boolean loading(int slot,MessageObject source) {
        if(source==null)return false;
        Queue queue=queues.get(key(slot,source.getDialogId()));return queue!=null && queue.loading.containsKey(source.getId());
    }
    public static void cancel(int slot,long dialog) {
        Iterator<Queue> iterator=queues.values().iterator();
        while(iterator.hasNext()) {
            Queue queue=iterator.next();if(queue.slot!=slot || dialog!=0 && queue.dialog!=dialog)continue;
            iterator.remove();AndroidUtilities.cancelRunOnUIThread(queue.next);
            if(queue.task!=null)queue.task.cancel();queue.loading.clear();queue.pending.clear();
        }
    }
    /** Translation runs by itself, so its failures are reported once a minute. An answer to a tap is always shown. */
    private static void error(int slot) {
        long now=android.os.SystemClock.elapsedRealtime();
        if(now-failures.getOrDefault(slot,-60000L)<60000)return;failures.put(slot,now);
        notice(R.string.HqTranslateFailed);
    }
    private static void notice(int string) {
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.showBulletin,Bulletin.TYPE_ERROR,getString(string));
    }
}
