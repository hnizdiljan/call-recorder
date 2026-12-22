package cz.hnizdil.callrecorder.i18n

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class LanguageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After fun backToCzech() {
        Texts.language = AppLanguage.CZECH
        Texts.output = AppLanguage.CZECH.locale
    }

    private fun phoneIn(language: String) {
        RuntimeEnvironment.setQualifiers("+$language")
        Texts.load(context)
    }

    @Test fun followsThePhone() {
        phoneIn("pl")
        assertEquals(AppLanguage.POLISH, Texts.language)
        assertEquals("pl", Texts.output.language)
    }

    /** Aplikace německy neumí, shrnutí ale německy být můžou. */
    @Test fun unknownLanguageIsEnglishButSummariesFollowThePhone() {
        phoneIn("de")
        assertEquals(AppLanguage.ENGLISH, Texts.language)
        assertEquals("de", Texts.output.language)
    }

    @Test fun choiceWinsOverThePhone() {
        phoneIn("en")
        assertNull(Texts.chosen(context))
        Texts.choose(context, AppLanguage.POLISH)
        Texts.load(context)
        assertEquals(AppLanguage.POLISH, Texts.chosen(context))
        assertEquals("pl", Texts.output.language)
        Texts.choose(context, null)
        assertNull(Texts.chosen(context))
    }

    private fun installed(updated: Boolean) {
        val info = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName)
        info.firstInstallTime = 1000
        info.lastUpdateTime = if (updated) 2000 else 1000
        context.getDatabasePath(AppDatabase.NAME).apply { parentFile!!.mkdirs(); createNewFile() }
    }

    /** Po vymazání dat aplikace není co zachovávat, jazyk se řídí telefonem. */
    @Test fun clearedAppFollowsThePhone() {
        installed(updated = true)
        context.getDatabasePath(AppDatabase.NAME).delete()
        Texts.keepCzechAfterUpdate(context)
        assertNull(Texts.chosen(context))
    }

    /** Zdroje po volbě vracejí ještě starý jazyk; oznámení vytvořené hned po aktualizaci by zůstalo anglicky. */
    @Test fun choiceAppliesAtOnce() {
        phoneIn("en")
        installed(updated = true)
        Texts.keepCzechAfterUpdate(context)
        Texts.load(context)
        assertEquals(AppLanguage.CZECH, Texts.language)
        assertEquals("cs", Texts.output.language)
    }

    @Test fun whisperDetectsLanguageOutsideCzech() {
        val azure = AzureSettings()
        assertEquals(listOf("cs", "auto", "auto"), listOf("cs", "en", "pl").map(azure::speechLanguage))
        assertEquals("auto", azure.copy(whisperAutoLanguage = true).speechLanguage("cs"))
        assertEquals("en", azure.copy(whisperAutoLanguage = false).speechLanguage("en"))
    }

    @Test fun updateKeepsCzechOnce() {
        installed(updated = true)
        Texts.keepCzechAfterUpdate(context)
        assertEquals(AppLanguage.CZECH, Texts.chosen(context))
        Texts.choose(context, null)
        Texts.keepCzechAfterUpdate(context)
        assertNull(Texts.chosen(context))
    }

    @Test fun newInstallFollowsThePhone() {
        installed(updated = false)
        Texts.keepCzechAfterUpdate(context)
        assertNull(Texts.chosen(context))
        assertTrue(File(context.noBackupFilesDir, "language").exists())
    }
}
