package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.telegram.messenger.*;
import org.telegram.messenger.MessagesController.DialogFilter;
import org.telegram.tgnet.TLRPC;

/** A confirmed batch keeps each folder's receipt and native, checked undo separately. */
final class FolderBatch {
    static final class Entry {
        final Set<Long> included;
        final boolean unavailable;
        Entry(Collection<Long> included,boolean unavailable) {
            this.included=new HashSet<>(included);
            this.unavailable=unavailable;
        }
    }

    interface Backend {
        int count();
        int maximum();
        int chatMaximum();
        boolean available(long dialog);
        Entry find(String name);
        String check(Action row,boolean repeat);
        void change(Action row,Consumer<String> done);
    }

    private final Backend backend;
    private final AtomicBoolean claimed=new AtomicBoolean();
    Runnable progress=()->{};

    FolderBatch(ChatTools tools) {
        this(new Backend() {
            final ChatChanges changes=new ChatChanges(tools);
            public int count() { return (int)tools.mc.getDialogFilters().stream().filter(f->f.id!=0).count(); }
            public int maximum() {
                return (tools.host.getUserConfig().isPremium()?tools.mc.config.dialogFiltersLimitPremium:tools.mc.config.dialogFiltersLimitDefault).get();
            }
            public int chatMaximum() {
                return (tools.host.getUserConfig().isPremium()?tools.mc.config.dialogFiltersChatsLimitPremium:tools.mc.config.dialogFiltersChatsLimitDefault).get();
            }
            public boolean available(long dialog) { return tools.available(dialog) && tools.mc.getDialog(dialog)!=null; }
            public Entry find(String name) {
                DialogFilter f=FolderBatch.find(tools,name);
                return f==null?null:new Entry(f.alwaysShow,f.locked || f.isChatlist());
            }
            public String check(Action row,boolean repeat) { return changes.validate(row,repeat); }
            public void change(Action row,Consumer<String> done) { changes.change(row,done); }
        });
    }

    FolderBatch(Backend backend) { this.backend=Objects.requireNonNull(backend); }

    static void parse(Action x,JsonObject args,Conversation conversation,long owner) {
        JsonArray folders=args.getAsJsonArray("folders");
        if (folders==null || folders.isEmpty() || folders.size()>10) throw new IllegalArgumentException();
        List<Action> rows=new ArrayList<>();
        Set<String> names=new HashSet<>();
        for (JsonElement element:folders) {
            JsonObject item=element.getAsJsonObject();
            Action row=new Action();
            row.kind="add_to_folder";
            row.folder=Conversation.text(Http.str(item,"name"));
            row.emoji=Http.str(item,"emoji");
            if (row.folder.isEmpty() || row.folder.length()>64 || !names.add(row.folder.toLowerCase(Locale.ROOT)) || !emoji(row.emoji))
                throw new IllegalArgumentException();
            JsonArray chats=item.getAsJsonArray("chats");
            if (chats==null || chats.isEmpty() || chats.size()>5000) throw new IllegalArgumentException();
            for (JsonElement label:chats) row.peers.add(Action.peer(conversation,label.getAsString(),owner));
            row.selected.addAll(row.peers);
            rows.add(row);
        }
        x.kind="arrange_folders";
        x.folders.clear();
        x.folders.addAll(rows);
    }

    private static boolean emoji(String value) {
        if (value==null || value.isEmpty()) return true;
        if (value.length()>32) return false;
        if (EmojiData.emojiAliasMap.containsKey(value)) return true;
        for (String[] page:EmojiData.data) for (String item:page) if (value.equals(item)) return true;
        return false;
    }

    /** Counts the whole plan before any request, including the union with existing explicit peers. */
    String validate(Action x,boolean repeat) {
        if (!"arrange_folders".equals(x.kind) || x.folders==null || x.folders.isEmpty() || x.folders.size()>10) return "invalid folders";
        Set<String> names=new HashSet<>();
        int adding=0,enabled=0;
        x.overflow=0;
        for (Action row:x.folders) {
            row.overflow=0;
            if (!row.enabled) continue;
            enabled++;
            if (!"add_to_folder".equals(row.kind) || !row.waiting()) return "changed";
            if (!names.add(row.folder.toLowerCase(Locale.ROOT))) return "duplicate folder";
            if (!emoji(row.emoji)) return "invalid emoji";
            if (!ChatChangePolicy.selection(row.peers,row.selected,true,5000)) return "invalid selection";
            for (long d:row.selected) if (!backend.available(d)) return "unavailable";
            Entry existing;
            try { existing=backend.find(row.folder); }
            catch (IllegalArgumentException duplicate) { return "ambiguous folder"; }
            if (existing!=null && existing.unavailable) return "folder unavailable";
            if (existing==null && !ChatChangePolicy.name(row.folder)) return "invalid name";
            if (existing==null) adding++;
            Set<Long> combined=new HashSet<>(existing==null?Collections.emptySet():existing.included);
            combined.addAll(row.selected);
            int excess=combined.size()-backend.chatMaximum();
            row.overflow=Math.max(0,excess);
            if (excess>0) {
                x.overflow+=excess;
                if (repeat) return "chat limit "+excess;
            }
        }
        if (enabled==0) return "empty selection";
        long overflow=(long)backend.count()+adding-backend.maximum();
        if (overflow>0) return "folder limit "+overflow;
        for (Action row:x.folders) if (row.enabled && (repeat || row.overflow==0)) {
            String failure=backend.check(row,repeat);
            if (failure!=null) return failure;
        }
        return null;
    }

