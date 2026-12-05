package com.photo360.camera.stitching

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max

enum class DefectSeverity { INFO, WARNING, CRITICAL }

data class PanoramaDefect(
    val type: String,
    val severity: DefectSeverity,
    val location: String,
    val measuredValue: Double,
    val suggestion: String
)

data class PanoramaQualityMetrics(
    val seamClosureMae: Double,
    val blackFraction: Double,
    val zenithBlackFraction: Double,
    val nadirBlackFraction: Double,
    val exposureColumnStd: Double,
    val colorDeltaStd: Double,
    val horizonTiltDeg: Double
)

data class PanoramaQualityReport(
    val overallScore: Double,
    val seamClosureScore: Double,
    val coverageScore: Double,
    val exposureScore: Double,
    val horizonScore: Double,
    val isAcceptable: Boolean,
    val metrics: PanoramaQualityMetrics,
    val defects: List<PanoramaDefect>,
    val diagnosticImageFile: File?
)

/**
 * Validates completed equirectangular panoramas for 0°/360° seam discontinuities,
 * missing spherical coverage, zenith/nadir gaps, exposure/color drift, and horizon tilt.
 */
class PanoramaQualityAnalyzer {

    private external fun nativeValidatePanorama(
        panoPath: String,
        diagnosticOutPath: String
    ): DoubleArray

    suspend fun analyze(panoramaFile: File): PanoramaQualityReport = withContext(Dispatchers.Default) {
        val diagFile = File(panoramaFile.parentFile, "${panoramaFile.nameWithoutExtension}_qa_diag.png")
        val raw = nativeValidatePanorama(panoramaFile.absolutePath, diagFile.absolutePath)
        val metrics = PanoramaQualityMetrics(
            seamClosureMae = raw.getOrElse(0) { 255.0 },
            blackFraction = raw.getOrElse(1) { 1.0 },
            zenithBlackFraction = raw.getOrElse(2) { 1.0 },
            nadirBlackFraction = raw.getOrElse(3) { 1.0 },
            exposureColumnStd = raw.getOrElse(4) { 128.0 },
            colorDeltaStd = raw.getOrElse(5) { 128.0 },
            horizonTiltDeg = raw.getOrElse(6) { 0.0 }
        )
        val report = scoreFromMetrics(metrics, if (diagFile.exists()) diagFile else null)
        writeJsonReport(File(panoramaFile.parentFile, "${panoramaFile.nameWithoutExtension}_qa.json"), report)
        report
    }

