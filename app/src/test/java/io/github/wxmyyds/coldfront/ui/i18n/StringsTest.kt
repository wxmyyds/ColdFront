package io.github.wxmyyds.coldfront.ui.i18n

import io.github.wxmyyds.coldfront.data.AppLanguage
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class StringsTest {
    @Test
    fun `explicit language overrides system locale`() {
        assertSame(EnStrings, stringsFor(Locale.CHINA, AppLanguage.ENGLISH))
        assertSame(ZhStrings, stringsFor(Locale.TAIWAN, AppLanguage.SIMPLIFIED_CHINESE))
        assertSame(ZhHantStrings, stringsFor(Locale.US, AppLanguage.TRADITIONAL_CHINESE))
    }

    @Test
    fun `diagnostic UUID overflow count is localized in all language tables`() {
        assertEquals("另有 1 项", ZhStrings.diagMoreCount.format(Locale.ROOT, 1))
        assertEquals("另有 12 项", ZhStrings.diagMoreCount.format(Locale.ROOT, 12))
        assertEquals("+1 more", EnStrings.diagMoreCount.format(Locale.ROOT, 1))
        assertEquals("+12 more", EnStrings.diagMoreCount.format(Locale.ROOT, 12))
        assertEquals("+4 more", stringsFor(Locale.CHINA, AppLanguage.ENGLISH).diagMoreCount.format(Locale.ROOT, 4))
        assertEquals("另有 4 项", stringsFor(Locale.US, AppLanguage.SIMPLIFIED_CHINESE).diagMoreCount.format(Locale.ROOT, 4))
        assertEquals("另有 4 項", stringsFor(Locale.US, AppLanguage.TRADITIONAL_CHINESE).diagMoreCount.format(Locale.ROOT, 4))
    }

    @Test
    fun `system language uses Chinese script before regional defaults`() {
        for (tag in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-CN")) {
            assertSame(tag, ZhHantStrings, stringsFor(Locale.forLanguageTag(tag)))
        }
        for (tag in listOf("zh", "zh-CN", "zh-SG", "zh-Hans-HK")) {
            assertSame(tag, ZhStrings, stringsFor(Locale.forLanguageTag(tag)))
        }
        assertSame(EnStrings, stringsFor(Locale.FRANCE))
        assertSame(ZhHantStrings, stringsFor(Locale.TAIWAN))
    }
}
