package com.photo360.camera

import com.photo360.camera.stitching.PanoramaSessionLoader
import com.photo360.camera.stitching.SphericalProjectionMath
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Phase3StitchingPipelineTest {

    @Test
    fun `equirectangular projection round trip preserves yaw and pitch`() {
        val w = 8192
        val h = 4096
        val samples = listOf(
            -160.0 to -45.0,
            -45.0 to 0.0,
            0.0 to 0.0,
            90.0 to 45.0,
            165.0 to 0.0
        )
        for ((yaw, pitch) in samples) {
            val (x, y) = SphericalProjectionMath.yawPitchToEquirectangular(yaw, pitch, w, h)
            val (ryaw, rpitch) = SphericalProjectionMath.equirectangularToYawPitch(x, y, w, h)
            assertEquals(yaw, ryaw, 1e-4)
            assertEquals(pitch, rpitch, 1e-4)
        }
    }

    @Test
    fun `zenith and nadir map to top and bottom rows`() {
        val w = 4096
        val h = 2048
        val (_, yZenith) = SphericalProjectionMath.yawPitchToEquirectangular(0.0, 90.0, w, h)
        val (_, yNadir) = SphericalProjectionMath.yawPitchToEquirectangular(0.0, -90.0, w, h)
        assertEquals(0.0, yZenith, 1e-6)
        assertEquals(h.toDouble(), yNadir, 1e-6)
    }

    @Test
    fun `yaw seam wraps cleanly across 0 and 360`() {
        val w = 4096
        val h = 2048
        val (yawLeft, _) = SphericalProjectionMath.equirectangularToYawPitch(0.0, h / 2.0, w, h)
        val (yawWrap, _) = SphericalProjectionMath.equirectangularToYawPitch(w.toDouble(), h / 2.0, w, h)
        assertEquals(-180.0, yawLeft, 1e-6)
        assertEquals(-180.0, yawWrap, 1e-6)

        val dist = SphericalProjectionMath.angularDistanceDeg(179.0, 0.0, -179.0, 0.0)
        assertEquals(2.0, dist, 1e-4)
    }

    @Test
    fun `output resolution enforces 2 to 1 aspect ratio with 8192x4096 target`() {
        val high = SphericalProjectionMath.chooseOutputResolution(1024)
        assertEquals(8192 to 4096, high)
        assertEquals(2.0, high.first.toDouble() / high.second, 1e-6)

        val mid = SphericalProjectionMath.chooseOutputResolution(256)
        assertEquals(4096 to 2048, mid)
        assertEquals(2.0, mid.first.toDouble() / mid.second, 1e-6)

        val low = SphericalProjectionMath.chooseOutputResolution(128)
        assertEquals(2048 to 1024, low)
        assertEquals(2.0, low.first.toDouble() / low.second, 1e-6)
    }

    @Test
    fun `loop closure error detects wrapped seam residual`() {
        val expected = listOf(-178.0, 0.0, 178.0)
        val estimated = listOf(179.0, 1.0, -179.0) // errors: 3°, 1°, 3°
        val rmse = SphericalProjectionMath.computeLoopClosureErrorDeg(estimated, expected)
        assertEquals(kotlin.math.sqrt((9.0 + 1.0 + 9.0) / 3.0), rmse, 1e-4)
    }

    @Test
    fun `session loader fails cleanly when manifest is missing`() {
        val loader = PanoramaSessionLoader()
        val emptyDir = File(System.getProperty("java.io.tmpdir"), "missing_pano_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val res = loader.load(emptyDir)
            assertTrue(res.isFailure)
        } finally {
            emptyDir.deleteRecursively()
        }
    }
}
