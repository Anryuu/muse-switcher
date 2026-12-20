package org.museswitcher.android.webview

import java.net.URLDecoder
import java.util.Base64

/**
 * Pure helpers for saving WebView downloads that Android's DownloadManager
 * cannot handle (blob: and data: URLs produced by web apps such as muse.ai).
 * Kept free of Android APIs so the logic is unit-testable on the JVM.
 */
object WebDownloads {
    /** Hard cap for in-memory blob/data downloads reassembled from the page. */
    const val MAX_DOWNLOAD_BYTES: Int = 25 * 1024 * 1024

    /** Raw bytes per base64 chunk sent from the page (before base64 inflation). */
    const val CHUNK_BYTES: Int = 32 * 1024

    const val MAX_CHUNKS: Int = MAX_DOWNLOAD_BYTES / CHUNK_BYTES + 1

    private val MIME_EXTENSIONS = mapOf(
        "image/png" to "png",
        "image/jpeg" to "jpg",
        "image/gif" to "gif",
        "image/webp" to "webp",
        "image/svg+xml" to "svg",
        "application/pdf" to "pdf",
        "text/plain" to "txt",
        "text/html" to "html",
        "text/csv" to "csv",
        "text/markdown" to "md",
        "application/json" to "json",
        "application/zip" to "zip",
        "audio/mpeg" to "mp3",
        "audio/wav" to "wav",
        "video/mp4" to "mp4",
    )

    /**
     * Makes a page-supplied file name safe to write into the public Downloads
     * folder: strips any path, control characters and leading dots, caps the
     * length, and falls back to a generated name (with a MIME-based extension).
     */
    fun sanitizeFileName(rawName: String?, mimeType: String?): String {
        val base = rawName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.filter { it.code >= 0x20 && it.code != 0x7F }
            ?.replace(Regex("""[<>:"|?*]"""), "_")
            ?.trim()
            ?.trimStart('.')
            ?.take(120)
            ?.trim()
            .orEmpty()
        if (base.isNotEmpty() && base != "." && base != "..") return base
        val ext = MIME_EXTENSIONS[mimeType?.substringBefore(';')?.trim()?.lowercase()]
        return if (ext != null) "muse-download.$ext" else "muse-download"
    }

    /** Extracts filename="..." / filename*=UTF-8''... from a Content-Disposition header. */
    fun fileNameFromContentDisposition(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        Regex("""filename\*\s*=\s*UTF-8''([^;]+)""", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.get(1)?.let {
                return try {
                    URLDecoder.decode(it.trim().trim('"'), "UTF-8")
                } catch (_: Exception) {
                    it.trim().trim('"')
                }
            }
        return Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.get(1)?.trim()
    }

    data class DataUrlPayload(val mimeType: String, val bytes: ByteArray)

    /**
     * Parses a data: URL into bytes, or returns null when malformed or larger
     * than [MAX_DOWNLOAD_BYTES]. Supports base64 and percent-encoded payloads.
     */
    fun parseDataUrl(url: String): DataUrlPayload? {
        if (!url.startsWith("data:", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val meta = url.substring(5, comma)
        val payload = url.substring(comma + 1)
        val isBase64 = meta.endsWith(";base64", ignoreCase = true)
        val mime = meta.removeSuffix(";base64").substringBefore(';')
            .trim().lowercase().ifEmpty { "text/plain" }
        val bytes = try {
            if (isBase64) {
                // Reject oversized payloads before allocating the decoded array.
                if (payload.length > (MAX_DOWNLOAD_BYTES / 3 + 1) * 4 + 4) return null
                Base64.getMimeDecoder().decode(payload)
            } else {
                if (payload.length > MAX_DOWNLOAD_BYTES * 3) return null
                URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8")
                    .toByteArray(Charsets.UTF_8)
            }
        } catch (_: Exception) {
            return null
        }
        if (bytes.size > MAX_DOWNLOAD_BYTES) return null
        return DataUrlPayload(mime, bytes)
    }

    /** True for muse.ai and its subdomains (the only origin allowed to stream downloads). */
    fun isMuseAiHost(host: String?): Boolean {
        val h = host?.lowercase()?.trim().orEmpty()
        return h == "muse.ai" || h.endsWith(".muse.ai")
    }

    /**
     * Maps a page-reported download failure reason to a specific English toast
     * (translated to Indonesian by the AppLang dictionary). Reasons are short
     * codes from the injected download JS; anything unknown stays generic so
     * page-controlled text never reaches the toast verbatim.
     */
    fun errorToastEn(reason: String?): String {
        val r = reason?.trim().orEmpty()
        val http = Regex("""^http_(\d{3})$""").matchEntire(r)
        return when {
            http != null ->
                "Download failed: server rejected the request (HTTP ${http.groupValues[1]})"
            r == "too_large" -> "Download failed: file too large"
            r == "empty" -> "Download failed: empty file"
            r == "fetch_failed" -> "Download failed: could not fetch the file from the page"
            r == "unsupported_scheme" -> "Only HTTPS downloads are supported here"
            else -> "Download failed"
        }
    }

    fun decodeChunk(base64: String): ByteArray? = try {
        if (base64.length > (CHUNK_BYTES / 3 + 1) * 4 + 4) {
            null
        } else {
            Base64.getDecoder().decode(base64).takeIf { it.size <= CHUNK_BYTES }
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Reassembles base64 chunks arriving from the page for one download.
     * Returns the complete bytes once every chunk has arrived, or null while
     * incomplete / when a chunk violates the size limits.
     */
    class ChunkAssembler(private val totalChunks: Int) {
        private val chunks = arrayOfNulls<ByteArray>(totalChunks)
        private var received = 0
        private var totalBytes = 0

        /** True once a chunk violated the limits (vs. merely incomplete). */
        var invalid: Boolean = false
            private set

        val isValidTotal: Boolean get() = totalChunks in 1..MAX_CHUNKS

        fun add(index: Int, bytes: ByteArray): ByteArray? {
            if (!isValidTotal || index !in 0 until totalChunks) { invalid = true; return null }
            if (bytes.size > CHUNK_BYTES) { invalid = true; return null }
            if (chunks[index] != null) { invalid = true; return null }
            totalBytes += bytes.size
            if (totalBytes > MAX_DOWNLOAD_BYTES) { invalid = true; return null }
            chunks[index] = bytes
            received++
            if (received < totalChunks) return null
            val out = ByteArray(totalBytes)
            var offset = 0
            for (chunk in chunks) {
                val part = chunk ?: return null
                part.copyInto(out, offset)
                offset += part.size
            }
            return out
        }
    }
}
