package com.unoone.agent.voice.recorder

import java.io.ByteArrayOutputStream

/** Overflow discards the entire capture; never decode an unknowingly clipped utterance. */
internal class BoundedCaptureBuffer(private val maxBytes: Int) {
    init { require(maxBytes > 0) }
    private val bytes = ByteArrayOutputStream(minOf(maxBytes, 65536))
    fun append(source: ByteArray, count: Int): Boolean {
        require(count in 0..source.size)
        if (count > maxBytes - bytes.size()) { bytes.reset(); return false }
        bytes.write(source, 0, count)
        return true
    }
    fun reset() = bytes.reset()
    fun toByteArray(): ByteArray = bytes.toByteArray()
}
