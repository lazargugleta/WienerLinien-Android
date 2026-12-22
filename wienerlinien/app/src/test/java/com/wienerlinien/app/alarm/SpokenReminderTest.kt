package com.wienerlinien.app.alarm

import android.content.Context
import android.content.res.AssetManager
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class SpokenReminderTest {

    private fun contextWithClips(vararg clips: String): Context {
        val assetManager = mock<AssetManager> { on { list("speech") } doReturn arrayOf(*clips) }
        return mock { on { assets } doReturn assetManager }
    }

    @Test
    fun clipNames_matchTheFilesFromTheGenerator() {
        assertThat(SpokenReminder.clipNames(" 13a ", 3))
            .containsExactly("line_13A.mp3", "minutes_3.mp3").inOrder()
    }

    @Test
    fun isAvailable_needsBothClips() {
        val context = contextWithClips("line_U1.mp3", "minutes_3.mp3")

        assertThat(SpokenReminder.isAvailable(context, "U1", 3)).isTrue()
        assertThat(SpokenReminder.isAvailable(context, "U1", 5)).isFalse()
        assertThat(SpokenReminder.isAvailable(context, "WLB", 3)).isFalse()
    }

    @Test
    fun isAvailable_isFalseWithoutClips() {
        assertThat(SpokenReminder.isAvailable(contextWithClips(), "U1", 3)).isFalse()
    }
}
