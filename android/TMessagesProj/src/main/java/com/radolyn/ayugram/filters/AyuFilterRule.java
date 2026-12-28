/* HQGram local message filters, GNU GPL version 3 or later. */
package com.radolyn.ayugram.filters;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class AyuFilterRule {
    public final String id, name, expression;
    /** Zero applies to all chats in this account. */
    public final long dialogId;
    public final boolean caseSensitive, enabled;
    public final Set<Long> excludedDialogs;

    public AyuFilterRule(String id, String name, String expression, long dialogId,
                         boolean caseSensitive, boolean enabled, Set<Long> excludedDialogs) {
        if (id == null || id.length() > 80 || id.isEmpty() || name == null || name.length() > 80) throw new IllegalArgumentException("Invalid name");
        this.id = id;
        this.name = name;
        this.expression = expression;
        this.dialogId = dialogId;
        this.caseSensitive = caseSensitive;
        this.enabled = enabled;
        if (excludedDialogs.size() > 100) throw new IllegalArgumentException("Too many exclusions");
        this.excludedDialogs = Collections.unmodifiableSet(new HashSet<>(excludedDialogs));
    }
}
