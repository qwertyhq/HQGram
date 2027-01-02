package com.radolyn.ayugram.updates;

import java.net.URL;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReleasePolicyTest {
    @Test public void clockRollback() {
        assertTrue(ReleasePolicy.due(100, 101, true));
        assertFalse(ReleasePolicy.due(100, 101, false));
        assertFalse(ReleasePolicy.due(100, 100, true));
    }

    @Test public void phoneNotes() {
        String body = "Intro\n\n| A | B |\n|---|---|\n| x | `y.apk` |\n\n**Во всех версиях**\n- **Значки:** [восемь](https://e.x/a) `HQ`.\n\n"
                + "**Android 74603**\r\n- Окно обновления.\n\n**macOS и Windows, сборка 1**\n- Не для телефона.\n\n> Цитата\n\n**SHA-256**\n```\nabc\n```\n";
        assertEquals("**Во всех версиях**\n• **Значки:** восемь HQ.\n\n**Android 74603**\n• Окно обновления.", ReleasePolicy.notes(body));
        assertEquals("Просто текст\n\n**Заголовок**\n• пункт", ReleasePolicy.notes("Просто текст\n\n| a |\n\n## Заголовок\n* пункт\n"));
        assertEquals("**Android**\n• Окно.", ReleasePolicy.notes("Что нового\n\nAndroid:\n- Окно.\n\nMac и Windows:\n- Другое.\n"));
        assertEquals("", ReleasePolicy.notes(""));
    }
    @Test public void assets() throws Exception {
        assertEquals(74600, ReleasePolicy.version("HQGram-13.4.6-74600-arm64.apk"));
        assertEquals(0, ReleasePolicy.version("HQGram-13.4.6-74600-x86.apk"));
        assertFalse(ReleasePolicy.allowed(new URL("https://github.com@evil.example/a"), false));
        assertFalse(ReleasePolicy.allowed(new URL("http://release-assets.githubusercontent.com/a"), true));
        assertTrue(ReleasePolicy.allowed(new URL("https://release-assets.githubusercontent.com/a"), true));
        assertFalse(ReleasePolicy.due(86400000, 1, true));
        assertTrue(ReleasePolicy.due(86400001, 1, true));
        assertFalse(ReleasePolicy.due(86400001, 1, false));
    }
}
