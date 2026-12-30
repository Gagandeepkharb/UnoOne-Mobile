package com.unoone.agent.core.document

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException

object BoundedDocumentInput {
    const val MAX_HTML_BYTES = 1024 * 1024
    const val MAX_OFFICE_BYTES = 16 * 1024 * 1024
    const val MAX_PDF_BYTES = 32 * 1024 * 1024

    /** Reject oversize input rather than silently parsing a broken partial archive/document. */
    fun read(input: InputStream, maxBytes: Int, checkCancelled: () -> Unit = {}): ByteArray {
        require(maxBytes > 0)
        val out = ByteArrayOutputStream(minOf(maxBytes, 8192))
        val buffer = ByteArray(8192)
        while (true) {
            checkCancelled()
            val count = input.read(buffer, 0, minOf(buffer.size, maxBytes - out.size() + 1))
            if (count < 0) return out.toByteArray()
            if (count == 0) continue
            if (count > maxBytes - out.size()) throw IOException("Document exceeds the input safety limit")
            out.write(buffer, 0, count)
        }
    }
}
