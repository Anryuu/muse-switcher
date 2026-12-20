package org.museswitcher.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.museswitcher.android.webview.WebDownloads
import java.util.Base64

class WebDownloadsTest {

    @Test
    fun sanitizeFileNameStripsPathsAndFallsBack() {
        assertEquals("laporan.pdf", WebDownloads.sanitizeFileName("../../laporan.pdf", "application/pdf"))
        assertEquals("gambar.png", WebDownloads.sanitizeFileName("C:\\temp\\gambar.png", "image/png"))
        assertEquals("muse-download.png", WebDownloads.sanitizeFileName("", "image/png"))
        assertEquals("muse-download", WebDownloads.sanitizeFileName(null, null))
        assertEquals("hidden.txt", WebDownloads.sanitizeFileName("...hidden.txt", "text/plain"))
    }

    @Test
    fun fileNameFromContentDisposition() {
        assertEquals(
            "foto liburan.jpg",
            WebDownloads.fileNameFromContentDisposition(
                "attachment; filename*=UTF-8''foto%20liburan.jpg",
            ),
        )
        assertEquals(
            "data.csv",
            WebDownloads.fileNameFromContentDisposition("attachment; filename=\"data.csv\""),
        )
        assertNull(WebDownloads.fileNameFromContentDisposition(null))
    }

    @Test
    fun parseDataUrlBase64AndPlain() {
        val png = WebDownloads.parseDataUrl("data:image/png;base64,iVBORw0KGgo=")
        assertEquals("image/png", png?.mimeType)
        assertArrayEquals(
            byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10),
            png?.bytes,
        )
        val text = WebDownloads.parseDataUrl("data:text/plain,Halo%20dunia")
        assertEquals("Halo dunia", text?.bytes?.decodeToString())
        assertNull(WebDownloads.parseDataUrl("https://example.com/file.png"))
        assertNull(WebDownloads.parseDataUrl("data:image/png;base64,!!!not-base64!!!"))
    }

    @Test
    fun chunkAssemblerReassemblesAndEnforcesLimits() {
        val assembler = WebDownloads.ChunkAssembler(2)
        val first = WebDownloads.decodeChunk(Base64.getEncoder().encodeToString("halo ".toByteArray()))
        val second = WebDownloads.decodeChunk(Base64.getEncoder().encodeToString("dunia".toByteArray()))
        assertNull(assembler.add(0, first!!))
        assertEquals("halo dunia", assembler.add(1, second!!)?.decodeToString())

        // Duplicate / out-of-range chunks are rejected.
        val dup = WebDownloads.ChunkAssembler(1)
        dup.add(0, byteArrayOf(1))
        assertNull(dup.add(0, byteArrayOf(2)))
        assertNull(WebDownloads.ChunkAssembler(0).add(0, byteArrayOf(1)))
        assertNull(WebDownloads.decodeChunk("!!!"))
    }
}
