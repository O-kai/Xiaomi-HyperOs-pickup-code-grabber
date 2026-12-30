package io.github.okaidev.pickupcode;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/** 拆分后的纯逻辑类回归：确保从巨型类搬出来后行为与原来一致。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class SplitLogicTest {

    @Test public void widgetThemeMathKeepsPaletteMapping() {
        assertEquals(0, WidgetThemeMath.paletteIndex("single"));
        assertEquals(1, WidgetThemeMath.paletteIndex("rainbow"));
        assertEquals(5, WidgetThemeMath.paletteIndex("custom"));
        assertEquals("rainbow", WidgetThemeMath.paletteKey(1));
        assertEquals("single", WidgetThemeMath.paletteKey(99));
        assertEquals("雨后彩虹", WidgetThemeMath.paletteLabel("rainbow", 0));
        assertEquals("#123456", WidgetThemeMath.paletteLabel("custom", 0xFF123456));
        assertTrue(WidgetThemeMath.contrast(0xFFFFFFFF, 0xFF000000) > 20f);
        int readable = WidgetThemeMath.readableOn(0xFFFFFFFF, 0xFFFFFFFF);
        assertTrue(WidgetThemeMath.contrast(readable, 0xFFFFFFFF) >= 2.6f);
    }

    @Test public void widgetAlphaChipColorsFollowTheme() {
        assertEquals(0x00FFFFFF, WidgetThemeMath.alphaChipColor(true, 0));
        assertEquals(0xFFFFFFFF, WidgetThemeMath.alphaChipColor(true, 100));
        assertEquals(0xFF3A3A3E, WidgetThemeMath.alphaChipBg(true, 0));
        assertEquals(0xFFFFFFFF, WidgetThemeMath.alphaChipBg(true, 100));
    }

    @Test public void todoContentBuildsModesAndSource() {
        assertEquals("1234", TodoContent.buildContent(TodoContent.MODE_MIN, "", "1234", "菜鸟", "驿站", "t"));
        assertEquals("取件码 1234｜菜鸟｜驿站｜t",
                TodoContent.buildContent(TodoContent.MODE_FULL, "", "1234", "菜鸟", "驿站", "t"));
        assertEquals("A 1234 B", TodoContent.buildContent(TodoContent.MODE_CUSTOM,
                "A {code} B", "1234", "菜鸟", "驿站", "t"));
        assertEquals("取件码 1234", TodoContent.buildTitle("1234", "取件码 1234｜菜鸟｜驿站"));
        assertEquals("菜鸟驿站", TodoContent.resolveSource(null, "【菜鸟驿站】取件码 1-2-3"));
        assertTrue(TodoContent.isValidCode("1-2-3"));
        assertFalse(TodoContent.isValidCode("a b"));
        assertEquals("a''b", TodoContent.escape("a'b"));
    }
}
