package com.example.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.preferences.GnaniScriptMode
import com.example.preferences.SiaPreferences
import com.example.preferences.SttEngineMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GnaniAndSttTest {

    @Test
    fun `hinglish mode uses Prisma v3 transliterate without forcing hi-IN`() {
        val fields = GnaniSttClient.buildFormFields(GnaniScriptMode.HINGLISH_LATIN)
        assertEquals("prisma-v3.0", fields["model"])
        assertEquals("transliterate", fields["format"])
        assertFalse(fields.containsKey("language_code"))
        assertFalse(fields.containsKey("preferred_language"))
        assertFalse(fields.containsKey("itn_native_numerals"))
    }

    @Test
    fun `codemix and english modes send exact Prisma v3 fields`() {
        val codemix = GnaniSttClient.buildFormFields(GnaniScriptMode.CODEMIX)
        assertEquals("prisma-v3.0", codemix["model"])
        assertEquals("hi-IN,en-IN", codemix["language_code"])
        assertEquals("transcribe", codemix["format"])

        val english = GnaniSttClient.buildFormFields(GnaniScriptMode.ENGLISH)
        assertEquals("prisma-v3.0", english["model"])
        assertEquals("en-IN", english["language_code"])
        assertEquals("transcribe", english["format"])
    }

    @Test
    fun `legacy fallback uses en-IN transcribe without prisma-v3`() {
        val legacy = GnaniSttClient.buildFormFields(GnaniScriptMode.HINGLISH_LATIN, useLegacyFallback = true)
        assertFalse(legacy.containsKey("model"))
        assertEquals("en-IN", legacy["language_code"])
        assertEquals("transcribe", legacy["format"])
    }

    @Test
    fun `STT engine and Gnani script preferences default cleanly and persist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SiaPreferences.getInstance(context)

        assertEquals(SttEngineMode.AUTO, prefs.getSttEngineMode())
        assertEquals(GnaniScriptMode.HINGLISH_LATIN, prefs.getGnaniScriptMode())

        prefs.setSttEngineMode(SttEngineMode.GOOGLE_DEFAULT)
        prefs.setGnaniScriptMode(GnaniScriptMode.CODEMIX)
        assertEquals(SttEngineMode.GOOGLE_DEFAULT, prefs.getSttEngineMode())
        assertEquals(GnaniScriptMode.CODEMIX, prefs.getGnaniScriptMode())

        // Reset back to defaults
        prefs.setSttEngineMode(SttEngineMode.AUTO)
        prefs.setGnaniScriptMode(GnaniScriptMode.HINGLISH_LATIN)
    }
}