    void perform(Action x,Consumer<String> done) {
        if (x.state!=Action.State.RUNNING || !claimed.compareAndSet(false,true)) { done.accept("changed"); return; }
        String invalid=validate(x,true);
        if (invalid!=null) { done.accept(invalid); return; }
        x.count=0;
        List<Consumer<Consumer<String>>> undos=new ArrayList<>();
        next(x,0,undos,done);
    }

    private void next(Action x,int index,List<Consumer<Consumer<String>>> undos,Consumer<String> done) {
        if (x.state!=Action.State.RUNNING) { done.accept("changed"); return; }
        while (index<x.folders.size() && !x.folders.get(index).enabled) {
            x.folders.get(index).skip();
            index++;
        }
        if (index==x.folders.size()) { done.accept(null); return; }
        Action row=x.folders.get(index);
        if (!row.begin()) { done.accept("changed"); return; }
        progress.run();
        int after=index+1;
        AtomicBoolean delivered=new AtomicBoolean();
        backend.change(row,error->{
            if (!delivered.compareAndSet(false,true)) return;
            row.finish(error);
            if (error==null) {
                x.count++;
                if (row.undo!=null) undos.add(row.undo);
                offerUndo(x,undos);
            }
            progress.run();
            if (error==null) next(x,after,undos,done);
            else {
                for (int n=after;n<x.folders.size();n++) x.folders.get(n).skip();
                done.accept(error);
            }
        });
    }

    private static void offerUndo(Action x,List<Consumer<Consumer<String>>> actions) {
        if (actions.isEmpty()) return;
        List<Consumer<Consumer<String>>> reverse=new ArrayList<>(actions);
        Collections.reverse(reverse);
        AtomicBoolean used=new AtomicBoolean();
        x.undo=done->{
            if (!used.compareAndSet(false,true)) { done.accept("changed"); return; }
            undo(reverse,0,done);
        };
    }

    private static void undo(List<Consumer<Consumer<String>>> actions,int index,Consumer<String> done) {
        if (index==actions.size()) { done.accept(null); return; }
        AtomicBoolean delivered=new AtomicBoolean();
        actions.get(index).accept(error->{
            if (!delivered.compareAndSet(false,true)) return;
            if (error!=null) done.accept(error);
            else undo(actions,index+1,done);
        });
    }

    static DialogFilter find(ChatTools tools,String name) {
        DialogFilter found=null;
        for (DialogFilter folder:tools.mc.getDialogFilters()) {
            if (folder.id==0 || folder.name==null || !ChatChangePolicy.matches(folder.name,name)) continue;
            if (found!=null) throw new IllegalArgumentException();
            found=folder;
        }
        return found;
    }

    /** Folder metadata contains counts only for chats allowed by the same reading policy. */
    static void state(ChatTools tools,java.util.function.BooleanSupplier live,java.util.function.Consumer<JsonArray> done) {
        List<DialogFilter> filters=new ArrayList<>(tools.mc.getDialogFilters());
        filters.removeIf(f->f.id<=1 || f.locked);
        int[][] counts=new int[filters.size()][3];
        Slices.each(tools.mc.getAllDialogs(),live,dialog->{
            if (!tools.available(dialog.id)) return;
            for (int i=0;i<counts.length;i++) {
                if (!filters.get(i).includesDialog(tools.host.getAccountInstance(),dialog.id,dialog)) continue;
                counts[i][0]++;
                counts[i][1]+=Math.max(0,dialog.unread_count);
                if (dialog.unread_count>0 || dialog.unread_mark) counts[i][2]++;
            }
        },()->{
            JsonArray folders=new JsonArray();
            for (int i=0;i<counts.length;i++) {
                DialogFilter f=filters.get(i);
                JsonObject row=new JsonObject();
                row.addProperty("name",Conversation.safe(f.name==null?"":f.name));
                row.addProperty("chats",counts[i][0]);
                row.addProperty("unread",counts[i][1]);
                row.addProperty("unread_chats",counts[i][2]);
                row.addProperty("shared",f.isChatlist());
                folders.add(row);
            }
            done.accept(folders);
        });
    }
}
