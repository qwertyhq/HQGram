package com.radolyn.ayugram.theme;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.*;

public class AyuMonetColorParserTest {
    @Test public void resolvesPaletteFamiliesAndExtremeShades() {
        assertEquals(Integer.valueOf(0xff123456), AyuMonetColorParser.resolve("n1_1000", (family, shade) -> {
            assertEquals("n1", family);
            assertEquals(1000, shade);
            return 0xff123456;
        }));
    }

    @Test public void alphaUsesNagramByteUnits() {
        assertEquals(Integer.valueOf(0x50123456), AyuMonetColorParser.resolve(" a1_200 (a=80) ", (family, shade) -> 0xff123456));
    }

    @Test public void brightnessPreservesAlpha() {
        assertEquals(Integer.valueOf(0x40402010), AyuMonetColorParser.resolve("n2_400_50", (family, shade) -> 0x40804020));
    }

    @Test public void unknownAndNumericValuesRemainForTheOfficialParser() {
        assertNull(AyuMonetColorParser.resolve("-1", (family, shade) -> 0));
        assertNull(AyuMonetColorParser.resolve("a4_600", (family, shade) -> 0));
        assertNull(AyuMonetColorParser.resolve("n3_600", (family, shade) -> 0));
        assertNull(AyuMonetColorParser.resolve("a1_777", (family, shade) -> 0));
        assertNull(AyuMonetColorParser.resolve("monetUnknown", (family, shade) -> 0));
    }

    @Test public void semanticColorsKeepRedAndGreenDistinguishable() {
        assertEquals(Integer.valueOf(0xffB3261E), AyuMonetColorParser.resolve("monetRedLight", (family, shade) -> 0));
        assertEquals(Integer.valueOf(0xff4CAF50), AyuMonetColorParser.resolve("monetGreenCall", (family, shade) -> 0));
    }

    @Test public void eachResolutionReadsThePaletteAgain() {
        int[] color = {0xff010203};
        AyuMonetColorParser.Palette palette = (family, shade) -> color[0];
        assertEquals(Integer.valueOf(0xff010203), AyuMonetColorParser.resolve("a1_600", palette));
        color[0] = 0xffaabbcc;
        assertEquals(Integer.valueOf(0xffaabbcc), AyuMonetColorParser.resolve("a1_600", palette));
    }

    @Test public void everyBundledDynamicColorResolves() throws Exception {
        Path root = Paths.get("").toAbsolutePath();
        Path assets = null;
        while (root != null) {
            for (String relative : new String[]{"src/main/assets", "TMessagesProj/src/main/assets"}) {
                Path candidate = root.resolve(relative);
                if (Files.exists(candidate.resolve("monet_light.attheme"))) assets = candidate;
            }
            if (assets != null) break;
            root = root.getParent();
        }
        assertNotNull("Bundled Monet assets must be available to the tests", assets);
        for (String kind : new String[]{"light", "dark", "black"}) {
            int resolved = 0;
            for (String line : Files.readAllLines(assets.resolve("monet_" + kind + ".attheme"))) {
                if (line.startsWith("//") || !line.contains("=")) continue;
                String value = line.substring(line.indexOf('=') + 1);
                if (value.matches("-?\\d+|#[0-9a-fA-F]+")) continue;
                assertNotNull(kind + " " + line, AyuMonetColorParser.resolve(value, (family, shade) -> 0xff123456));
                resolved++;
            }
            assertTrue("Most colors must follow the system palette", resolved > 700);
        }
    }
}
