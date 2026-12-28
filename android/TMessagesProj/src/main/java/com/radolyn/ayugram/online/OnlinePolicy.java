package com.radolyn.ayugram.online;

final class OnlinePolicy {
    static boolean visible(long id,long self,boolean exact,int expires,int now,boolean excluded) {
        return self > 0 && id > 0 && id != self && exact && expires > now && !excluded;
    }
}