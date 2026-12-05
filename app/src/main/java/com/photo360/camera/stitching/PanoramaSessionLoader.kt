package com.photo360.camera.stitching

import android.graphics.BitmapFactory
import com.photo360.camera.capture.CapturedFrameMetadata
import com.photo360.camera.geometry.CaptureStatus
import com.photo360.camera.geometry.CaptureTarget
import com.photo360.camera.geometry.DotType
import com.photo360.camera.geometry.RingName
import org.json.JSONObject
import java.io.File

data class LoadedTile(
    val target: CaptureTarget,
    val file: File,
    val width: Int,
    val height: Int,
    val metadata: CapturedFrameMetadata?
)

data class LoadedPanoramaSession(
    val sessionId: String,
    val sessionDir: File,
    val camFovDeg: Double,
    val tiles: List<LoadedTile>,
    val missingTargetIds: List<Int>,
    val corruptFiles: List<String>,
    val duplicateTargetIds: List<Int>,
    val isCoverageComplete: Boolean
)

/**
 * Ingests a completed or paused capture session from session_manifest.json and
 * optional CapturedFrameMetadata without modifying original img_N.jpg files.
 */
class PanoramaSessionLoader {

    fun load(
        sessionDir: File,
        frameMetadata: Map<Int, CapturedFrameMetadata> = emptyMap()
    ): Result<LoadedPanoramaSession> {
        val manifestFile = File(sessionDir, "session_manifest.json")
        if (!manifestFile.exists()) {
            return Result.failure(IllegalStateException("Missing session_manifest.json in ${sessionDir.absolutePath}"))
        }

        val root = JSONObject(manifestFile.readText())
        val sessionId = root.getString("sessionId")
        val camFovDeg = root.getDouble("camFovDeg")
        val arr = root.getJSONArray("targets")

        val seenIds = HashSet<Int>()
        val duplicateIds = mutableListOf<Int>()
        val missingIds = mutableListOf<Int>()
        val corruptFiles = mutableListOf<String>()
        val loadedTiles = mutableListOf<LoadedTile>()

        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.getInt("id")
            if (!seenIds.add(id)) {
                duplicateIds += id
                continue
            }

            val target = CaptureTarget(
                id = id,
                type = DotType.valueOf(o.getString("type")),
                ring = RingName.valueOf(o.getString("ring")),
                yawDeg = o.getDouble("yawDeg"),
                pitchDeg = o.getDouble("pitchDeg"),
                status = CaptureStatus.valueOf(o.getString("status")),
                imagePath = if (o.isNull("imagePath")) null else o.getString("imagePath"),
                capturedYawDeg = if (o.isNull("capturedYawDeg")) null else o.getDouble("capturedYawDeg"),
                capturedPitchDeg = if (o.isNull("capturedPitchDeg")) null else o.getDouble("capturedPitchDeg")
            )

            val path = target.imagePath
            if (!target.isCaptured || path.isNullOrBlank()) {
                missingIds += id
                continue
            }

            val file = File(path)
            if (!file.exists() || file.length() <= 0L) {
                missingIds += id
                continue
            }

            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                corruptFiles += file.name
                continue
            }

            loadedTiles += LoadedTile(
                target = target,
                file = file,
                width = opts.outWidth,
                height = opts.outHeight,
                metadata = frameMetadata[id]
            )
        }

        val complete = missingIds.isEmpty() && corruptFiles.isEmpty() && duplicateIds.isEmpty()
        return Result.success(
            LoadedPanoramaSession(
                sessionId = sessionId,
                sessionDir = sessionDir,
                camFovDeg = camFovDeg,
                tiles = loadedTiles,
                missingTargetIds = missingIds,
                corruptFiles = corruptFiles,
                duplicateTargetIds = duplicateIds,
                isCoverageComplete = complete
            )
        )
    }
}
