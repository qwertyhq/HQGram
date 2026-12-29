package com.radolyn.ayugram.ai;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MissedSelectionTest {
    private static MissedSelection.Row row(long id,String title,int kind,int unread,int topics) {
        return new MissedSelection.Row(id,title,kind,unread,topics);
    }

    @Test public void searchNeverClearsChoiceAndSelectAllOnlyTouchesVisibleRows() {
        MissedSelection s=new MissedSelection();
        s.update(List.of(row(1,"Anna",0,13,0),row(2,"Andrew",0,1,0),row(-3,"News",2,10,0)));
        s.toggle(1);s.query="news";s.selectAll(-1);
        assertEquals(new LinkedHashSet<>(List.of(1L,-3L)),s.chosen);
        s.query="an";s.selectAll(0);
        assertEquals(new LinkedHashSet<>(List.of(1L,-3L,2L)),s.chosen);
        s.selectAll(0);assertEquals(Set.of(-3L),s.chosen);
        assertEquals(10,s.selectedMessages());
    }

    @Test public void hundredsOfChatsAndTopicsAreOneRowAndCountsAreExact() {
        MissedSelection s=new MissedSelection();List<MissedSelection.Row> list=new ArrayList<>();
        for(int i=1;i<=120;i++)list.add(row(i,"Chat "+i,i%4,i<=10?(i==1?220:120):170,i<=10?12:0));
        s.update(list);s.selectAll(-1);
        assertEquals(120,s.chosen.size());assertEquals(20000,s.selectedMessages());
        assertEquals(120,s.visible(-1).size());
    }

    @Test public void refreshKeepsOrderAndSelectionAndUpdatesCounts() {
        MissedSelection s=new MissedSelection();s.update(List.of(row(1,"A",0,2,0),row(2,"B",0,3,0)));
        s.toggle(2);s.update(List.of(row(2,"B changed",0,9,0),row(3,"C",0,1,0),row(1,"A",0,2,0)));
        assertEquals(List.of(1L,2L,3L),new ArrayList<>(s.rows.keySet()));
        assertEquals(Set.of(2L),s.chosen);assertEquals(9,s.selectedMessages());
        s.remove(2);assertTrue(s.chosen.isEmpty());
    }

    @Test public void headingsCannotContainForeignMarkupAndTitlesArePlain() {
        assertEquals("News launch",MissedSelection.safeTitle("[News] **launch** {{c9}} # _"));
        assertEquals("Встреча работа",MissedSelection.safeTitle("Встреча (работа)"));
    }

    @Test public void tabsFilterTheListAndKeepWhatIsChosenInTheOthers() {
        MissedSelection s=new MissedSelection();
        s.update(List.of(row(1,"Anna",0,13,0),row(-2,"Work",1,5,2),row(-3,"News today",2,10,0),row(-4,"Weather news",2,1,0),row(-5,"Films",2,7,0)));
        assertEquals("no tab for bots",List.of(0,1,2),s.kinds());
        assertEquals(5,s.count(-1));assertEquals(3,s.count(2));assertEquals(0,s.count(3));
        s.toggle(1);
        s.tab=2;s.query="news";s.selectAll(s.tab);
        assertEquals(new LinkedHashSet<>(List.of(1L,-3L,-4L)),s.chosen);
        assertTrue(s.allSelected(s.tab));
        assertEquals("the number on a tab does not follow the search",3,s.count(2));
        s.query="";assertFalse(s.allSelected(s.tab));
        s.selectAll(s.tab);assertEquals(new LinkedHashSet<>(List.of(1L,-3L,-4L,-5L)),s.chosen);
        s.selectAll(s.tab);assertEquals("only the open tab is cleared",Set.of(1L),s.chosen);
        s.tab=0;s.query="news";assertTrue(s.visible(s.tab).isEmpty());assertFalse(s.allSelected(s.tab));
        s.tab=-1;s.query="";s.selectAll(s.tab);assertEquals(5,s.chosen.size());
    }

    @Test public void forbiddenChatsAreOnlyANumberOfTheirKind() {
        MissedSelection s=new MissedSelection();
        assertEquals(0,s.closed());
        s.closed=new int[]{0,2,5,0};
        assertEquals(7,s.closed());
        s.tab=1;assertEquals(2,s.closed());
        s.tab=2;assertEquals(5,s.closed());
        s.tab=0;assertEquals(0,s.closed());
        assertTrue(s.rows.isEmpty());assertTrue(s.kinds().isEmpty());
    }
}
