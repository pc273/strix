package dev.strix.core.data

import com.google.common.truth.Truth.assertThat
import dev.strix.core.database.dao.EpgChannelName
import org.junit.Test

class XmltvChannelMatcherTest {
    @Test
    fun matchesNumericGuideIdsByNameWhileKeepingHdDistinct() {
        val matcher = XmltvChannelMatcher(
            listOf(
                EpgChannelName("Zee Marathi HD (720p)", "ZeeMarathi.in@HD"),
                EpgChannelName("Zee Marathi (576p)", "ZeeMarathi.in@SD"),
            ),
        )
        matcher.onChannel("42", "Zee Marathi HD")
        matcher.onChannel("43", "Zee Marathi")

        assertThat(matcher.match("42")).isEqualTo("zeemarathiinhd")
        assertThat(matcher.match("43")).isEqualTo("zeemarathiinsd")
    }

    @Test
    fun declaredIdsTakePrecedenceAndAmbiguousNamesRemainUnmatched() {
        val catalogue = listOf(
            EpgChannelName("Example HD", "Example.in@HD"),
            EpgChannelName("Another", "Another.in"),
        )
        val matcher = XmltvChannelMatcher(catalogue)
        matcher.onChannel("42", "Example HD")
        matcher.onChannel("exampleinhd", null)
        matcher.onChannel("43", "Another")
        matcher.onChannel("44", "Another")

        assertThat(matcher.match("exampleinhd")).isEqualTo("exampleinhd")
        assertThat(matcher.match("42")).isNull()
        assertThat(matcher.match("43")).isNull()
        assertThat(matcher.match("44")).isNull()
    }
}
