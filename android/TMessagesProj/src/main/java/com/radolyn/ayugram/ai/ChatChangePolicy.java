package com.radolyn.ayugram.ai;

import java.util.*;
import java.util.function.BooleanSupplier;

/** Decisions for chat changes are pure so the stand can cover the destructive boundaries. */
final class ChatChangePolicy {
    private static final Set<String> REMOVAL=Set.of("leave","clear_history","delete_chat","block","unblock");
    static String stamp(String kind,boolean personal,boolean unread,int top) {
        return switch (kind) {
            case "mark_read","mark_unread" -> "/"+unread;
            case "clear_history","delete_chat" -> personal?"/"+top:"";
            default -> "";
        };
    }
    static boolean removal(String kind) { return REMOVAL.contains(kind); }
    static boolean managedFolder(String kind) { return kind.startsWith("folder_"); }
    static boolean selection(Set<Long> candidates,Set<Long> chosen,boolean executing,int maximum) {
        return !candidates.isEmpty() && candidates.size()<=maximum && candidates.containsAll(chosen)
            && (!executing || !chosen.isEmpty());
    }
    static String removal(String kind,boolean self,boolean service,boolean group,boolean creator,boolean joined) {
        if (self || service) return "unavailable";
        if ((kind.equals("leave") || kind.equals("delete_chat")) && creator) return "owner";
        if (kind.equals("leave") && (!group || !joined)) return "cannot leave";
        if ((kind.equals("block") || kind.equals("unblock")) && group) return "cannot block";
        return null;
    }
    static boolean revoke(boolean requested,boolean person,boolean botOrDeleted,boolean channel,
                          boolean canRevokeInbox,int revokeLimit,boolean canDeleteChannel) {
        return requested && (person && !botOrDeleted && canRevokeInbox && revokeLimit==Integer.MAX_VALUE
            || channel && canDeleteChannel);
    }
    static boolean pins(int current,int adding,int maximum) {
        return current>=0 && adding>=0 && maximum>=0 && current+(long)adding<=maximum;
    }
    static boolean matches(String actual,String shown) {
        return actual!=null && (actual.equalsIgnoreCase(shown) || Conversation.safe(actual).equalsIgnoreCase(shown));
    }
    static boolean name(String value) {
        return value!=null && !value.isBlank() && value.length()<=12
            && value.codePoints().noneMatch(n->Character.isISOControl(n) || Character.getType(n)==Character.FORMAT);
    }
    static boolean folder(boolean exists,boolean sharedOrLocked,int current,int maximum,int count,int maximumChats) {
        return !sharedOrLocked && (exists || current<maximum) && count<=maximumChats;
    }

    /** The entire undo is checked before any restoration. Each offered undo is consumed once. */
    static final class Undo {
        private final List<BooleanSupplier> checks=new ArrayList<>();
        private final List<Runnable> restores=new ArrayList<>();
        private boolean used;
        void add(BooleanSupplier check,Runnable restore) { checks.add(check); restores.add(restore); }
        boolean empty() { return restores.isEmpty(); }
        boolean run() {
            if (used) return false;
            used=true;
            if (checks.stream().anyMatch(check->!check.getAsBoolean())) return false;
            restores.forEach(Runnable::run);
            return true;
        }
    }
}
