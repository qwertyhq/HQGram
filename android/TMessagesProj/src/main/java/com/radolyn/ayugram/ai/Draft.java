package com.radolyn.ayugram.ai;

/** The text of the answer in progress. What has been shown once does not disappear when a round breaks or goes on to a tool. */
final class Draft {
    /** Said in the finished rounds of this turn, already in the request. */
    String said="";
    /** Written by a round that broke. Shown until the next attempt gets further. */
    String kept="";

    private static String join(String a,String b) { return a.isEmpty()?b:b.isEmpty()?a:a+"\n\n"+b; }

    void clear() { said=kept=""; }

    String shown(String now) { return join(said,now.length()<kept.length()?kept:now); }

    void broke(String now) { if (now.length()>=kept.length()) kept=now; }

    /** The round succeeded without tools. */
    String finish(String answer) {
        String result=join(said,answer.trim().isEmpty()?"":answer);
        clear();
        return result;
    }

    /** The round went on to tools. False for a passing word about the next step, which is not a part of the answer. */
    boolean remark(String text) {
        kept="";
        if (!lasting(text)) return false;
        said=join(said,text);
        return true;
    }

    static boolean lasting(String text) { return text.trim().length()>=240 || text.trim().contains("\n"); }
}
