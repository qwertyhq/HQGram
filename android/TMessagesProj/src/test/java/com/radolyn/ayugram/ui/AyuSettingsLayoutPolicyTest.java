package com.radolyn.ayugram.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuSettingsLayoutPolicyTest {
    @Test public void columnsFitFoldAndLargeText() {
        assertEquals(320,AyuSettingsLayoutPolicy.contentWidth(320,1f));
        assertEquals(560,AyuSettingsLayoutPolicy.contentWidth(1200,1f));
        assertEquals(1120,AyuSettingsLayoutPolicy.contentWidth(2400,2f));
        assertEquals(0,AyuSettingsLayoutPolicy.contentWidth(0,2f));
    }

    @Test public void dialogIsInsideItsOwningPane() {
        assertEquals(288,AyuSettingsLayoutPolicy.dialogWidth(320,1f));
        assertEquals(560,AyuSettingsLayoutPolicy.dialogWidth(1000,1f));
        assertEquals(450,AyuSettingsLayoutPolicy.dialogLeft(360,740,560,1200));
        assertEquals(0,AyuSettingsLayoutPolicy.dialogLeft(0,320,320,320));
        assertEquals(688,AyuSettingsLayoutPolicy.dialogLeft(900,400,312,1000));
    }
}
