package com.radolyn.ayugram.ai;

import com.google.gson.Gson;
import java.util.*;
import java.util.function.Consumer;
import org.telegram.messenger.*;
import org.telegram.messenger.MessagesController.DialogFilter;
import org.telegram.tlgen.*;
import org.telegram.ui.FilterCreateActivity;
import com.radolyn.ayugram.folders.FolderRoles;
import com.radolyn.ayugram.ghost.AyuGhost;
import com.radolyn.ayugram.ghost.AyuExclusions;

/** An in-memory plan guards both the confirmation and the undo against intervening changes. */
final class ChatChanges extends TelegramActions {
    ChatChanges(ChatTools t) { super(t); }

    static final class Plan {
        final String kind,folder,newName;
        final boolean everyone;
        final Set<Long> peers;
        final Map<Long,String> before=new HashMap<>();
        final Map<Long,Boolean> revoke=new HashMap<>();
        final Map<Integer,String> pins=new HashMap<>();
        String filter;
        int folderId;
        Plan(Action x) {
            kind=x.kind;folder=x.folder;newName=x.newName;everyone=x.everyone;
            peers=new LinkedHashSet<>(x.peers);
        }
        boolean same(Action x) {
            return kind.equals(x.kind) && Objects.equals(folder,x.folder) && Objects.equals(newName,x.newName)
                && everyone==x.everyone && peers.equals(x.peers);
        }
    }

    private DialogFilter find(String name) {
        DialogFilter found=null;
        for (DialogFilter f:mc.getDialogFilters()) if (f.id!=0 && ChatChangePolicy.matches(f.name,name)) {
            if (found!=null) throw new IllegalArgumentException();
            found=f;
        }
        return found;
    }

    private boolean premium() { return tools.host.getUserConfig().isPremium(); }
    private int folderLimit() { return (premium()?mc.config.dialogFiltersLimitPremium:mc.config.dialogFiltersLimitDefault).get(); }
    private int chatLimit() { return (premium()?mc.config.dialogFiltersChatsLimitPremium:mc.config.dialogFiltersChatsLimitDefault).get(); }
    private int filterCount() { return (int)mc.getDialogFilters().stream().filter(f->f.id!=0).count(); }
    private boolean ownerAlive() { return owner!=0 && owner==tools.host.getUserConfig().getClientUserId(); }
    private boolean current(long d) { return ownerAlive() && tools.available(d) && mc.getDialog(d)!=null; }
    private boolean folderAction(Action x) {
        return ChatChangePolicy.managedFolder(x.kind) || x.kind.equals("add_to_folder") || x.kind.equals("remove_from_folder");
    }

