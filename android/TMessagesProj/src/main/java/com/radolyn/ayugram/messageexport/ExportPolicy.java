/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

 Изменено для HQGram.

*/

package com.radolyn.ayugram.messageexport;

import java.util.List;

/** Export boundaries and destructive text masking have no Android dependencies. */
public final class ExportPolicy {
    private ExportPolicy() {}
    public static boolean allowed(long source,long actual,boolean secret,boolean locked,boolean inaccessible,
                                  boolean restricted,boolean messageRestricted,boolean deleted,boolean old,
                                  boolean ephemeral,boolean paid,boolean unsupported) {
        return source!=0 && source==actual && !secret && !locked && !inaccessible && !restricted
            && !messageRestricted && !deleted && !old && !ephemeral && !paid && !unsupported;
    }
    static CharSequence content(CharSequence caption,CharSequence label,String raw,boolean showSaved) {
        if (showSaved) return raw;
        return caption!=null?caption:label;
    }
    public static boolean fits(int width,int height) {
        return width>0 && height>0 && width<=2048 && height<=16384 && (long)width*height<=12_000_000;
    }
    /** The replacement is what gets painted. Original characters never enter the exported bitmap. */
    public static String redact(String text,List<int[]> ranges) {
        char[] result=text.toCharArray();
        for (int[] range:ranges) {
            if (range==null || range.length!=2 || range[0]>=range[1]) continue;
            int start=Math.max(0,Math.min(text.length(),range[0]));
            int end=Math.max(start,Math.min(text.length(),range[1]));
            if (start>0 && start<text.length() && Character.isLowSurrogate(text.charAt(start))) start--;
            if (end>0 && end<text.length() && Character.isHighSurrogate(text.charAt(end-1))) end++;
            for (int i=start;i<end;i++) if (result[i]!='\n') result[i]='█';
        }
        return new String(result);
    }
}
