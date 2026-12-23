package com.example.data

import android.content.ContentResolver
import android.net.Uri
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException

/**
 * Bounded streaming RequestBody that uploads directly from a ContentResolver URI
 * in fixed 64 KiB chunks — never loading the full CSV/ZIP into RAM via readBytes().
 */
class StreamingUriRequestBody(
    private val contentResolver: ContentResolver,
    private val uri: Uri,
    private val mediaType: MediaType?,
    private val totalBytesHint: Long,
    private val maxAllowedBytes: Long = MAX_CLIENT_UPLOAD_BYTES,
    private val isCancelled: () -> Boolean = { false },
    private val onProgress: (bytesSent: Long, totalBytes: Long) -> Unit = { _, _ -> }
) : RequestBody() {

    override fun contentType(): MediaType? = mediaType

    override fun contentLength(): Long {
        if (totalBytesHint in 1..maxAllowedBytes) return totalBytesHint
        return -1L
    }

    override fun writeTo(sink: BufferedSink) {
        if (totalBytesHint > maxAllowedBytes) {
            throw IOException("Selected file exceeds ${maxAllowedBytes / (1024 * 1024)} MB upload limit.")
        }
        val input = contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open selected file stream.")

        val buffer = ByteArray(CHUNK_SIZE_BYTES)
        var sent = 0L
        var lastReportedPct = -1

        input.use { stream ->
            while (true) {
                if (isCancelled()) {
                    throw IOException("Upload cancelled by user.")
                }
                val read = stream.read(buffer)
                if (read == -1) break
                sent += read
                if (sent > maxAllowedBytes) {
                    throw IOException("File exceeded ${maxAllowedBytes / (1024 * 1024)} MB safety limit during upload.")
                }
                sink.write(buffer, 0, read)
                val pct = if (totalBytesHint > 0) ((sent * 100L) / totalBytesHint).toInt().coerceIn(0, 100) else -1
                if (pct != lastReportedPct || read < CHUNK_SIZE_BYTES) {
                    lastReportedPct = pct
                    onProgress(sent, totalBytesHint)
                }
            }
            sink.flush()
        }
    }

    companion object {
        const val CHUNK_SIZE_BYTES = 64 * 1024
        const val MAX_CLIENT_UPLOAD_BYTES = 250L * 1024L * 1024L
    }
}
