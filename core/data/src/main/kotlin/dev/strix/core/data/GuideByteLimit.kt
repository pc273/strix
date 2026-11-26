package dev.strix.core.data

import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException

/** Bounds decompressed guide bytes, including streams with unknown content length. */
internal class GuideByteLimit(input: InputStream, private val limit: Long) : FilterInputStream(input) {
    private var used = 0L
    init { require(limit >= 0 && limit < Long.MAX_VALUE) }
    private fun remaining(): Long {
        if (used > limit) throw IOException("Guide exceeds size limit")
        return limit - used + 1
    }
    private fun account(count: Long) {
        if (count > 0) { used += count; if (used > limit) throw IOException("Guide exceeds size limit") }
    }
    override fun read(): Int { remaining(); return super.read().also { if (it >= 0) account(1) } }
    override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, minOf(len.toLong(), remaining()).toInt()).also { if (it > 0) account(it.toLong()) }
    override fun skip(n: Long): Long = if (n <= 0) 0 else super.skip(minOf(n, remaining())).also(::account)
    override fun markSupported(): Boolean = false
    override fun mark(readlimit: Int) {}
    override fun reset() { throw IOException("Mark/reset not supported") }
}
