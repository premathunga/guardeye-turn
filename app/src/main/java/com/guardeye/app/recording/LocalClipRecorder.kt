package com.guardeye.app.recording

import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import org.webrtc.EglRenderer
import org.webrtc.SurfaceViewRenderer
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local snapshot/clip capture utility for GuardEye (Phase 8 / optional recording module).
 * Future phases can upload saved files from this directory to Google Drive.
 */
class LocalClipRecorder(private val context: Context) {

    fun captureSnapshot(
        renderer: SurfaceViewRenderer,
        cameraName: String,
        onSaved: (Result<File>) -> Unit
    ) {
        val listener = EglRenderer.FrameListener { bitmap: Bitmap? ->
            if (bitmap == null) {
                onSaved(Result.failure(IllegalStateException("No video frame available.")))
                return@FrameListener
            }
            val result = runCatching {
                val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                    ?: context.filesDir
                val outDir = File(baseDir, "GuardEye").apply { mkdirs() }
                val safeName = cameraName.replace(Regex("[^A-Za-z0-9_-]"), "_")
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val outFile = File(outDir, "${safeName}_$stamp.jpg")
                FileOutputStream(outFile).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
                }
                outFile
            }
            onSaved(result)
        }
        renderer.addFrameListener(listener, 1.0f)
    }
}
