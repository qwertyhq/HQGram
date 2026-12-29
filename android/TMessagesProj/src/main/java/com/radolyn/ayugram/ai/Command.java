package com.radolyn.ayugram.ai;

import com.google.gson.JsonArray;
import com.google.gson.stream.*;
import java.io.*;
import java.util.*;

final class Command {
    static final int MAX=20, TITLE=30, PROMPT=1000;
    final String title,prompt;
    final boolean message;

    Command(String title,String prompt,boolean message) {
        if (title.trim().isEmpty() || title.length()>TITLE || title.contains("\n") || title.contains("\r")
            || prompt.trim().isEmpty() || prompt.length()>PROMPT) throw new IllegalArgumentException();
        this.title=title.trim();
        this.prompt=prompt.trim();
        this.message=message;
    }

    static String encode(List<Command> list) {
        if (list.size()>MAX) throw new IllegalArgumentException();
        JsonArray data=new JsonArray();
        for (Command c:list) {
            JsonArray row=new JsonArray();
            row.add(c.title);
            row.add(c.prompt);
            row.add(c.message);
            data.add(row);
        }
        return data.toString();
    }

    static List<Command> decode(String raw) {
        List<Command> list=new ArrayList<>();
        if (raw.length()>128*1024) return null;
        try (JsonReader in=new JsonReader(new StringReader(raw))) {
            in.beginArray();
            while (in.hasNext()) {
                if (list.size()>=MAX) return null;
                in.beginArray();
                if (in.peek()!=JsonToken.STRING) return null;
                String title=in.nextString();
                if (in.peek()!=JsonToken.STRING) return null;
                list.add(new Command(title,in.nextString(),in.nextBoolean()));
                in.endArray();
            }
            in.endArray();
            return in.peek()==JsonToken.END_DOCUMENT?list:null;
        } catch (IOException | RuntimeException bad) { return null; }
    }
}