    String validate(Action x,boolean repeat) {
        if (!ownerAlive()) return "unavailable";
        boolean managed=ChatChangePolicy.managedFolder(x.kind),removal=ChatChangePolicy.removal(x.kind);
        if (!managed && !ChatChangePolicy.selection(x.peers,x.selected,repeat,removal?30:x.kind.equals("add_to_folder")?5000:200)) return "invalid selection";
        Plan plan=repeat?x.changes:new Plan(x);
        if (plan==null || !plan.same(x)) return "changed";
        Set<Long> checked=repeat?x.selected:x.peers;
        Set<Long> localOnly=new HashSet<>();
        for (long d:checked) {
            if (!current(d)) return "unavailable";
            TLGen_Chat group=d<0?mc.getChat(-d):null;
            if (x.kind.endsWith("archive") && (d==owner || mc.isPromoDialog(d,false))) return "cannot archive";
            if (removal) {
                String error=ChatChangePolicy.removal(x.kind,d==owner,d==777000,group!=null,group!=null && group.creator,
                    group==null || !ChatObject.isNotInChat(group));
                if (error!=null) return error;
                boolean revoke=canRevoke(x,d);
                if (!revoke) localOnly.add(d);
                if (repeat && !Objects.equals(plan.revoke.get(d),revoke)) return "changed";
                if (!repeat) plan.revoke.put(d,revoke);
            }
            String state=state(x.kind,d);
            if (repeat && !Objects.equals(plan.before.get(d),state)) return "changed";
            if (!repeat) plan.before.put(d,state);
        }
        if (x.kind.equals("pin")) {
            Map<Integer,Integer> adding=new HashMap<>();
            for (long d:checked) {
                TLGen_Dialog dialog=mc.getDialog(d);
                if (!dialog.pinned) adding.merge(dialog.folder_id,1,Integer::sum);
            }
            for (Map.Entry<Integer,Integer> part:adding.entrySet()) {
                int folder=part.getKey();
                int count=0;
                for (TLGen_Dialog d:mc.getDialogs(folder))
                    if (d.pinned && !(d instanceof TLGen_Dialog_dialogFolder) && !DialogObject.isEncryptedDialog(d.id)) count++;
                int max=folder==0?(premium()?mc.config.maxPinnedDialogsCountPremium:mc.config.maxPinnedDialogsCountDefault).get():
                    premium()?mc.maxFolderPinnedDialogsCountPremium:mc.maxFolderPinnedDialogsCountDefault;
                if (!ChatChangePolicy.pins(count,part.getValue(),max)) return "pin limit";
            }
        }
        if (x.kind.equals("pin") || x.kind.equals("unpin")) for (long d:checked) {
            int folder=mc.getDialog(d).folder_id;
            String layout=pins(folder);
            if (repeat && !Objects.equals(plan.pins.get(folder),layout)) return "changed";
            if (!repeat) plan.pins.put(folder,layout);
        }
        if (folderAction(x)) {
            String error=validateFolder(x,plan,repeat);
            if (error!=null) return error;
        }
        if (removal) {
            x.localOnly.clear(); x.localOnly.addAll(localOnly);
            x.local=localOnly.size();
        }
        if (!repeat) x.changes=plan;
        return null;
    }

    boolean refreshPersonal(Action x) {
        if (x.changes==null || !x.kind.equals("clear_history") && !x.kind.equals("delete_chat")) return false;
        x.arrived.clear();
        for (long d:x.selected) if (d>0 && current(d) && x.changes.peers.contains(d)) {
            String state=state(x.kind,d);
            if (!state.equals(x.changes.before.get(d))) {
                x.changes.before.put(d,state);
                x.arrived.add(d);
            }
        }
        return !x.arrived.isEmpty();
    }

    private boolean canRevoke(Action x,long d) {
        if (!(x.kind.equals("clear_history") || x.kind.equals("delete_chat"))) return false;
        TLGen_User user=d>0?mc.getUser(d):null;
        TLGen_Chat group=d<0?mc.getChat(-d):null;
        TLGen_ChatFull full=d<0?mc.getChatFull(-d):null;
        return ChatChangePolicy.revoke(x.everyone,user!=null,user!=null && (user.bot || user.deleted),
            ChatObject.isChannel(group),mc.canRevokePmInbox,mc.revokeTimePmLimit,
            x.kind.equals("clear_history") && full!=null && full.can_delete_channel);
    }

    private String validateFolder(Action x,Plan plan,boolean repeat) {
        if (x.kind.equals("folder_rename") && !ChatChangePolicy.name(x.newName)) return "invalid name";
        DialogFilter f;
        try { f=find(x.folder); }
        catch (IllegalArgumentException duplicate) { return "ambiguous folder"; }
        if (f==null && !ChatChangePolicy.name(x.folder)) return "invalid name";
        boolean create=x.kind.equals("folder_create") || x.kind.equals("add_to_folder") && f==null;
        if (x.kind.equals("folder_create") && f!=null) return "folder exists";
        if (!create && f==null) return "folder unavailable";
        if (f!=null && (f.locked || f.isChatlist())) return "folder unavailable";
        if (x.kind.equals("folder_rename")) {
            DialogFilter collision;
            try { collision=find(x.newName); }
            catch (IllegalArgumentException duplicate) { return "ambiguous folder"; }
            if (collision!=null && collision!=f) return "folder exists";
        }
        Set<Long> combined=new HashSet<>(f==null?Collections.emptyList():f.alwaysShow);
        if (x.kind.equals("add_to_folder")) combined.addAll(x.selected);
        if (x.kind.equals("remove_from_folder")) combined.removeAll(x.selected);
        if (!ChatChangePolicy.folder(!create,false,filterCount(),folderLimit(),
                x.kind.equals("add_to_folder")?combined.size():0,chatLimit()))
            return create && filterCount()>=folderLimit()?"folder limit":"chat limit";
        int id=f==null?0:f.id;
        String before=f==null?null:snapshot(f);
        if (repeat && (plan.folderId!=id || !Objects.equals(plan.filter,before))) return "changed";
        if (!repeat) { plan.folderId=id;plan.filter=before; }
        x.folderId=id;x.creating=create;
        return null;
    }

