package com.unoone.agent.core.document

import java.io.InputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class BoundedDocumentInputTest {
    private class Endless : InputStream() {
        var count = 0
        override fun read(): Int { count++; return 65 }
    }
    @Test fun oversizedBytesRejectWithoutDrainingUnboundedProvider() {
        val stream = Endless()
        assertTrue(runCatching { BoundedDocumentInput.read(stream, 1024) }.exceptionOrNull() is IOException)
        assertEquals(1025, stream.count)
    }
    @Test fun textTruncationIsHonestAndDoesNotDrainProvider() {
        val stream = Endless()
        val result = PlainTextExtractor.extractBounded(stream, 20)
        assertEquals("A".repeat(20), result.text)
        assertTrue(result.truncated)
        assertTrue(stream.count <= 8192) // bounded UTF-8 reader lookahead
        assertFalse(PlainTextExtractor.extractBounded("exact".byteInputStream(), 5).truncated)
    }
    @Test fun cancellationEscapesBothReaders() {
        val cancelled = { throw CancellationException("stopped") }
        assertTrue(runCatching { BoundedDocumentInput.read(Endless(), 20, cancelled) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { PlainTextExtractor.extractBounded(Endless(), 20, cancelled) }.exceptionOrNull() is CancellationException)
    }
    @Test fun unicodeBoundaryDoesNotSplitSurrogatePair() {
        assertEquals("a", PlainTextExtractor.cap("a😀b", 2))
        val result = PlainTextExtractor.extractBounded("a😀b".byteInputStream(), 2)
        assertEquals("a", result.text)
        assertTrue(result.truncated)
    }
    private fun docx(xml: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in mapOf("[Content_Types].xml" to "<Types/>", "word/document.xml" to xml)) {
                zip.putNextEntry(ZipEntry(name)); zip.write(data.toByteArray()); zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
    @Test fun docxBoundsExtractedParagraphAndRejectsExternalEntities() {
        val xml = "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:p><w:r><w:t>${"A".repeat(10000)}</w:t></w:r></w:p></w:document>"
        assertEquals(21, DocxTemplateProcessor.extractText(docx(xml), 21).length)
        assertTrue(runCatching { DocxTemplateProcessor.extractText(docx("<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]>" + xml)) }.isFailure)
    }
}
