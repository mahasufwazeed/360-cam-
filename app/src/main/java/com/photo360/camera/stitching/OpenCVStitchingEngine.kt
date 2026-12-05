package com.photo360.camera.stitching

import android.graphics.BitmapFactory
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.photo360.camera.capture.CapturedFrameMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

interface NativeProgressCallback {
    fun onStageProgress(stage: String, percent: Int)
}

data class StitchingProgress(
    val stage: String,
    val percent: Int,
    val tileCount: Int,
    val warnings: List<String> = emptyList()
)

data class StitchingReport(
    val sessionId: String,
    val tileCount: Int,
    val outputFile: File,
    val diagnosticPngFile: File?,
    val width: Int,
    val height: Int,
    val elapsedMs: Long,
    val peakHeapUsedMb: Long,
    val usedFeatherFallback: Boolean,
    val warnings: List<String>
)

sealed class StitchResult {
    data class Success(val report: StitchingReport) : StitchResult()
    data class Failure(val reason: String, val warnings: List<String> = emptyList()) : StitchResult()
}

/**
 * Full on-device Phase 3 stitching orchestrator:
 * 1. Loads session via PanoramaSessionLoader (without altering originals).
 * 2. Runs ImageQualityAnalyzer (Laplacian blur, exposure, ORB count).
 * 3. Invokes OpenCV C++/JNI spherical pipeline targeting 8192x4096 when memory permits,
 *    with automatic downscale + FeatherBlender fallback on OutOfMemoryError.
 * 4. Writes GPano XMP equirectangular metadata and stitching_report.json.
 */
class OpenCVStitchingEngine(
    private val sessionLoader: PanoramaSessionLoader = PanoramaSessionLoader(),
    private val qualityAnalyzer: ImageQualityAnalyzer = ImageQualityAnalyzer()
) {
    private external fun nativeStitchSpherical(
        imagePaths: Array<String>,
        outputPath: String,
        diagnosticPngPath: String,
        targetWidth: Int,
        jpegQuality: Int,
        useFeatherFallback: Boolean,
        progressCallback: NativeProgressCallback?
    ): String

    suspend fun stitchSession(
        sessionDir: File,
        outputFile: File,
        frameMetadata: Map<Int, CapturedFrameMetadata> = emptyMap(),
        jpegQuality: Int = 92,
        onProgress: (StitchingProgress) -> Unit = {}
    ): StitchResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        onProgress(StitchingProgress("Loading Capture Session", 5, 0))

        val loaded = sessionLoader.load(sessionDir, frameMetadata).getOrElse {
            return@withContext StitchResult.Failure(it.message ?: "Failed to load session.")
        }

        if (loaded.tiles.size < 2) {
            return@withContext StitchResult.Failure("Need at least 2 valid tiles (found ${loaded.tiles.size}).")
        }

        onProgress(StitchingProgress("Analyzing Tile Quality", 12, loaded.tiles.size))
        val quality = qualityAnalyzer.analyze(loaded)
        val warnings = quality.warnings.toMutableList()
        if (!loaded.isCoverageComplete) {
            warnings += "Incomplete spherical coverage: ${loaded.missingTargetIds.size} targets missing."
        }

        val paths = loaded.tiles.map { it.file.absolutePath }.toTypedArray()
        outputFile.parentFile?.mkdirs()
        val diagPng = File(outputFile.parentFile, "${outputFile.nameWithoutExtension}_diag.png")

        val maxHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        var (targetW, _) = SphericalProjectionMath.chooseOutputResolution(maxHeapMb)
        var usedFeather = false
        var nativeResult: String

        val cb = object : NativeProgressCallback {
            override fun onStageProgress(stage: String, percent: Int) {
                onProgress(StitchingProgress(stage, percent, loaded.tiles.size, warnings))
            }
        }

        try {
            nativeResult = nativeStitchSpherical(
                imagePaths = paths,
                outputPath = outputFile.absolutePath,
                diagnosticPngPath = diagPng.absolutePath,
                targetWidth = targetW,
                jpegQuality = jpegQuality,
                useFeatherFallback = false,
                progressCallback = cb
            )
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "OOM at width=$targetW; retrying at 2048x1024 with FeatherBlender", oom)
            targetW = 2048
            usedFeather = true
            warnings += "Constrained memory: fell back to 2048x1024 + FeatherBlender."
            nativeResult = nativeStitchSpherical(
                imagePaths = paths,
                outputPath = outputFile.absolutePath,
                diagnosticPngPath = diagPng.absolutePath,
                targetWidth = targetW,
                jpegQuality = jpegQuality,
                useFeatherFallback = true,
                progressCallback = cb
            )
        }

        if (nativeResult != "OK" || !outputFile.exists()) {
            return@withContext StitchResult.Failure(nativeResult, warnings)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outputFile.absolutePath, bounds)
        writeGPanoXmpMetadata(outputFile, bounds.outWidth, bounds.outHeight)

        val elapsed = System.currentTimeMillis() - startMs
        val usedHeapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)

        val report = StitchingReport(
            sessionId = loaded.sessionId,
            tileCount = loaded.tiles.size,
            outputFile = outputFile,
            diagnosticPngFile = if (diagPng.exists()) diagPng else null,
            width = bounds.outWidth,
            height = bounds.outHeight,
            elapsedMs = elapsed,
            peakHeapUsedMb = usedHeapMb,
            usedFeatherFallback = usedFeather,
            warnings = warnings
        )
        writeReportJson(File(outputFile.parentFile, "${outputFile.nameWithoutExtension}_report.json"), report)
        StitchResult.Success(report)
    }

    private fun writeReportJson(file: File, report: StitchingReport) {
        val obj = JSONObject().apply {
            put("sessionId", report.sessionId)
            put("tileCount", report.tileCount)
            put("outputFile", report.outputFile.absolutePath)
            put("width", report.width)
            put("height", report.height)
            put("elapsedMs", report.elapsedMs)
            put("peakHeapUsedMb", report.peakHeapUsedMb)
            put("usedFeatherFallback", report.usedFeatherFallback)
            put("warnings", JSONArray(report.warnings))
        }
        file.writeText(obj.toString(2))
    }

    private fun writeGPanoXmpMetadata(file: File, width: Int, height: Int) {
        val exif = ExifInterface(file.absolutePath)
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about="" xmlns:GPano="http://ns.google.com/photos/1.0/panorama/">
                  <GPano:ProjectionType>equirectangular</GPano:ProjectionType>
                  <GPano:UsePanoramaViewer>True</GPano:UsePanoramaViewer>
                  <GPano:FullPanoWidthPixels>$width</GPano:FullPanoWidthPixels>
                  <GPano:FullPanoHeightPixels>$height</GPano:FullPanoHeightPixels>
                  <GPano:CroppedAreaImageWidthPixels>$width</GPano:CroppedAreaImageWidthPixels>
                  <GPano:CroppedAreaImageHeightPixels>$height</GPano:CroppedAreaImageHeightPixels>
                  <GPano:CroppedAreaLeftPixels>0</GPano:CroppedAreaLeftPixels>
                  <GPano:CroppedAreaTopPixels>0</GPano:CroppedAreaTopPixels>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()
        exif.setAttribute(ExifInterface.TAG_XMP, xmp)
        exif.saveAttributes()
    }

    companion object {
        private const val TAG = "OpenCVStitchingEngine"

        init {
            System.loadLibrary("photo360_stitcher")
        }
    }
}