    private String state(String kind,long d) {
        TLGen_Dialog dialog=mc.getDialog(d);
        if (dialog==null) return "gone";
        TLGen_Chat group=d<0?mc.getChat(-d):null;
        String access=group==null?"person":group.id+":"+group.creator+":"+group.left+":"+group.kicked;
        return access+switch (kind) {
            case "pin","unpin","archive","unarchive" -> "/"+dialog.folder_id+":"+dialog.pinned+":"+dialog.pinnedNum;
            case "mute","unmute" -> {
                var prefs=MessagesController.getNotificationsSettings(slot);
                String suffix=NotificationsController.getSharedPrefKey(d,0);
                yield "/"+prefs.getInt("notify2_"+suffix,-1)+":"+prefs.getInt("notifyuntil_"+suffix,0);
            }
            case "ghost_on","ghost_off" -> "/"+ghost(d);
            case "block","unblock" -> "/"+(mc.blockePeers.indexOfKey(d)>=0);
            default -> ChatChangePolicy.stamp(kind,d>0,dialog.unread_mark,dialog.top_message);
        };
    }

    private String ghost(long d) {
        return AyuExclusions.get(slot,d,AyuExclusions.READ)+":"+AyuExclusions.get(slot,d,AyuExclusions.TYPING)+":"+
            AyuExclusions.get(slot,d,AyuExclusions.STORY);
    }

    private String pins(int folder) {
        TreeMap<Long,Integer> result=new TreeMap<>();
        for (TLGen_Dialog d:mc.getDialogs(folder)) if (d.pinned) result.put(d.id,d.pinnedNum);
        return result.toString();
    }

