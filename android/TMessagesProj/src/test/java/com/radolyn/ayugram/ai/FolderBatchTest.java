package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.util.function.Consumer;
import org.junit.Test;
import static org.junit.Assert.*;

public class FolderBatchTest {
    private static Action row(String name,long... ids) {
        Action a=new Action();a.kind="add_to_folder";a.folder=name;
        for(long id:ids) {a.peers.add(id);a.selected.add(id);}
        return a;
    }
    private static Action batch(Action... rows) {
        Action a=new Action();a.kind="arrange_folders";a.folders.addAll(Arrays.asList(rows));return a;
    }
    private static final class Fake implements FolderBatch.Backend {
        int count,maximum=10,chatMaximum=100,changes;
        String fail="",changed="";
        final Map<String,FolderBatch.Entry> entries=new HashMap<>();
        final List<String> applied=new ArrayList<>(),undone=new ArrayList<>();
        final Set<Long> unavailable=new HashSet<>();
        Consumer<String> deferred;
        boolean defer;
        public int count(){return count;}
        public int maximum(){return maximum;}
        public int chatMaximum(){return chatMaximum;}
        public boolean available(long d){return !unavailable.contains(d);}
        public FolderBatch.Entry find(String name){return entries.get(name.toLowerCase(Locale.ROOT));}
        public String check(Action a,boolean repeat){return repeat && changed.equals(a.folder)?"changed":null;}
        public void change(Action a,Consumer<String> done){
            changes++;
            if(fail.equals(a.folder)){done.accept("folder failed");return;}
            applied.add(a.folder);
            a.undo=cb->{if(changed.equals(a.folder))cb.accept("changed");else {undone.add(a.folder);cb.accept(null);}};
            if(defer)deferred=done;else done.accept(null);
        }
    }
    @Test public void parsesKnownLabelsAndRejectsDuplicateNames() {
        Conversation c=new Conversation();c.label(11);c.label(12);
        JsonObject args=JsonParser.parseString("{folders:[{name:'Work',emoji:null,chats:['c1','c2']} ]}").getAsJsonObject();
        Action x=new Action();FolderBatch.parse(x,args,c,5);
        assertEquals(1,x.folders.size());assertEquals(Set.of(11L,12L),x.folders.get(0).selected);
        assertTrue(x.folders.get(0).enabled);
        JsonObject unknown=args.deepCopy();unknown.getAsJsonArray("folders").get(0).getAsJsonObject().getAsJsonArray("chats").add("c3");
        assertThrows(IllegalArgumentException.class,()->FolderBatch.parse(new Action(),unknown,c,5));
        assertEquals("duplicate folder",new FolderBatch(new Fake()).validate(batch(row("Work",11),row("work",12)),false));
    }
    @Test public void parseDoesNotTrimBatchOrChatLimits() {
        Conversation c=new Conversation();for(long n=1;n<=101;n++)c.label(n);
        JsonObject folder=new JsonObject();folder.addProperty("name","Work");folder.addProperty("emoji","📁");
        JsonArray chats=new JsonArray();for(int n=1;n<=100;n++)chats.add("c"+n);folder.add("chats",chats);
        JsonArray folders=new JsonArray();folders.add(folder);JsonObject args=new JsonObject();args.add("folders",folders);
        Action x=new Action();FolderBatch.parse(x,args,c,5);assertEquals(100,x.folders.get(0).selected.size());
        chats.add("c101");Action expanded=new Action();FolderBatch.parse(expanded,args,c,5);assertEquals(101,expanded.folders.get(0).selected.size());
        chats.remove(100);folder.addProperty("emoji","📁📁");
        assertThrows(IllegalArgumentException.class,()->FolderBatch.parse(new Action(),args,c,5));
        folder.addProperty("emoji","");JsonObject duplicate=folder.deepCopy();duplicate.addProperty("name","work");folders.add(duplicate);
        assertThrows(IllegalArgumentException.class,()->FolderBatch.parse(new Action(),args,c,5));
    }

