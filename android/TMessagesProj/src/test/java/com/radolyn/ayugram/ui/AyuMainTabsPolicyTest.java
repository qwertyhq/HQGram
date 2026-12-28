package com.radolyn.ayugram.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuMainTabsPolicyTest {
    @Test public void hidingNewsRequiresNoServerConfigChange() {
        for (boolean server : new boolean[]{true,false}) for (boolean calls : new boolean[]{true,false}) {
            AyuMainTabsPolicy hidden = AyuMainTabsPolicy.of(AyuMainTabsPolicy.newsVisible(server,false),calls);
            assertEquals(-1,hidden.position(AyuMainTabsPolicy.NEWS));
            assertEquals(0,hidden.position(AyuMainTabsPolicy.CHATS));
            assertEquals(server,AyuMainTabsPolicy.newsVisible(server,true));
        }
    }

    @Test public void cachedMapsRemainImmutable() {
        AyuMainTabsPolicy map = AyuMainTabsPolicy.of(true, true);
        assertSame(map, AyuMainTabsPolicy.of(true, true));
        map.order()[0] = 123;
        assertEquals(AyuMainTabsPolicy.NEWS, map.kind(0));
    }

    @Test public void visibleOrderCoversAllNewsAndCallsCombinations() {
        assertArrayEquals(new int[]{0, 2, 3, 5}, new AyuMainTabsPolicy(false, false).order());
        assertArrayEquals(new int[]{1, 0, 3, 5}, new AyuMainTabsPolicy(true, false).order());
        assertArrayEquals(new int[]{0, 2, 4, 3, 5}, new AyuMainTabsPolicy(false, true).order());
        assertArrayEquals(new int[]{1, 0, 4, 3, 5}, new AyuMainTabsPolicy(true, true).order());
    }

    @Test public void everyVisiblePageRoundTripsAndHiddenPagesHaveNoPosition() {
        for (boolean news : new boolean[]{false, true}) for (boolean calls : new boolean[]{false, true}) {
            AyuMainTabsPolicy map = new AyuMainTabsPolicy(news, calls);
            for (int kind = 0; kind < 6; kind++) {
                int position = map.position(kind);
                if (position >= 0) assertEquals(kind, map.kind(position));
                else assertTrue(kind == (news ? 2 : 1) || kind == 4 && !calls);
            }
            assertEquals(calls ? 5 : 4, map.count());
        }
    }

    @Test public void remappingPreservesThePageOrReturnsToChats() {
        for (boolean oldNews : new boolean[]{false, true}) for (boolean oldCalls : new boolean[]{false, true}) {
            AyuMainTabsPolicy oldMap = new AyuMainTabsPolicy(oldNews, oldCalls);
            for (boolean news : new boolean[]{false, true}) for (boolean calls : new boolean[]{false, true}) {
                AyuMainTabsPolicy next = new AyuMainTabsPolicy(news, calls);
                int[] remap = oldMap.positionsIn(next);
                for (int old = 0; old < oldMap.count(); old++) {
                    assertEquals(next.position(oldMap.kind(old)), remap[old]);
                    int selected = oldMap.selectedPositionIn(next, old);
                    assertEquals(remap[old] < 0 ? next.position(0) : remap[old], selected);
                }
            }
        }
    }
}