    void change(Action x,Consumer<String> done) {
        String invalid=validate(x,true);
        if (invalid!=null) { done.accept(invalid); return; }
        if (folderAction(x)) { folder(x,done); return; }
        if (ChatChangePolicy.removal(x.kind)) { remove(x,done); return; }
        ChatChangePolicy.Undo undo=new ChatChangePolicy.Undo();
        Map<Long,int[]> oldPins=new LinkedHashMap<>();
        Set<Integer> pinFolders=new HashSet<>(),archiveFolders=new HashSet<>();
        String failure=null;
        changes:
        for (long d:x.selected) {
            TLGen_Dialog dialog=mc.getDialog(d);
            switch (x.kind) {
                case "mark_read" -> {
                    if (mc.isForum(d)) {
                        mc.markAllTopicsAsRead(d);
                        var topics=mc.getTopicsController().getTopics(-d);
                        if (topics!=null) for (var topic:topics)
                            AyuGhost.markRead(slot,d,topic.top_message,dialog.last_message_date,topic.id);
                    }
                    mc.markMentionsAsRead(d,0);
                    mc.markDialogAsRead(d,dialog.top_message,dialog.top_message,dialog.last_message_date,false,0,0,true,0);
                    AyuGhost.markRead(slot,d,dialog.top_message,dialog.last_message_date,0);
                }
                case "mark_unread" -> {
                    boolean old=dialog.unread_mark;
                    if (old) continue;
                    mc.markDialogAsUnread(d,null,0);
                    String after=state(x.kind,d);
                    undo.add(()->current(d) && after.equals(state(x.kind,d)),()->clearUnreadMark(d));
                }
                case "pin","unpin" -> {
                    boolean pin=x.kind.equals("pin");
                    if (dialog.pinned==pin) continue;
                    oldPins.put(d,new int[]{dialog.folder_id,dialog.pinned?1:0,dialog.pinnedNum});
                    if (!mc.pinDialog(d,pin,null,0)) { oldPins.remove(d); failure="pin failed"; break changes; }
                    pinFolders.add(dialog.folder_id);
                }
                case "archive","unarchive" -> {
                    int old=dialog.folder_id,pin=dialog.pinned?dialog.pinnedNum:0;
                    int target=x.kind.equals("archive")?1:0;
                    if (old==target) continue;
                    mc.addDialogToFolder(d,target,0,0);
                    archiveFolders.add(old);archiveFolders.add(target);
                    String after=state(x.kind,d);
                    undo.add(()->current(d) && after.equals(state(x.kind,d)),()->mc.addDialogToFolder(d,old,pin,0));
                }
                case "mute","unmute" -> {
                    var nc=NotificationsController.getInstance(slot);
                    var prefs=MessagesController.getNotificationsSettings(slot);
                    String suffix=NotificationsController.getSharedPrefKey(d,0);
                    String key="notify2_"+suffix,until="notifyuntil_"+suffix;
                    int old=prefs.getInt(key,-1),end=prefs.getInt(until,0);
                    if (x.kind.equals("mute")) nc.muteUntil(d,0,x.date==0?Integer.MAX_VALUE:Math.max(1,x.date-now()));
                    else nc.muteDialog(d,0,false);
                    String after=state(x.kind,d);
                    undo.add(()->current(d) && after.equals(state(x.kind,d)),()->{
                        if (old==3 && end>now()) nc.muteUntil(d,0,end-now());
                        else nc.muteDialog(d,0,old==2 || old==-1 && !nc.isGlobalNotificationsEnabled(d,false,false));
                        var edit=prefs.edit();
                        if (old==-1) edit.remove(key); else edit.putInt(key,old);
                        if (end==0) edit.remove(until); else edit.putInt(until,end);
                        edit.apply();nc.updateServerNotificationsSettings(d,0);
                    });
                }
                case "ghost_on","ghost_off" -> {
                    int read=AyuExclusions.get(slot,d,AyuExclusions.READ),typing=AyuExclusions.get(slot,d,AyuExclusions.TYPING),
                        story=AyuExclusions.get(slot,d,AyuExclusions.STORY);
                    AyuExclusions.setAll(slot,Collections.singletonList(d),x.kind.equals("ghost_on")?AyuExclusions.NEVER:AyuExclusions.ALWAYS);
                    String after=state(x.kind,d);
                    undo.add(()->current(d) && after.equals(state(x.kind,d)),()->{
                        AyuExclusions.set(slot,d,AyuExclusions.READ,read);AyuExclusions.set(slot,d,AyuExclusions.TYPING,typing);
                        AyuExclusions.set(slot,d,AyuExclusions.STORY,story);
                    });
                }
                default -> { done.accept("unsupported"); return; }
            }
        }
        if (!oldPins.isEmpty()) {
            Map<Integer,String> after=new HashMap<>();
            for (int folder:pinFolders) after.put(folder,pins(folder));
            Map<Long,String> states=new HashMap<>();
            for (long d:oldPins.keySet()) states.put(d,state(x.kind,d));
            undo.add(()->ownerAlive() && states.entrySet().stream().allMatch(e->current(e.getKey()) && e.getValue().equals(state(x.kind,e.getKey())))
                && after.entrySet().stream().allMatch(e->e.getValue().equals(pins(e.getKey()))),()->{
                oldPins.forEach((d,old)->{
                    mc.pinDialog(d,old[1]!=0,null,0);
                    TLGen_Dialog dialog=mc.getDialog(d);dialog.pinnedNum=old[2];
                    tools.host.getMessagesStorage().setDialogPinned(d,old[2]);
                });
                mc.sortDialogs(null);
                for (int folder:pinFolders) mc.reorderPinnedDialogs(folder,null,0);
            });
        }
        if (!archiveFolders.isEmpty()) {
            Map<Integer,String> after=new HashMap<>();
            for (int folder:archiveFolders) after.put(folder,pins(folder));
            undo.add(()->ownerAlive() && after.entrySet().stream().allMatch(e->e.getValue().equals(pins(e.getKey()))),()->{});
        }
        offerUndo(x,undo);
        done.accept(failure);
    }

