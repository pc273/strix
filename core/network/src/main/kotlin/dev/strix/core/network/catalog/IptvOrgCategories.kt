package dev.strix.core.network.catalog

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.strix.core.model.ChannelCategory
import javax.inject.Inject

/** Offline snapshot of the iptv-org database. Refreshed with tools/update-channel-categories.py. */
class IptvOrgCategories
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val index by lazy {
            context.assets.open("channel-categories.tsv").use { CategoryIndex(it.readBytes()) }
        }

        fun category(normalizedGuideId: String): String? = index.category(normalizedGuideId)
    }

/** The sorted ASCII table and one offset per row fit in under 1 MiB on the TV. */
internal class CategoryIndex(
    private val bytes: ByteArray,
) {
    private val starts = IntArray(bytes.count { it == NEWLINE })

    init {
        var row = 0
        for (i in bytes.indices) {
            if (bytes[i] == NEWLINE && i + 1 < bytes.size) starts[++row] = i + 1
        }
    }

    fun category(id: String): String? {
        var low = 0
        var high = starts.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val start = starts[mid]
            var i = 0
            while (i < id.length && bytes[start + i].toInt() == id[i].code) i++
            val byte = bytes[start + i]
            if (i == id.length && byte == TAB) {
                val end = starts.getOrNull(mid + 1)?.minus(1) ?: bytes.lastIndex
                val categories = bytes.decodeToString(start + i + 1, end)
                return ChannelCategory.fromIptvOrg(categories.split(','))?.label
            }
            if (i < id.length && byte.toInt() < id[i].code) low = mid + 1 else high = mid - 1
        }
        return null
    }

    private companion object {
        const val TAB: Byte = 9
        const val NEWLINE: Byte = 10
    }
}
