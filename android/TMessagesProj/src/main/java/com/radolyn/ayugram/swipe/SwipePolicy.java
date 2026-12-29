/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

 Изменено для HQGram.

*/

package com.radolyn.ayugram.swipe;

import java.util.*;

/** Pixel-independent selection. The caller supplies distances in dp. */
public final class SwipePolicy {
    public enum Action { REPLY,FORWARD,SAVE,COPY,TRANSLATE,REMIND,ASSISTANT,DELETE }
    private List<Action> actions=List.of();
    private int index;
    private boolean armed,upwards,used;
    private float anchor;
    private boolean stepped;

    public static List<Action> parse(String value) {
        List<Action> result=new ArrayList<>();
        if (value!=null) for (String token:value.split(",")) try {
            Action a=Action.valueOf(token.trim());
            if (!result.contains(a)) result.add(a);
        } catch (IllegalArgumentException ignored) {}
        return result.isEmpty()?List.of(Action.REPLY):result;
    }
    public static List<Action> move(List<Action> source,Action action,int direction) {
        List<Action> result=new ArrayList<>(source);
        int from=result.indexOf(action),to=from+Integer.signum(direction);
        if (from>=0 && to>=0 && to<result.size()) Collections.swap(result,from,to);
        return result;
    }
    public static boolean authorless(boolean enabled,boolean any,boolean frozen) {
        return enabled && any && !frozen;
    }
    public static boolean exportable(boolean secret,boolean locked,boolean restricted,boolean expired,boolean paid,
                                     boolean deleted,boolean foreign,boolean sending,boolean scheduled) {
        return !secret && !locked && !restricted && !expired && !paid && !deleted && !foreign && !sending && !scheduled;
    }
    public static List<Action> available(List<Action> ordered,Set<Action> permitted,boolean exportable) {
        List<Action> result=new ArrayList<>();
        for (Action a:ordered) if ((exportable || a==Action.REPLY) && permitted.contains(a) && !result.contains(a)) result.add(a);
        return result;
    }
    public void start(List<Action> ordered,boolean upwards) {
        actions=new ArrayList<>(ordered);
        this.upwards=upwards;
        index=0;armed=false;used=false;stepped=false;
    }
    public void update(float dx,float y) {
        if (used || actions.isEmpty()) return;
        if (dx>-50) {armed=false;return;}
        if (!armed) {armed=true;anchor=y;return;}
        float moved=(y-anchor)*(upwards?-1:1);
        float threshold=stepped?36:44;
        if (Math.abs(moved)>=threshold) {
            index=Math.max(0,Math.min(actions.size()-1,index+(moved>0?1:-1)));
            anchor=y;stepped=true;
        }
    }
    public Action selected() {return actions.isEmpty()?null:actions.get(index);}
    public Action release(boolean cancelled) {
        if (used) return null;
        used=true;
        return !cancelled && armed?selected():null;
    }
    public List<Action> actions() {return Collections.unmodifiableList(actions);}
    public boolean upwards() {return upwards;}
}