    private void offerUndo(Action x,ChatChangePolicy.Undo undo) {
        if (!undo.empty()) x.undo=finish->finish.accept(undo.run()?null:"changed");
    }

    /** Undo only the manual unread marker, leaving actual unread messages and read receipts unchanged. */
    private void clearUnreadMark(long d) {
        TLGen_Dialog dialog=mc.getDialog(d);
        if (dialog==null || !dialog.unread_mark) return;
        dialog.unread_mark=false;
        if (dialog.unread_count==0 && !mc.isDialogMuted(d,0)) mc.unreadUnmutedDialogs=Math.max(0,mc.unreadUnmutedDialogs-1);
        tools.host.getMessagesStorage().setDialogUnread(d,false);
        mc.sortDialogs(null);
        tools.host.getNotificationCenter().postNotificationName(NotificationCenter.updateInterfaces,MessagesController.UPDATE_MASK_READ_DIALOG_MESSAGE);
        tools.host.getNotificationCenter().postNotificationName(NotificationCenter.dialogsNeedReload);
        TLMethod_messages_markDialogUnread req=new TLMethod_messages_markDialogUnread();
        req.unread=false;
        TLGen_InputDialogPeer_inputDialogPeer peer=new TLGen_InputDialogPeer_inputDialogPeer();peer.peer=mc.getInputPeer(d);req.peer=peer;
        tools.host.getConnectionsManager().sendRequest(req,(response,error)->{});
    }

    private void remove(Action x,Consumer<String> done) {
        ChatChangePolicy.Undo undo=new ChatChangePolicy.Undo();
        for (long d:x.selected) {
            switch (x.kind) {
                case "block","unblock" -> {
                    boolean before=mc.blockePeers.indexOfKey(d)>=0,block=x.kind.equals("block");
                    if (before==block) continue;
                    if (block) mc.blockPeer(d); else mc.unblockPeer(d);
                    String after=state(x.kind,d);
                    undo.add(()->current(d) && after.equals(state(x.kind,d)),()->{
                        if (before) mc.blockPeer(d); else mc.unblockPeer(d);
                    });
                }
                case "clear_history" -> {
                    mc.deleteDialog(d,1,Boolean.TRUE.equals(x.changes.revoke.get(d)));
                    if (mc.isForum(d)) {
                        tools.host.getMessagesStorage().removeAllTopics(d);
                        mc.getTopicsController().reloadTopics(-d);
                    }
                }
                case "leave","delete_chat" -> {
                    TLGen_Chat group=d<0?mc.getChat(-d):null;
                    boolean revoke=Boolean.TRUE.equals(x.changes.revoke.get(d));
                    if (group!=null && !ChatObject.isNotInChat(group))
                        mc.deleteParticipantFromChat(-d,mc.getUser(owner),null,false,revoke);
                    else mc.deleteDialog(d,0,revoke);
                    tools.host.getNotificationCenter().postNotificationName(NotificationCenter.closeChats,d);
                }
                default -> { done.accept("unsupported"); return; }
            }
        }
        offerUndo(x,undo);
        done.accept(null);
    }

