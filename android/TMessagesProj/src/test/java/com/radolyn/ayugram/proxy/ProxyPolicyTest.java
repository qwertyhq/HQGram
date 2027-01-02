package com.radolyn.ayugram.proxy;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ProxyPolicyTest {
    @Test public void manualEnableIsPausedAndRestoredOnVpnChanges() {
        ProxyController.onApplied(false);
        ProxyController.onApplied(true);
        assertTrue(ProxyController.needsRefresh(ProxyPolicy.effective(true,true,true)));
        ProxyController.onApplied(false);
        assertFalse(ProxyController.needsRefresh(ProxyPolicy.effective(true,true,true)));
        assertTrue(ProxyController.needsRefresh(ProxyPolicy.effective(true,true,false)));
        assertFalse(ProxyController.needsRefresh(ProxyPolicy.effective(false,true,false)));
    }

    @Test public void vpnChangesEffectiveStateWithoutLosingChoice() {
        assertTrue(ProxyPolicy.effective(true,false,true));
        assertFalse(ProxyPolicy.effective(true,true,true));
        assertTrue(ProxyPolicy.effective(true,true,false));
        assertFalse(ProxyPolicy.effective(false,true,false));
        assertFalse(ProxyPolicy.effective(false,false,true));
        assertTrue(ProxyPolicy.effective(true,true,false));
    }
    @Test public void disabledWhileVpnStaysDisabledAfterVpnEnds() {
        boolean chosen=true;
        assertFalse(ProxyPolicy.effective(chosen,true,true));
        chosen=false;
        assertFalse(ProxyPolicy.effective(chosen,true,false));
    }
    @Test public void onlyPinnedOrderOverridesNativeOrder() {
        ProxyPolicy.Metadata m=new ProxyPolicy.Metadata();
        assertTrue(m.pin(Arrays.asList("b","a"),true));
        assertEquals(Arrays.asList("b","a","c"),m.sort(Arrays.asList("c","a","b")));
        assertEquals(Arrays.asList("b","c"),m.sort(Arrays.asList("c","b")));
        assertTrue(m.pin(List.of("b"),false));
        assertEquals(Arrays.asList("a","c","b"),m.sort(Arrays.asList("c","b","a")));
    }
    @Test public void pinLimitAtomicAndRenameSanitized() {
        ProxyPolicy.Metadata m=new ProxyPolicy.Metadata();
        List<String> keys=new ArrayList<>(); for(int i=0;i<10;i++)keys.add("p"+i);
        assertTrue(m.pin(keys,true));
        assertFalse(m.pin(Arrays.asList("p0","extra"),true));
        assertFalse(m.pinned.contains("extra"));
        m.name("p0","  Home\n\u202e proxy  ");
        assertEquals("Home proxy",m.names.get("p0"));
        m.name("p0"," ");assertFalse(m.names.containsKey("p0"));
        m.name("p0","a".repeat(200));assertEquals(80,m.names.get("p0").length());
        m.remove("p0");assertFalse(m.pinned.contains("p0"));assertFalse(m.names.containsKey("p0"));
    }
}
