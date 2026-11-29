package dev.strix.core.common.perf

/**
 * Timing marks for the benchmark build only. The benchmark app installs [sink]; every
 * other build leaves it null, and release R8 removes the [mark] calls entirely.
 * Keep details short and free of URLs, headers or other provider data.
 */
object PerfMarks {
    fun interface Sink {
        fun mark(
            event: String,
            detail: String,
        )
    }

    @Volatile
    @JvmField
    var sink: Sink? = null

    val enabled: Boolean get() = sink != null

    @JvmStatic
    fun mark(
        event: String,
        detail: String = "",
    ) {
        sink?.mark(event, detail)
    }
}
