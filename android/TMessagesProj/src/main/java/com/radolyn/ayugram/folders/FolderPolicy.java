/*
 * Folder role and counter decisions adapted from exteraGram for Android.
 * Copyright @exteraGram, 2022-2026.
 * Licensed under the GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.folders;

import java.util.*;

/** Pure local rules. Explicit includes and excludes retain Telegram's existing priority. */
public final class FolderPolicy {
    public static final int NONE=0,ADMIN=1;
    private FolderPolicy() {}
    static String storageName(long owner) { return "hq_folder_rules_"+owner; }
    public static boolean supports(int flags) { return (flags&(4|8))!=0; }
    public static int effective(int flags,int mode) { return supports(flags) && mode==ADMIN?ADMIN:NONE; }
    public static boolean role(int mode,boolean creator,boolean admin) { return mode!=ADMIN || creator || admin; }

    public static final class Row {
        final long id;
        final int type,weight;
        final boolean archived,muted,admin;
        public Row(long id,int type,int weight,boolean archived,boolean muted,boolean admin) {
            this.id=id;this.type=type;this.weight=weight;
            this.archived=archived;this.muted=muted;this.admin=admin;
        }
    }
    static boolean includes(int flags,int type,boolean archived,boolean muted,boolean included,boolean excluded,boolean role,boolean soundOnly) {
        if (excluded || soundOnly && muted) return false;
        if (included) return true;
        return !(archived && (flags&128)!=0 || muted && (flags&32)!=0) && role && (flags&type)==type;
    }
    static int count(List<Row> rows,int flags,Set<Long> include,Set<Long> exclude,boolean adminOnly,boolean soundOnly) {
        int result=0;
        for (Row row:rows)
            if (includes(flags,row.type,row.archived,row.muted,include.contains(row.id),exclude.contains(row.id),!adminOnly || row.admin,soundOnly))
                result+=row.weight;
        return result;
    }
}
