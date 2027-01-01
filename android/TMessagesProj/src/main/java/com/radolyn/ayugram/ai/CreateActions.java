package com.radolyn.ayugram.ai;

import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tlgen.*;
import static org.telegram.messenger.NotificationCenter.*;

/** Confirmed creations use Telegram's sender and update handling. */
final class CreateActions extends TelegramActions {
    private static final Set<File> active=Collections.synchronizedSet(new HashSet<>());
    private final AtomicBoolean claimed=new AtomicBoolean();

    CreateActions(ChatTools tools) { super(tools); }

    /** At startup, discard only abandoned files from previously confirmed assistant uploads. */
    static void cleanupCache() {
        Utilities.globalQueue.postRunnable(()->{
            File root=new File(ApplicationLoader.applicationContext.getCacheDir(),"assistant-outgoing");
            synchronized (active) { cleanup(root,new HashSet<>(active)); }
        });
    }

    static boolean person(long id,long owner,boolean available,boolean bot,boolean deleted) {
        return id>0 && id!=owner && id!=777000 && available && !bot && !deleted;
    }

    static TLMethod_messages_createChat group(String title,List<TLGen_InputUser> users,int limit) {
        if (title==null || title.trim().isEmpty() || title.length()>128 || users==null
                || users.isEmpty() || users.size()>Math.min(30,limit)) throw new IllegalArgumentException();
        TLMethod_messages_createChat request=new TLMethod_messages_createChat();
        request.title=title;
        request.users.addAll(users);
        return request;
    }

    static Set<Long> missing(Set<Long> selected,List<TLGen_MissingInvitee> declined) {
        Set<Long> ids=new LinkedHashSet<>();
        if (declined!=null) for (TLGen_MissingInvitee user:declined)
            if (user!=null && selected.contains(user.user_id)) ids.add(user.user_id);
        return ids;
    }

    static TLRPC.TL_messageMediaPoll poll(String question,List<String> options,boolean anonymous,boolean several,int questionLimit,int answerLimit) {
        if (question==null || question.trim().isEmpty() || question.length()>questionLimit
                || options==null || options.size()<2 || options.size()>10) throw new IllegalArgumentException();
        Set<String> distinct=new HashSet<>();
        TLRPC.TL_messageMediaPoll media=new TLRPC.TL_messageMediaPoll();
        media.poll=new TLGen_Poll_poll();
        media.poll.creator=true;
        media.poll.public_voters=!anonymous;
        media.poll.multiple_choice=several;
        media.poll.question=new TLRPC.TL_textWithEntities();
        media.poll.question.text=question;
        for (String value:options) {
            if (value==null || value.trim().isEmpty() || value.length()>answerLimit || !distinct.add(value.trim()))
                throw new IllegalArgumentException();
            TLRPC.TL_pollAnswer answer=new TLRPC.TL_pollAnswer();
            answer.text=new TLRPC.TL_textWithEntities();
            answer.text.text=value;
            answer.option=new byte[]{(byte)(48+media.poll.answers.size())};
            media.poll.answers.add(answer);
        }
        media.results=new TLGen_PollResults_pollResults();
        return media;
    }

    static String files(List<Attachment> list) {
        if (list==null || list.isEmpty() || list.size()>Attachment.MAX_COUNT) return "invalid attachments";
        Set<Attachment> unique=Collections.newSetFromMap(new IdentityHashMap<>());
        long size=0;
        for (Attachment file:list) {
            if (file==null || !unique.add(file)) return "invalid attachments";
            if (!file.attached()) return "changed";
            size+=file.bytes.length;
            if (file.bytes.length>Attachment.MAX_FILE || size>Attachment.MAX_TOTAL) return "attachment limit";
            if (!("photo".equals(file.kind) || "file".equals(file.kind)) || file.mime==null || file.name==null)
                return "invalid attachments";
        }
        return null;
    }

