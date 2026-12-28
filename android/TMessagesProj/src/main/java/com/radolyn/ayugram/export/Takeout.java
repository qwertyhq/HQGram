package com.radolyn.ayugram.export;

import org.telegram.tgnet.*;
import org.telegram.tgnet.TLRPC.*;
import org.telegram.messenger.*;
import java.io.*;
import java.util.ArrayList;
import java.util.concurrent.*;
import static com.radolyn.ayugram.export.TakeoutRequests.*;

final class Takeout {
    interface Progress { void waiting(int seconds); void offline(); }
    interface Sink { OutputStream open() throws IOException; }
    interface Reference { byte[] renew() throws Exception; }
    /** Telegram answered that it will not give this. */
    static final class Refused extends IOException {
        Refused(String reason) { super(reason); }
        boolean stale() { return getMessage() != null && getMessage().startsWith("FILE_REFERENCE_"); }
    }
    private static final int ATTEMPTS = 10;
    static final class Delay extends IOException {
        final int seconds;
        Delay(int seconds) { this.seconds = seconds; }
    }

    final int account;
    final long owner, dialog;
    final InputPeer peer;
    final ConnectionsManager network;
    final Progress progress;
    private long session;
    volatile boolean cancelled;

    Takeout(int account, long owner, long dialog, Progress progress) {
        this.account = account;
        this.owner = owner;
        this.dialog = dialog;
        this.progress = progress;
        network = ConnectionsManager.getInstance(account);
        peer = MessagesController.getInstance(account).getInputPeer(dialog);
    }

    void check() throws IOException {
        // A locked chat was opened with the passcode to start this; it closes again when the app is minimised.
        if (cancelled || owner <= 0 || UserConfig.getInstance(account).getClientUserId() != owner) throw new InterruptedIOException();
    }

    private void pause(int seconds, boolean finish) throws Exception {
        for (int i=0; i<Math.max(1,seconds); i++) {
            if (!finish) check();
            Thread.sleep(1000);
        }
    }

    private TLObject request(TLObject query, int dc, boolean finish) throws Exception {
        boolean download = query instanceof TL_upload_getFile;
        boolean once = finish || query instanceof TL_account_initTakeoutSession;
        int failures = 0;
        while (true) {
            if (!finish) check();
            if (owner != UserConfig.getInstance(account).getClientUserId()) throw new IOException();
            TLObject rpc = query;
            if (session != 0) {
                TL_invokeWithTakeout wrapper = new TL_invokeWithTakeout();
                wrapper.takeout_id = session;
                wrapper.query = query;
                rpc = wrapper;
            }
            ArrayBlockingQueue<Object> result = new ArrayBlockingQueue<>(1);
            int token = network.sendRequest(rpc,(response,error) -> {
                if (error != null) result.offer(error);
                else if (response instanceof TL_upload_file part) {
                    try {
                        byte[] bytes = new byte[part.bytes.limit()];
                        part.bytes.readBytes(bytes,true);
                        result.offer(bytes);
                    } catch (Exception failure) { result.offer(failure); }
                } else result.offer(response == null ? new IOException() : response);
            },null,null,ConnectionsManager.RequestFlagDoNotWaitFloodWait |
                    (download ? ConnectionsManager.RequestFlagForceDownload : 0),
                    dc == 0 ? ConnectionsManager.DEFAULT_DATACENTER_ID : dc,
                    download ? ConnectionsManager.ConnectionTypeDownload : ConnectionsManager.ConnectionTypeGeneric,true);
            Object value;
            long deadline = android.os.SystemClock.elapsedRealtime() + 120000;
            try {
                while ((value = result.poll(500,TimeUnit.MILLISECONDS)) == null) {
                    if (!finish && !(query instanceof TL_account_initTakeoutSession)) check();
                    if (android.os.SystemClock.elapsedRealtime() > deadline) break;
                }
            } catch (Exception stop) {
                network.cancelRequest(token,true);
                throw stop;
            }
            boolean lost = value == null;
            if (lost) network.cancelRequest(token,true);
            if (lost || value instanceof TL_error problem && ExportFormat.delay(problem.text) < 0 && ExportFormat.temporary(problem.code)) {
                if (once || ++failures > ATTEMPTS) throw new IOException();
                progress.offline();
                pause(Math.min(60,5*failures),false);
                continue;
            }
            if (value instanceof TL_error error) {
                int seconds = ExportFormat.delay(error.text);
                if (seconds < 0) throw new Refused(error.text);
                if (error.text.startsWith("TAKEOUT_INIT_DELAY_")) throw new Delay(seconds);
                if (!finish) progress.waiting(seconds);
                pause(seconds,finish);
                continue;
            }
            if (value instanceof byte[] bytes) return new Chunk(bytes);
            if (!(value instanceof TLObject data)) throw new IOException();
            return data;
        }
    }