    private void folder(Action x,Consumer<String> done) {
        DialogFilter live=x.creating?null:mc.dialogFiltersById.get(x.folderId);
        DialogFilter before=live==null?null:copy(live);
        DialogFilter next=live==null?new DialogFilter():copy(live);
        if (x.creating) {
            next.id=2;while (mc.dialogFiltersById.get(next.id)!=null) next.id++;
            next.name=x.folder;next.color=-1;next.order=mc.getDialogFilters().size();
        }
        boolean delete=x.kind.equals("folder_delete");
        int role=delete?FolderRoles.getMode(slot,live.id):0;
        boolean unread=delete && mc.isFilterUnreadOnly(live);
        List<Integer> order=delete?folderOrder():Collections.emptyList();
        switch (x.kind) {
            case "add_to_folder" -> {
                for (long d:x.selected) if (!next.alwaysShow.contains(d)) next.alwaysShow.add(d);
                next.neverShow.removeAll(x.selected);
            }
            case "remove_from_folder" -> {
                next.alwaysShow.removeAll(x.selected);
                for (long d:x.selected) {
                    next.pinnedDialogs.delete(d);
                    if (!next.neverShow.contains(d)) next.neverShow.add(d);
                }
            }
            case "folder_rename" -> { next.name=x.newName;next.entities.clear(); }
            case "folder_create","folder_delete" -> {}
            default -> { done.accept("unsupported"); return; }
        }
        if (!delete && before!=null && snapshot(before).equals(snapshot(next))) { done.accept(null); return; }
        String[] icon={x.emoji};
        write(live,next,delete,icon,false,()->x.state==Action.State.RUNNING,error->{
            if (error!=null) { done.accept(error); return; }
            DialogFilter applied=delete?null:mc.dialogFiltersById.get(next.id);
            String after=applied==null?null:snapshot(applied);
            boolean[] used={false};
            x.undo=finish->{
                if (used[0]) { finish.accept("changed"); return; }
                used[0]=true;
                DialogFilter current=mc.dialogFiltersById.get(next.id);
                if (!ownerAlive() || current!=applied || !Objects.equals(after,current==null?null:snapshot(current))
                        || current!=null && (current.locked || current.isChatlist())
                        || !x.selected.stream().allMatch(tools::available)) { finish.accept("changed"); return; }
                if (delete) {
                    DialogFilter collision;
                    try { collision=find(before.name); }
                    catch (IllegalArgumentException bad) { finish.accept("changed"); return; }
                    if (collision!=null || filterCount()>=folderLimit()) { finish.accept("changed"); return; }
                    List<Integer> remaining=new ArrayList<>(order);
                    if (!remaining.remove(Integer.valueOf(before.id)) || !remaining.equals(folderOrder())) {
                        finish.accept("changed"); return;
                    }
                    DialogFilter restored=copy(before);
                    write(null,restored,false,icon,true,this::ownerAlive,result->{
                        if (result!=null) { finish.accept(result); return; }
                        FolderRoles.setMode(slot,restored.id,restored.flags,role);
                        mc.setFilterUnreadOnly(restored,unread);
                        remaining.add(restored.id);
                        restoreOrder(restored,remaining,order,finish);
                    });
                } else if (before==null) write(current,copy(current),true,icon,true,this::ownerAlive,finish);
                else write(current,copy(before),false,icon,true,this::ownerAlive,finish);
            };
            done.accept(null);
        });
    }

    private List<Integer> folderOrder() {
        List<Integer> ids=new ArrayList<>();
        for (DialogFilter filter:mc.dialogFilters) ids.add(filter.id);
        return ids;
    }

    private void restoreOrder(DialogFilter restored,List<Integer> appended,List<Integer> order,Consumer<String> done) {
        if (!appended.equals(folderOrder())) { done.accept("changed"); return; }
        if (appended.equals(order)) { done.accept(null); return; }
        TLMethod_messages_updateDialogFiltersOrder request=new TLMethod_messages_updateDialogFiltersOrder();
        request.order.addAll(order);
        tools.host.getConnectionsManager().sendRequest(request,(response,error)->AndroidUtilities.runOnUIThread(()->{
            if (error!=null || !TLGen_Bool.boolTrue.is(response)) { done.accept("folder failed"); return; }
            if (!ownerAlive() || mc.dialogFiltersById.get(restored.id)!=restored || !appended.equals(folderOrder())) {
                done.accept("changed"); return;
            }
            mc.dialogFilters.remove(restored);
            mc.dialogFilters.add(order.indexOf(restored.id),restored);
            for (int i=0;i<mc.dialogFilters.size();i++) mc.dialogFilters.get(i).order=i;
            tools.host.getMessagesStorage().saveDialogFiltersOrder();
            tools.host.getNotificationCenter().postNotificationName(NotificationCenter.dialogFiltersUpdated);
            done.accept(null);
        }));
    }

    private static DialogFilter copy(DialogFilter f) {
        DialogFilter out=new DialogFilter();
        out.id=f.id;out.name=f.name;out.flags=f.flags;out.color=f.color;out.order=f.order;
        out.title_noanimate=f.title_noanimate;out.entities=new ArrayList<>(f.entities);
        out.alwaysShow=new ArrayList<>(f.alwaysShow);out.neverShow=new ArrayList<>(f.neverShow);
        for (int i=0;i<f.pinnedDialogs.size();i++) out.pinnedDialogs.put(f.pinnedDialogs.keyAt(i),f.pinnedDialogs.valueAt(i));
        return out;
    }

