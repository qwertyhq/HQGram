package com.radolyn.ayugram.messages;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;

public class AyuArchivePathTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void acceptsAndroidPrefixAliasButRejectsAccountAndCacheLinks() throws Exception {
        Path root = temp.newFolder().toPath();
        Path real = Files.createDirectories(root.resolve("data/files"));
        File alias = Files.createSymbolicLink(root.resolve("alias"), real).toFile();
        Path account = Files.createDirectories(alias.toPath().resolve("ayu-attachments/10"));
        Path second = Files.createDirectories(alias.toPath().resolve("ayu-attachments/20"));
        Path valid = Files.createFile(account.resolve("item"));
        Path cache = Files.createFile(root.resolve("cache"));
        Path link = Files.createSymbolicLink(account.resolve("escape"), cache);
        Path other = Files.createSymbolicLink(account.resolveSibling("30"), second);
        assertTrue(AyuArchivePath.safe(alias, account.toFile(), valid.toFile()));
        assertTrue(AyuArchivePath.safe(alias, account.toFile(), account.resolve("new").toFile()));
        assertFalse(AyuArchivePath.safe(alias, account.toFile(), link.toFile()));
        assertFalse(AyuArchivePath.safe(alias, account.toFile(), second.resolve("item").toFile()));
        assertFalse(AyuArchivePath.safe(alias, other.toFile(), other.resolve("item").toFile()));
        assertFalse(AyuArchivePath.safe(alias, account.toFile(), account.resolve("../20/item").toFile()));
    }
}