    private static class Chunk extends TLObject {
        final byte[] data;
        Chunk(byte[] data) { this.data = data; }
    }

    void start(long limit) throws Exception {
        if (DialogObject.isEncryptedDialog(dialog) || peer == null || peer instanceof TL_inputPeerEmpty) throw new IOException();
        TL_account_initTakeoutSession init = new TL_account_initTakeoutSession();
        init.message_users = dialog > 0;
        init.message_chats = peer instanceof TL_inputPeerChat;
        init.message_megagroups = init.message_channels = peer instanceof TL_inputPeerChannel;
        init.files = limit > 0;
        init.file_max_size = limit;
        session = ((TL_account_takeout)request(init,0,false)).id;
    }

    void finish(boolean success) throws Exception {
        if (session == 0) return;
        TL_account_finishTakeoutSession end = new TL_account_finishTakeoutSession();
        end.success = success;
        if (!(request(end,0,true) instanceof TL_boolTrue)) throw new IOException();
        session = 0;
    }

    ArrayList<TL_messageRange> ranges() throws Exception {
        Vector<?> vector = (Vector<?>)request(new TL_messages_getSplitRanges(),0,false);
        ArrayList<TL_messageRange> result = new ArrayList<>();
        for (Object value : vector.objects) if (value instanceof TL_messageRange range) result.add(range);
        if (result.isEmpty()) {
            TL_messageRange range = new TL_messageRange();
            range.min_id = 1;
            range.max_id = Integer.MAX_VALUE;
            result.add(range);
        }
        if (peer instanceof TL_inputPeerChannel) return new ArrayList<>(result.subList(result.size()-1,result.size()));
        result.sort(java.util.Comparator.comparingInt(range -> range.min_id));
        return result;
    }

    /** A hundred messages from {@code next} on, the oldest first, as Telegram Desktop reads them. */
    messages_Messages page(TL_messageRange range, int next, int from) throws Exception {
        TL_messages_getHistory history = new TL_messages_getHistory();
        history.peer = peer;
        if (next == 0 && from != 0) history.offset_date = from;
        else history.offset_id = Math.max(1,next);
        history.limit = 100;
        history.add_offset = -100;
        TL_invokeWithMessagesRange wrapper = new TL_invokeWithMessagesRange();
        wrapper.range = range;
        wrapper.query = history;
        return (messages_Messages)request(wrapper,0,false);
    }

    /** The same message again: links to its files live only for some hours. */
    Message reload(int id) throws Exception {
        TLObject query;
        if (peer instanceof TL_inputPeerChannel) {
            TL_channels_getMessages get = new TL_channels_getMessages();
            get.channel = MessagesController.getInputChannel(peer);
            get.id.add(id);
            query = get;
        } else {
            TL_messages_getMessages get = new TL_messages_getMessages();
            get.id.add(id);
            query = get;
        }
        if (request(query,0,false) instanceof messages_Messages found)
            for (Message message : found.messages) if (message.id == id) return message;
        return null;
    }

    /** @return false when Telegram does not give the file; the sink is not opened then */
    boolean download(InputFileLocation location, Reference reference, int dc, long size, Sink sink) throws Exception {
        TL_upload_getFile get = new TL_upload_getFile();
        get.location = location;
        get.limit = 512 * 1024;
        OutputStream out = null;
        boolean renewed = false;
        while (get.offset < size) {
            check();
            byte[] data;
            try {
                data = request(get,dc,false) instanceof Chunk chunk ? chunk.data : new byte[0];
                if (data.length == 0) throw new Refused("empty");
            } catch (Refused refusal) {
                byte[] fresh = refusal.stale() && !renewed ? reference.renew() : null;
                if (fresh != null) {
                    renewed = true;
                    location.file_reference = fresh;
                    continue;
                }
                if (out == null) return false;
                throw refusal;
            }
            if (get.offset + data.length > size) throw new IOException();
            if (out == null) out = sink.open();
            out.write(data);
            get.offset += data.length;
            renewed = false;
        }
        return true;
    }
}
