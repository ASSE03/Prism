package com.prism.music

import com.prism.music.ui.screens.minutesTotal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.8.9's check (Rewind on the A16 in German and Arabic): the listening time's word was "minutes" in every language,
 * on Rewind's minutes slide, its top-artist figures, Replay's headline and the share card. It comes from the
 * language's own plural now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MinutesWordTest {
    @Before fun freshLanguage() { Strings.resources = null }
    @After fun forgetLanguage() { Strings.resources = null }

    @Test fun englishSaysMinutesAndOneMinute() {
        assertEquals("1,204 minutes", minutesTotal(1_204 * 60_000L).full)
        assertEquals("1 minute", minutesTotal(60_000L).full)
    }

    @Test @Config(qualifiers = "de") fun germanSaysMinuten() {
        assertEquals("Minuten", minutesTotal(1_204 * 60_000L).unit)
        assertEquals("Minute", minutesTotal(60_000L).unit)
    }

    @Test @Config(qualifiers = "ar-rEG") fun arabicIsNotEnglish() {
        assertNotEquals("minutes", minutesTotal(1_204 * 60_000L).unit)
    }
}
