package com.photo360.camera.stitching

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed class StitchResult {
    data class Success(val outputFile: File, val width: Int, val height: Int) : StitchResult()
    data class Failure(val reason: String) : StitchResult()
}

/**
 * JNI bridge to the C++ OpenCV Spherical Stitcher + GPano XMP metadata writer.
 */
class OpenCVStitchingEngine {

    private external fun nativeStitchSpherical(
        imagePaths: Array<String>,
        outputPath: String,
        targetWidth: Int
    ): String

    suspend fun stitch(
        tileFiles: List<File>,
        outputFile: File,
        targetWidth: Int = 4096
    ): StitchResult = withContext(Dispatchers.Default) {
        val validPaths = tileFiles.filter { it.exists() && it.length() > 0 }.map { it.absolutePath }.toTypedArray()
        if (validPaths.size < 2) {
            return@withContext StitchResult.Failure("Need at least 2 valid captured tiles to stitch.")
        }

        outputFile.parentFile?.mkdirs()
        val result = nativeStitchSpherical(validPaths, outputFile.absolutePath, targetWidth)
        if (result != "OK" || !outputFile.exists()) {
            return@withContext StitchResult.Failure(result)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outputFile.absolutePath, bounds)
        writeGPanoXmpMetadata(outputFile, bounds.outWidth, bounds.outHeight)
        StitchResult.Success(outputFile, bounds.outWidth, bounds.outHeight)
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
        init {
            System.loadLibrary("photo360_stitcher")
        }
    }
}
