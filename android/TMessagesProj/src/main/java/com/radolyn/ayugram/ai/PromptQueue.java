package com.radolyn.ayugram.ai;

import java.util.*;

/** Main-thread outbox. Nothing becomes conversation history until the next model step. */
final class PromptQueue {
    final List<Conversation.Turn> items=new ArrayList<>();

    boolean full() { return items.size()>=10; }

    boolean offer(String text,List<Attachment> files,Map<Long,Integer> chats) {
        if (full()) return false;
        Conversation.Turn t=new Conversation.Turn(text.trim());
        t.files.addAll(files);
        t.contextChats=new LinkedHashMap<>(chats);
        items.add(t);
        return true;
    }

    List<Conversation.Turn> drain() {
        List<Conversation.Turn> result=new ArrayList<>(items);
        items.clear();
        return result;
    }

    static final class Draft {
        String text="";
        final List<Attachment> files=new ArrayList<>();
        final Map<Long,Integer> chats=new LinkedHashMap<>();
    }

    Draft restore() {
        Draft draft=new Draft();
        StringJoiner text=new StringJoiner("\n\n");
        for (Conversation.Turn t:drain()) {
            text.add(t.question);
            draft.files.addAll(t.files);
            draft.chats.putAll(t.contextChats);
        }
        draft.text=text.toString();
        return draft;
    }
}