    /**
     * Deterministic scoring & defect classification from measured OpenCV metrics.
     * Critical defects (e.g., severe black coverage > 20% or severe 0°/360° seam MAE > 45)
     * force isAcceptable = false.
     */
    fun scoreFromMetrics(
        m: PanoramaQualityMetrics,
        diagnosticImageFile: File? = null
    ): PanoramaQualityReport {
        val defects = mutableListOf<PanoramaDefect>()

        val seamScore = max(0.0, 100.0 - m.seamClosureMae * 2.0)
        if (m.seamClosureMae > 45.0) {
            defects += PanoramaDefect(
                type = "SEAM_CLOSURE_0_360",
                severity = DefectSeverity.CRITICAL,
                location = "x=0 / x=width-1 (0°/360° seam)",
                measuredValue = m.seamClosureMae,
                suggestion = "Recapture horizon overlap tiles near ±180° and re-run bundle adjustment."
            )
        } else if (m.seamClosureMae > 20.0) {
            defects += PanoramaDefect(
                type = "SEAM_CLOSURE_0_360",
                severity = DefectSeverity.WARNING,
                location = "x=0 / x=width-1 (0°/360° seam)",
                measuredValue = m.seamClosureMae,
                suggestion = "Minor seam step; enable MultiBandBlender and check AE/AWB lock."
            )
        }

        val coverageScore = max(0.0, (1.0 - m.blackFraction) * 100.0)
        if (m.blackFraction > 0.20) {
            defects += PanoramaDefect(
                type = "MISSING_SPHERICAL_COVERAGE",
                severity = DefectSeverity.CRITICAL,
                location = "Global equirectangular canvas",
                measuredValue = m.blackFraction,
                suggestion = "Capture missing rings before stitching to avoid black voids."
            )
        } else if (m.blackFraction > 0.03) {
            defects += PanoramaDefect(
                type = "MISSING_SPHERICAL_COVERAGE",
                severity = DefectSeverity.WARNING,
                location = "Global equirectangular canvas",
                measuredValue = m.blackFraction,
                suggestion = "Small uncovered regions detected."
            )
        }

        if (m.zenithBlackFraction > 0.35) {
            defects += PanoramaDefect(
                type = "ZENITH_GAP",
                severity = DefectSeverity.WARNING,
                location = "Top 10% (+90° zenith)",
                measuredValue = m.zenithBlackFraction,
                suggestion = "Capture the ceiling (+90°) tile."
            )
        }
        if (m.nadirBlackFraction > 0.35) {
            defects += PanoramaDefect(
                type = "NADIR_GAP",
                severity = DefectSeverity.WARNING,
                location = "Bottom 10% (-90° nadir)",
                measuredValue = m.nadirBlackFraction,
                suggestion = "Enable Floor Mode and capture the nadir (-90°) tile."
            )
        }

        val exposureScore = max(0.0, 100.0 - (m.exposureColumnStd * 2.5 + m.colorDeltaStd * 2.0))
        if (m.exposureColumnStd > 22.0) {
            defects += PanoramaDefect(
                type = "EXPOSURE_DISCONTINUITY",
                severity = DefectSeverity.WARNING,
                location = "Horizontal azimuth bands",
                measuredValue = m.exposureColumnStd,
                suggestion = "Lock AE/AWB after the first tile and use GainCompensator."
            )
        }

        val tiltAbs = abs(m.horizonTiltDeg)
        val horizonScore = max(0.0, 100.0 - tiltAbs * 8.0)
        if (tiltAbs > 5.0) {
            defects += PanoramaDefect(
                type = "HORIZON_TILT",
                severity = DefectSeverity.WARNING,
                location = "Equator band (pitch ~0°)",
                measuredValue = m.horizonTiltDeg,
                suggestion = "Keep roll within ±4° using the horizon level indicator during capture."
            )
        }

        val overall = (seamScore * 0.30 + coverageScore * 0.35 + exposureScore * 0.20 + horizonScore * 0.15)
            .coerceIn(0.0, 100.0)
        val hasCritical = defects.any { it.severity == DefectSeverity.CRITICAL }

        return PanoramaQualityReport(
            overallScore = overall,
            seamClosureScore = seamScore,
            coverageScore = coverageScore,
            exposureScore = exposureScore,
            horizonScore = horizonScore,
            isAcceptable = !hasCritical && overall >= 50.0,
            metrics = m,
            defects = defects,
            diagnosticImageFile = diagnosticImageFile
        )
    }

    private fun writeJsonReport(file: File, report: PanoramaQualityReport) {
        val arr = JSONArray()
        for (d in report.defects) {
            arr.put(JSONObject().apply {
                put("type", d.type)
                put("severity", d.severity.name)
                put("location", d.location)
                put("measuredValue", d.measuredValue)
                put("suggestion", d.suggestion)
            })
        }
        val root = JSONObject().apply {
            put("overallScore", report.overallScore)
            put("isAcceptable", report.isAcceptable)
            put("seamClosureScore", report.seamClosureScore)
            put("coverageScore", report.coverageScore)
            put("exposureScore", report.exposureScore)
            put("horizonScore", report.horizonScore)
            put("defects", arr)
        }
        file.writeText(root.toString(2))
    }

    companion object {
        init {
            System.loadLibrary("photo360_stitcher")
        }
    }
}
