package dev.strix.core.network.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CategoryIndexTest {
    @Test
    fun exactMatchesUseCategoryPriorityIncludingTheFirstAndLastRows() {
        val index = CategoryIndex("alpha\tnews\nalphahd\tsports,xxx\nzulu\tmusic\n".toByteArray())
        assertEquals("News", index.category("alpha"))
        assertEquals("Adulte", index.category("alphahd"))
        assertEquals("Musique", index.category("zulu"))
        for (absent in listOf("", "a", "alph", "alphax", "zz")) assertNull(index.category(absent))
    }
}