    private static String snapshot(DialogFilter f) {
        List<Object> parts=new ArrayList<>(Arrays.asList(f.id,f.name,f.flags,f.color,f.order,f.title_noanimate,
            f.entities,f.alwaysShow,f.neverShow,f.locked));
        TreeMap<Long,Integer> pins=new TreeMap<>();
        for (int i=0;i<f.pinnedDialogs.size();i++) pins.put(f.pinnedDialogs.keyAt(i),f.pinnedDialogs.valueAt(i));
        parts.add(pins);
        return new Gson().toJson(parts);
    }

    /** Use the native folder request and update cache only after its successful reply. */
    private void write(DialogFilter live,DialogFilter next,boolean delete,String[] icon,boolean undo,
                       java.util.function.BooleanSupplier valid,Consumer<String> done) {
        if (live==null) { submit(null,next,delete,icon[0],done); return; }
        String expected=snapshot(live);
        tools.host.getConnectionsManager().sendRequest(new TLMethod_messages_getDialogFilters(),(response,error)->
            AndroidUtilities.runOnUIThread(()->{
                if (!valid.getAsBoolean() || !ownerAlive() || mc.dialogFiltersById.get(next.id)!=live
                        || !expected.equals(snapshot(live)) || !(response instanceof TLGen_messages_DialogFilters filters)) {
                    done.accept("changed"); return;
                }
                for (TLGen_DialogFilter f:filters.filters) if (f.id==next.id && f instanceof TLGen_DialogFilter_dialogFilter folder) {
                    String current=folder.emoticon==null?"":folder.emoticon;
                    if (undo && !Objects.equals(icon[0],current)) { done.accept("changed"); return; }
                    icon[0]=current;
                    submit(live,next,delete,current,done);
                    return;
                }
                done.accept("changed");
            }));
    }

    static void icon(TLGen_DialogFilter filter,String value) {
        if (value==null || value.isEmpty() || !(filter instanceof TLGen_DialogFilter_dialogFilter folder)) return;
        folder.flags|=1<<25;
        folder.emoticon=value;
    }

    private void submit(DialogFilter live,DialogFilter next,boolean delete,String emoji,Consumer<String> done) {
        String before=live==null?null:snapshot(live);
        TLMethod_messages_updateDialogFilter req;
        if (delete) { req=new TLMethod_messages_updateDialogFilter();req.id=next.id; }
        else {
            for (List<Long> ids:Arrays.asList(next.alwaysShow,next.neverShow)) for (long d:ids)
                if (!DialogObject.isEncryptedDialog(d) && mc.getUserOrChat(d)==null) { done.accept("unavailable"); return; }
            req=FilterCreateActivity.filterRequest(next,next.flags,next.name,next.entities,next.title_noanimate,next.color,
                next.alwaysShow,next.neverShow,next.pinnedDialogs,tools.host);
            icon(req.filter,emoji);
        }
        tools.host.getConnectionsManager().sendRequest(req,(response,error)->AndroidUtilities.runOnUIThread(()->{
            if (error!=null || !TLGen_Bool.boolTrue.is(response)) { done.accept("folder failed"); return; }
            DialogFilter current=mc.dialogFiltersById.get(next.id);
            if (!ownerAlive() || current!=live || !Objects.equals(before,current==null?null:snapshot(current))) {
                done.accept("unknown"); return;
            }
            if (delete) {
                mc.removeFilter(live);tools.host.getMessagesStorage().deleteDialogFilter(live);
            } else {
                DialogFilter apply=live==null?next:live;
                apply.order=next.order;apply.pinnedDialogs=next.pinnedDialogs;
                FilterCreateActivity.processAddFilter(apply,next.flags,next.name,next.entities,next.title_noanimate,next.color,
                    next.alwaysShow,next.neverShow,live==null,false,true,true,tools.host,null);
            }
            done.accept(null);
        }));
    }
}
