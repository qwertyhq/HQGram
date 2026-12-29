/*
 * Proxy pinning and naming adapted from exteraGram.
 * Copyright @exteraGram, 2022-2026. GNU GPL v.3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.proxy;

import java.util.*;

final class ProxyPolicy {
    static boolean effective(boolean chosen,boolean skipOnVpn,boolean vpn) {
        return chosen && !(skipOnVpn && vpn);
    }

    static final class Metadata {
        final List<String> pinned=new ArrayList<>();
        final Map<String,String> names=new HashMap<>();

        boolean pin(Collection<String> ids,boolean value) {
            LinkedHashSet<String> next=new LinkedHashSet<>(pinned);
            if (value) next.addAll(ids); else next.removeAll(ids);
            if (next.size()>10) return false;
            pinned.clear();pinned.addAll(next);
            return true;
        }
        void name(String id,String text) {
            String clean=text==null?"":text.replaceAll("[\\p{Cc}\\p{Cf}]"," ").replaceAll("\\s+"," ").trim();
            if (clean.length()>80) clean=clean.substring(0,clean.offsetByCodePoints(0,Math.min(80,clean.codePointCount(0,clean.length()))));
            if (clean.isEmpty()) names.remove(id); else names.put(id,clean);
        }
        void remove(String id) { pinned.remove(id);names.remove(id); }
        List<String> sort(Collection<String> original) {
            List<String> result=new ArrayList<>(original);
            result.sort(Comparator.comparingInt(id->{int n=pinned.indexOf(id);return n<0?Integer.MAX_VALUE:n;}));
            return result;
        }
    }
}
