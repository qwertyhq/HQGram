package com.radolyn.ayugram.ai;

import java.util.*;

/** Selection is independent of paging and search. A forum is always one chat. */
final class MissedSelection {
    static final class Row {
        final long id;
        final String title;
        final int kind,unread,topics;
        Row(long id,String title,int kind,int unread,int topics) {
            this.id=id;this.title=safeTitle(title);this.kind=Math.max(0,Math.min(3,kind));
            this.unread=Math.max(0,unread);this.topics=Math.max(0,topics);
        }
    }

    final LinkedHashMap<Long,Row> rows=new LinkedHashMap<>();
    final LinkedHashSet<Long> chosen=new LinkedHashSet<>();
    String query="";
    /** The open tab, -1 for all kinds. It stays with the choice when the window is rebuilt. */
    int tab=-1;
    /** Chats left out only because copying is forbidden there: a number for each kind and nothing else. */
    int[] closed=new int[4];

    void update(Collection<Row> incoming) {
        for (Row row:incoming) if (row.id!=0) rows.put(row.id,row);
    }

    void remove(long id) { rows.remove(id);chosen.remove(id); }

    List<Row> visible(int kind) {
        String needle=query.trim().toLowerCase(Locale.ROOT);
        List<Row> result=new ArrayList<>();
        for (Row row:rows.values()) if ((kind<0 || row.kind==kind) && row.title.toLowerCase(Locale.ROOT).contains(needle)) result.add(row);
        return result;
    }

    int count(int kind) { return kind<0?rows.size():(int)rows.values().stream().filter(row->row.kind==kind).count(); }

    /** Only the kinds that have chats get a tab. */
    List<Integer> kinds() {
        List<Integer> result=new ArrayList<>();
        for (int kind=0;kind<4;kind++) if (count(kind)>0) result.add(kind);
        return result;
    }

    int closed() { return tab<0?Arrays.stream(closed).sum():closed[tab]; }

    void toggle(long id) {
        if (!rows.containsKey(id)) return;
        if (!chosen.remove(id)) chosen.add(id);
    }

    boolean allSelected(int kind) {
        List<Row> visible=visible(kind);
        return !visible.isEmpty() && visible.stream().allMatch(row->chosen.contains(row.id));
    }

    void selectAll(int kind) {
        boolean clear=allSelected(kind);
        for (Row row:visible(kind)) if (clear) chosen.remove(row.id);else chosen.add(row.id);
    }

    long selectedMessages() {
        long count=0;
        for (long id:chosen) { Row row=rows.get(id);if(row!=null)count+=row.unread; }
        return count;
    }

    static String safeTitle(String value) {
        if (value==null) return "";
        return value.replaceAll("\\{\\{[^}]*\\}\\}"," ").replaceAll("[\\[\\](){}*#_<>|~`\\\\]"," ")
            .replaceAll("[\\p{Cntrl}\\s]+"," ").trim();
    }
}
