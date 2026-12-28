/* HQGram archive media ownership, GNU GPL version 3 or later. */
package com.radolyn.ayugram.media;

import java.util.HashSet;
import java.util.Set;

/** A name is removable only after the last snapshot referring to it has gone. */
public final class AyuMediaReferences {
    private AyuMediaReferences() {}

    public static Set<String> unreferenced(Set<String> candidates, Iterable<? extends Set<String>> remaining) {
        HashSet<String> unused = new HashSet<>(candidates);
        for (Set<String> references : remaining) unused.removeAll(references);
        return unused;
    }
}
