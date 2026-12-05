package com.photo360.camera

import com.photo360.camera.export.PanoramaExportManager
import com.photo360.camera.stitching.*
import org.junit.Assert.*
import org.junit.Test

class Phase4QualityAndExportTest {

    private val analyzer = PanoramaQualityAnalyzer()

    @Test
    fun `critical seam discontinuity marks panorama unacceptable`() {
        val metrics = PanoramaQualityMetrics(
            seamClosureMae = 58.0,
            blackFraction = 0.01,
            zenithBlackFraction = 0.0,
            nadirBlackFraction = 0.0,
            exposureColumnStd = 5.0,
            colorDeltaStd = 3.0,
            horizonTiltDeg = 1.0
        )
        val report = analyzer.scoreFromMetrics(metrics)
        assertFalse(report.isAcceptable)
        assertTrue(report.defects.any { it.type == "SEAM_CLOSURE_0_360" && it.severity == DefectSeverity.CRITICAL })
    }

    @Test
    fun `missing spherical coverage and pole gaps are flagged`() {
        val metrics = PanoramaQualityMetrics(
            seamClosureMae = 4.0,
            blackFraction = 0.28,
            zenithBlackFraction = 0.60,
            nadirBlackFraction = 0.70,
            exposureColumnStd = 4.0,
            colorDeltaStd = 2.0,
            horizonTiltDeg = 0.5
        )
        val report = analyzer.scoreFromMetrics(metrics)
        assertFalse(report.isAcceptable)
        assertTrue(report.defects.any { it.type == "MISSING_SPHERICAL_COVERAGE" && it.severity == DefectSeverity.CRITICAL })
        assertTrue(report.defects.any { it.type == "ZENITH_GAP" })
        assertTrue(report.defects.any { it.type == "NADIR_GAP" })
    }

    @Test
    fun `horizon tilt and exposure drift produce targeted warnings`() {
        val metrics = PanoramaQualityMetrics(
            seamClosureMae = 8.0,
            blackFraction = 0.0,
            zenithBlackFraction = 0.0,
            nadirBlackFraction = 0.0,
            exposureColumnStd = 26.0,
            colorDeltaStd = 4.0,
            horizonTiltDeg = -7.5
        )
        val report = analyzer.scoreFromMetrics(metrics)
        assertTrue(report.defects.any { it.type == "EXPOSURE_DISCONTINUITY" })
        assertTrue(report.defects.any { it.type == "HORIZON_TILT" })
    }

    @Test
    fun `clean panorama passes quality validation with high score`() {
        val metrics = PanoramaQualityMetrics(
            seamClosureMae = 3.5,
            blackFraction = 0.0,
            zenithBlackFraction = 0.0,
            nadirBlackFraction = 0.0,
            exposureColumnStd = 3.0,
            colorDeltaStd = 2.0,
            horizonTiltDeg = 0.4
        )
        val report = analyzer.scoreFromMetrics(metrics)
        assertTrue(report.isAcceptable)
        assertTrue(report.overallScore > 88.0)
        assertTrue(report.defects.isEmpty())
    }

    @Test
    fun `gpano xmp validation requires equirectangular and panorama viewer tags`() {
        val validXmp = """
            <GPano:ProjectionType>equirectangular</GPano:ProjectionType>
            <GPano:UsePanoramaViewer>True</GPano:UsePanoramaViewer>
        """.trimIndent()
        assertTrue(PanoramaExportManager.hasValidGPanoTags(validXmp))

        val invalidXmp = "<GPano:ProjectionType>cylindrical</GPano:ProjectionType>"
        assertFalse(PanoramaExportManager.hasValidGPanoTags(invalidXmp))
    }

    @Test
    fun `viewer spherical projection maps equator and poles consistently`() {
        val (xCenter, yCenter) = SphericalProjectionMath.yawPitchToEquirectangular(0.0, 0.0, 4096, 2048)
        assertEquals(2048.0, xCenter, 1e-6)
        assertEquals(1024.0, yCenter, 1e-6)
    }
}
