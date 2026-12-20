package org.museswitcher.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.museswitcher.android.ui.AppLang

class AppLangTest {

    @Test
    fun resolvesStoredLanguagePreferences() {
        assertEquals("id", AppLang.resolve("id-ID"))
        assertEquals("id", AppLang.resolve("id"))
        assertEquals("en", AppLang.resolve("en-US"))
        assertEquals("zh", AppLang.resolve("zh-CN"))
        assertTrue(AppLang.isIndonesian("id-ID"))
        assertFalse(AppLang.isIndonesian("en-US"))
    }

    @Test
    fun indonesianUsesEnglishSourceStrings() {
        // Indonesian must select the English source text so bi() can translate it.
        assertTrue(AppLang.isEnglish("id-ID"))
        assertTrue(AppLang.isEnglish("en-US"))
        assertFalse(AppLang.isEnglish("zh-CN"))
    }

    @Test
    fun translatesStaticStringsAndFallsBackToEnglish() {
        assertEquals("Pengaturan", AppLang.translateId("Settings"))
        assertEquals("Batal", AppLang.translateId("Cancel"))
        assertEquals("Bahasa / Language", AppLang.translateId("Language / 界面语言"))
        // Unknown strings stay in English instead of breaking the UI.
        assertEquals("Some future string", AppLang.translateId("Some future string"))
    }

    @Test
    fun translatesInterpolatedStrings() {
        assertEquals("tersisa 42%", AppLang.translateId("42% left"))
        assertEquals("3 kontainer terisolasi", AppLang.translateId("3 isolated containers"))
        assertEquals(
            "Disetujui otomatis: Bash",
            AppLang.translateId("Auto-approved: Bash"),
        )
        assertEquals(
            "Beralih ke \"Utama\" (tersisa 80%)",
            AppLang.translateId("Switched to \"Utama\" (tersisa 80%)"),
        )
        assertEquals(
            "Mengunduh & memverifikasi SHA-256 (55%)…",
            AppLang.translateId("Downloading & verifying SHA-256 (55%)…"),
        )
        assertEquals(
            "Impor selesai: +2 baru, 1 diperbarui, 3 sesi dipulihkan",
            AppLang.translateId("Imported: +2 new, 1 updated, 3 sessions restored"),
        )
    }

    @Test
    fun biReturnsIndonesianWhenPreferenceIsIndonesian() {
        AppLang.isEnglish("id-ID")
        assertEquals("Pengaturan", AppLang.bi(true, "设置", "Settings"))
        AppLang.isEnglish("en-US")
        assertEquals("Settings", AppLang.bi(true, "设置", "Settings"))
        AppLang.isEnglish("zh-CN")
        assertEquals("设置", AppLang.bi(false, "设置", "Settings"))
    }
}