    String validate(Action x,boolean repeat) {
        if ("create_group".equals(x.kind)) {
            if (x.text==null || x.text.trim().isEmpty() || x.text.length()>128 || x.selected.isEmpty()
                    || x.selected.size()>Math.min(30,Math.max(0,mc.maxGroupCount-1)) || !x.peers.containsAll(x.selected)) return "invalid group";
            for (long id:x.selected) {
                TLGen_User user=mc.getUser(id);
                if (!person(id,owner,tools.available(id),user==null || user.bot,user==null || user.deleted)) return "unavailable";
            }
            return null;
        }
        if (!tools.available(x.dialog)) return "unavailable";
        if ("create_poll".equals(x.kind)) {
            TLGen_Chat chat=x.dialog<0?mc.getChat(-x.dialog):null;
            TLGen_User user=x.dialog>0?mc.getUser(x.dialog):null;
            if (chat==null?user==null || !user.bot && user.id!=owner:!ChatObject.canSendPolls(chat)) return "cannot send poll";
            if (ChatObject.isChannelAndNotMegaGroup(chat) && !x.anonymous) return "public poll";
            if (x.options.size()>Math.min(10,mc.config.pollAnswersMax.get())) return "invalid poll";
            try { poll(x.text,x.options,x.anonymous,x.several,mc.config.pollQuestionLengthMax.get(),mc.config.pollAnswerLengthMax.get()); }
            catch (RuntimeException invalid) { return "invalid poll"; }
            return null;
        }
        if (!"send_message".equals(x.kind)) return "invalid action";
        String invalid=files(x.files);
        if (invalid!=null) return invalid;
        if (x.dialog<0) {
            TLGen_Chat chat=mc.getChat(-x.dialog);
            if (chat.slowmode_enabled && !ChatObject.hasAdminRights(chat)
                    && x.files.size()+(x.text.length()>mc.maxCaptionLength?1:0)>1) return "slow mode";
            for (Attachment file:x.files)
                if ("photo".equals(file.kind)?!ChatObject.canSendPhoto(chat):!ChatObject.canSendDocument(chat)) return "cannot send media";
        }
        return null;
    }

    void perform(Action x,Consumer<String> done) {
        if (!claimed.compareAndSet(false,true)) return;
        if (x.state!=Action.State.RUNNING) { done.accept("changed"); return; }
        String invalid=validate(x,true);
        if (invalid!=null) { done.accept(invalid); return; }
        if ("create_group".equals(x.kind)) { createGroup(x,done); return; }
        if ("create_poll".equals(x.kind)) {
            SendMessagesHelper.SendMessageParams params=SendMessagesHelper.SendMessageParams.of(
                poll(x.text,x.options,x.anonymous,x.several,mc.config.pollQuestionLengthMax.get(),mc.config.pollAnswerLengthMax.get()),
                x.dialog,null,null,null,null,true,x.date,0);
            send(x,List.of(params),null,done);
            return;
        }
        prepareFiles(x,done);
    }

    private void createGroup(Action x,Consumer<String> done) {
        ArrayList<TLGen_InputUser> people=new ArrayList<>();
        for (long id:x.selected) people.add(mc.getInputUser(mc.getUser(id)));
        TLMethod_messages_createChat request=group(x.text,people,Math.min(30,mc.maxGroupCount-1));
        Set<Long> selected=new LinkedHashSet<>(x.selected);
        // Same request and update processing as MessagesController.createChat, preserving invite results.
        tools.host.getConnectionsManager().sendRequest(request,(response,error)->{
            if (!(response instanceof TLGen_messages_InvitedUsers result) || result.updates==null) {
                AndroidUtilities.runOnUIThread(()->done.accept("cannot create"));
                return;
            }
            mc.processUpdates(result.updates,false);
            AndroidUtilities.runOnUIThread(()->{
                mc.putUsers(result.updates.users,false);
                mc.putChats(result.updates.chats,false);
                if (result.updates.chats==null || result.updates.chats.isEmpty()) { done.accept("unknown"); return; }
                x.dialog=-result.updates.chats.get(0).id;
                x.excluded.addAll(missing(selected,result.missing_invitees));
                done.accept(null);
            });
        },ConnectionsManager.RequestFlagFailOnServerErrors);
    }

