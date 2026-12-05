package com.photo360.camera.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ExportValidationResult(
    val isValid: Boolean,
    val width: Int,
    val height: Int,
    val hasGPanoXmp: Boolean,
    val error: String? = null
)

sealed class ExportResult {
    data class Success(
        val mediaUri: Uri,
        val width: Int,
        val height: Int,
        val durationMs: Long
    ) : ExportResult()

    data class Failure(val reason: String) : ExportResult()
}

/**
 * Validates 2:1 equirectangular dimensions & GPano XMP metadata, exports full-resolution
 * JPEGs to Android MediaStore (preserving metadata), and builds FileProvider share intents.
 */
class PanoramaExportManager {

    fun validateExportFile(file: File): ExportValidationResult {
        if (!file.exists() || file.length() <= 0L) {
            return ExportValidationResult(false, 0, 0, false, "Panorama file missing or empty.")
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0 || w != h * 2) {
            return ExportValidationResult(false, w, h, false, "Invalid aspect ratio ($w x $h); expected 2:1.")
        }
        val xmp = ExifInterface(file.absolutePath).getAttribute(ExifInterface.TAG_XMP) ?: ""
        val hasGPano = hasValidGPanoTags(xmp)
        if (!hasGPano) {
            return ExportValidationResult(false, w, h, false, "Missing required GPano equirectangular XMP tags.")
        }
        return ExportValidationResult(true, w, h, true)
    }

    suspend fun exportToMediaStore(
        context: Context,
        panoramaFile: File,
        displayName: String = "PANO_360_${System.currentTimeMillis()}.jpg"
    ): ExportResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val check = validateExportFile(panoramaFile)
        if (!check.isValid) {
            return@withContext ExportResult.Failure(check.error ?: "Validation failed")
        }

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.WIDTH, check.width)
            put(MediaStore.Images.Media.HEIGHT, check.height)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/360PhotoCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext ExportResult.Failure("MediaStore insert returned null.")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                panoramaFile.inputStream().use { input -> input.copyTo(out) }
            } ?: return@withContext ExportResult.Failure("Failed to open MediaStore output stream.")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }

            ExportResult.Success(
                mediaUri = uri,
                width = check.width,
                height = check.height,
                durationMs = System.currentTimeMillis() - startMs
            )
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            ExportResult.Failure(t.message ?: "Export failed")
        }
    }

    fun createShareIntent(context: Context, panoramaFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", panoramaFile)
        return Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    companion object {
        fun hasValidGPanoTags(xmp: String): Boolean {
            return xmp.contains("GPano:ProjectionType>equirectangular</GPano:ProjectionType") &&
                xmp.contains("GPano:UsePanoramaViewer>True</GPano:UsePanoramaViewer")
        }
    }
}
