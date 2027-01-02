package com.radolyn.ayugram.proxy;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProxyVpnTest {
    @Test public void onlyTheNetworkOfThisAppCounts() throws Exception {
        Path file = Paths.get("src/main/java/com/radolyn/ayugram/proxy/ProxyController.java");
        if (!Files.isRegularFile(file)) file = Paths.get("TMessagesProj").resolve(file);
        String code = new String(Files.readAllBytes(file),StandardCharsets.UTF_8);
        assertFalse(code.contains("getAllNetworks"));
        assertTrue(code.contains("getActiveNetwork()"));
    }
}