    private void prepareFiles(Action x,Consumer<String> done) {
        // Native media uploads need paths. These private cache copies exist only after confirmation.
        List<Attachment> files=new ArrayList<>(x.files);
        File root=new File(ApplicationLoader.applicationContext.getCacheDir(),"assistant-outgoing");
        File directory=new File(root,UUID.randomUUID().toString());
        synchronized (active) {
            cleanup(root,new HashSet<>(active));
            active.add(directory);
        }
        Utilities.globalQueue.postRunnable(()->{
            ArrayList<SendMessagesHelper.SendMessageParams> prepared=new ArrayList<>();
            try {
                if (!directory.mkdirs()) throw new IOException();
                if (x.state!=Action.State.RUNNING || validate(x,true)!=null) throw new IOException();
                MessageObject reply=x.sources.isEmpty()?null:new MessageObject(slot,x.sources.get(0).message,false,false);
                boolean separate=x.text.length()>mc.maxCaptionLength;
                if (separate) prepared.add(SendMessagesHelper.SendMessageParams.of(x.text,x.dialog,reply,null,null,false,null,null,null,true,x.date,0,null,false));
                for (int i=0;i<files.size();i++) {
                    Attachment attachment=files.get(i);
                    if (x.state!=Action.State.RUNNING || !attachment.attached()) throw new IOException();
                    File path=new File(directory,i+"-"+Attachment.clean(attachment.name));
                    try (FileOutputStream stream=new FileOutputStream(path)) { stream.write(attachment.bytes); }
                    String caption=!separate && i==0?x.text:"";
                    if ("photo".equals(attachment.kind)) {
                        TLRPC.TL_photo photo=tools.host.getSendMessagesHelper().generatePhotoSizes(path.toString(),null);
                        if (photo==null) throw new IOException();
                        prepared.add(SendMessagesHelper.SendMessageParams.of(photo,path.toString(),x.dialog,reply,null,caption,null,null,null,true,x.date,0,0,null,false));
                    } else {
                        TLRPC.TL_document document=new TLRPC.TL_document();
                        document.file_reference=new byte[0];
                        document.date=now();
                        document.size=attachment.bytes.length;
                        document.mime_type=attachment.mime;
                        TLRPC.TL_documentAttributeFilename filename=new TLRPC.TL_documentAttributeFilename();
                        filename.file_name=Attachment.clean(attachment.name);
                        document.attributes.add(filename);
                        prepared.add(SendMessagesHelper.SendMessageParams.of(document,null,path.toString(),x.dialog,reply,null,caption,null,null,null,true,x.date,0,0,null,null,false));
                    }
                }
                AndroidUtilities.runOnUIThread(()->send(x,prepared,directory,done));
            } catch (IOException|RuntimeException failure) {
                release(directory);
                AndroidUtilities.runOnUIThread(()->done.accept("cannot prepare media"));
            }
        });
    }

    private void send(Action x,List<SendMessagesHelper.SendMessageParams> prepared,File directory,Consumer<String> done) {
        String invalid=x.state==Action.State.RUNNING?check(x,true):"changed";
        if (invalid==null) invalid=validate(x,true);
        if (invalid!=null) { release(directory); done.accept(invalid); return; }
        Receipt receipt=new Receipt(x.dialog,directory,done);
        receipt.start();
        for (SendMessagesHelper.SendMessageParams params:prepared) {
            int before=tools.host.getUserConfig().lastSendMessageId;
            try { tools.host.getSendMessagesHelper().sendMessage(params); }
            catch (RuntimeException failure) { receipt.finish("send failed"); return; }
            int after=tools.host.getUserConfig().lastSendMessageId;
            if (before-after!=1) { receipt.finish("unknown"); return; }
            receipt.uploads.pending.add(before);
        }
    }

    static final class Uploads {
        final Set<Integer> pending=new HashSet<>();
        boolean failed;
        boolean receive(Object id,boolean error) {
            if (!pending.remove(id)) return false;
            failed|=error;
            return pending.isEmpty();
        }
    }

    private final class Receipt implements NotificationCenter.NotificationCenterDelegate {
        final long dialog;
        final File directory;
        final Uploads uploads=new Uploads();
        final NotificationCenter center=NotificationCenter.getInstance(slot);
        final Runnable timeout=()->finish("unknown");
        Consumer<String> callback;
        Receipt(long dialog,File directory,Consumer<String> done) { this.dialog=dialog;this.directory=directory;callback=done; }
        void start() {
            center.addObserver(this,messageReceivedByServer);
            center.addObserver(this,messageSendError);
            AndroidUtilities.runOnUIThread(timeout,300000);
        }
        @Override public void didReceivedNotification(int id,int account,Object... args) {
            if (account!=slot || args.length==0) return;
            if (id!=messageSendError && (args.length<4 || !Long.valueOf(dialog).equals(args[3]))) return;
            if (uploads.receive(args[0],id==messageSendError)) {
                release(directory);
                finish(uploads.failed?"send failed":null);
            }
        }
        void finish(String reason) {
            if (callback==null) return;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            center.removeObserver(this,messageReceivedByServer);
            center.removeObserver(this,messageSendError);
            Consumer<String> result=callback;
            callback=null;
            // Unknown sends remain protected by active until process restart.
            result.accept(reason);
        }
    }

    private static void release(File directory) {
        if (directory==null) return;
        synchronized (active) { remove(directory); active.remove(directory); }
    }

    /** Only our UUID cache directories are eligible, and active uploads survive a second action. */
    static void cleanup(File root,Set<File> uploading) {
        File[] children=root.listFiles();
        if (children==null) return;
        for (File file:children)
            if (file.getName().matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") && !uploading.contains(file)) remove(file);
    }

    private static void remove(File file) {
        try {
            if (file.isDirectory() && file.getCanonicalFile().equals(new File(file.getParentFile().getCanonicalFile(),file.getName()))) {
                File[] children=file.listFiles();
                if (children!=null) for (File child:children) remove(child);
            }
            file.delete();
        } catch (IOException ignored) { }
    }
}
