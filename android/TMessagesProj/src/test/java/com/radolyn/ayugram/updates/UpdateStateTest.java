package com.radolyn.ayugram.updates;

import java.io.File;
import java.nio.file.Files;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class UpdateStateTest {
    @Rule public TemporaryFolder cache = new TemporaryFolder();
    @Test public void states() {
        for (UpdateState s : UpdateState.values()) assertEquals(s == UpdateState.DOWNLOADING || s == UpdateState.VERIFYING,s.busy());
    }
    @Test public void restartAndCancelledInstaller() throws Exception {
        File file = cache.newFile("HQGram-1-74701-arm64.apk");
        Files.write(file.toPath(),new byte[]{1,2});
        for (int i=0; i<3; i++) assertEquals(UpdateState.READY, UpdateState.restore(cache.getRoot(),file,2,
                apk -> Files.readAllBytes(apk.toPath())[1] == 2));
        assertEquals(UpdateState.AVAILABLE,UpdateState.restore(cache.getRoot(),file,2,apk -> false));
        assertFalse(file.exists());
    }
    @Test public void replacementAndUpgrade() throws Exception {
        File before = cache.newFile("old.apk"), after = new File(cache.getRoot(),"new.apk");
        assertEquals(UpdateState.AVAILABLE,UpdateState.restore(cache.getRoot(),after,1,apk -> true));
        assertFalse(before.exists());
        Files.write(after.toPath(),new byte[]{1});
        assertEquals(UpdateState.AVAILABLE,UpdateState.restore(cache.getRoot(),after,3,apk -> true));
        assertFalse(after.exists());
        cache.newFile("new.apk");
        assertEquals(UpdateState.NONE,UpdateState.restore(cache.getRoot(),null,0,apk -> true));
        assertFalse(after.exists());
    }
}