    @Test public void reportsAllOverflowWithoutTrimming() {
        Fake f=new Fake();f.count=9;
        Action x=batch(row("A",1),row("B",2),row("C",3));
        assertEquals("folder limit 2",new FolderBatch(f).validate(x,false));assertEquals(3,x.folders.size());
        f.count=0;f.chatMaximum=2;f.entries.put("a",new FolderBatch.Entry(Set.of(7L,8L),false));
        assertEquals("chat limit 1",new FolderBatch(f).validate(batch(row("A",1)),true));
    }
    @Test public void folderSelectionUsesTelegramLimitAndReportsOverflow() {
        Fake f=new Fake();f.chatMaximum=250;
        Action row=row("Work");for(long n=1;n<=200;n++){row.peers.add(n);row.selected.add(n);}
        assertNull(new FolderBatch(f).validate(batch(row),false));
        f.chatMaximum=150;
        assertNull(new FolderBatch(f).validate(batch(row),false));
        assertEquals("chat limit 50",new FolderBatch(f).validate(batch(row),true));
        assertFalse(batch(row).begin());
        assertEquals(50,row.overflow);
        assertEquals(200,row.selected.size());
        row.selected.removeIf(id->id>150);
        assertNull(new FolderBatch(f).validate(batch(row),false));
        assertEquals(0,row.overflow);
        assertTrue(batch(row).begin());
        row.state=Action.State.WAITING;
        f.chatMaximum=250;
        assertNull(new FolderBatch(f).validate(batch(row),false));
        assertEquals(0,row.overflow);
    }

    @Test public void selectionAndPermissionsAreRechecked() {
        Fake f=new Fake();Action a=row("A",1,2),b=row("B",3);b.enabled=false;
        Action x=batch(a,b);FolderBatch work=new FolderBatch(f);
        assertNull(work.validate(x,false));a.selected.remove(2L);
        f.unavailable.add(3L);assertNull(work.validate(x,true));
        a.selected.add(55L);assertEquals("invalid selection",work.validate(x,true));
        a.selected.remove(55L);f.unavailable.add(1L);assertEquals("unavailable",work.validate(x,true));
    }
    @Test public void sharedFoldersAndLongNamesCannotRun() {
        Fake f=new Fake();f.entries.put("a",new FolderBatch.Entry(Set.of(7L),true));
        assertEquals("folder unavailable",new FolderBatch(f).validate(batch(row("A",1)),false));
        assertEquals("invalid name",new FolderBatch(f).validate(batch(row("1234567890123",1)),false));
        Action x=batch(row("B",1));x.folders.get(0).enabled=false;
        assertEquals("empty selection",new FolderBatch(f).validate(x,true));
    }
    @Test public void partialFailureKeepsEarlierFoldersAndUndo() {
        Fake f=new Fake();f.fail="C";Action x=batch(row("A",1),row("B",2),row("C",3),row("D",4));x.state=Action.State.RUNNING;
        FolderBatch work=new FolderBatch(f);List<String> errors=new ArrayList<>();work.perform(x,errors::add);
        assertEquals(List.of("A","B"),f.applied);assertEquals(List.of("folder failed"),errors);assertEquals(2,x.count);
        assertEquals(Action.State.DONE,x.folders.get(0).state);assertEquals(Action.State.FAILED,x.folders.get(2).state);
        assertEquals(Action.State.SKIPPED,x.folders.get(3).state);assertNotNull(x.undo);
        errors.clear();x.undo.accept(errors::add);assertEquals(List.of("B","A"),f.undone);assertNull(errors.get(0));
        x.undo.accept(errors::add);assertEquals("changed",errors.get(1));
    }
    @Test public void sequentialAndSingleExecutionEvenWithDuplicateCallback() {
        Fake f=new Fake();f.defer=true;Action x=batch(row("A",1),row("B",2));x.state=Action.State.RUNNING;
        FolderBatch work=new FolderBatch(f);List<String> errors=new ArrayList<>();work.perform(x,errors::add);
        assertEquals(1,f.changes);Consumer<String> first=f.deferred;first.accept(null);assertEquals(2,f.changes);
        first.accept(null);assertEquals(2,f.changes);f.deferred.accept(null);assertEquals(1,errors.size());assertNull(errors.get(0));
        new FolderBatch(f).perform(x,errors::add);assertEquals(2,f.changes);
    }
    @Test public void changeBeforeExecutionAndManualChangeBeforeUndo() {
        Fake f=new Fake();Action x=batch(row("A",1),row("B",2));x.state=Action.State.RUNNING;
        f.changed="A";List<String> errors=new ArrayList<>();new FolderBatch(f).perform(x,errors::add);assertEquals(0,f.changes);assertEquals("changed",errors.get(0));
        f.changed="";x=batch(row("A",1),row("B",2));x.state=Action.State.RUNNING;new FolderBatch(f).perform(x,errors::add);
        f.changed="B";x.undo.accept(errors::add);assertEquals("changed",errors.get(errors.size()-1));assertTrue(f.undone.isEmpty());
    }
    @Test public void abandonedRunningBatchCannotExecuteAfterRestore() {
        Action x=batch(row("A",1));x.state=Action.State.RUNNING;x.restore();Fake f=new Fake();
        List<String> errors=new ArrayList<>();new FolderBatch(f).perform(x,errors::add);assertEquals(0,f.changes);assertEquals("changed",errors.get(0));
    }
}
