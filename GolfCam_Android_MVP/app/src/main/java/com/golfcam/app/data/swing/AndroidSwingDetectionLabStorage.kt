package com.golfcam.app.data.swing

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.golfcam.app.data.golfCamMoshi
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AndroidSwingLabVideoImporter(context: Context) : SwingLabVideoImporter {
    private val resolver = context.contentResolver
    private val cache = SwingLabImportCache(File(context.cacheDir, "swing-detection-lab"))

    override suspend fun import(sourceId: String): SwingLabVideo = withContext(Dispatchers.IO) {
        val uri = Uri.parse(sourceId)
        val metadata = resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    .takeIf { it >= 0 }
                    ?.let(cursor::getString)
            } else null
        }
        val displayName = metadata ?: uri.lastPathSegment ?: "selected-video.mp4"
        val mimeType = resolver.getType(uri)
        val input = resolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Selected video cannot be opened")
        cache.import(displayName, mimeType, input)
    }

    fun clear() = cache.clear()
}

class AndroidSwingLabLabelStore(context: Context) : SwingLabLabelStore {
    private val output = File(context.filesDir, "debug/swing-detection-labels.jsonl")
    private val adapter = golfCamMoshi.adapter(SwingLabLabelRecord::class.java)
    private val writeMutex = Mutex()

    override suspend fun save(record: SwingLabLabelRecord) = writeMutex.withLock {
        withContext(Dispatchers.IO) {
            output.parentFile?.mkdirs()
            output.appendText(adapter.toJson(record) + "\n", Charsets.UTF_8)
        }
    }
}

class AndroidSwingLabBatchStore(context: Context) : SwingLabBatchStore {
    private val output = File(context.filesDir, "debug/swing-detection-dataset.json")
    private val adapter = golfCamMoshi.adapter(SwingLabBatchDataset::class.java)

    override suspend fun load(): SwingLabBatchDataset = withContext(Dispatchers.IO) {
        if (!output.isFile) SwingLabBatchDataset()
        else adapter.fromJson(output.readText(Charsets.UTF_8)) ?: SwingLabBatchDataset()
    }

    override suspend fun save(dataset: SwingLabBatchDataset) {
        withContext(Dispatchers.IO) {
            output.parentFile?.mkdirs()
            val temporary = File(output.parentFile, "${output.name}.part")
            temporary.writeText(adapter.toJson(dataset), Charsets.UTF_8)
            try {
                Files.move(
                    temporary.toPath(),
                    output.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                Files.move(
                    temporary.toPath(),
                    output.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } finally {
                temporary.delete()
            }
        }
    }
}
