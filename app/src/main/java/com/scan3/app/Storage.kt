package com.scan3.app

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Storage {
    private fun open(ctx: Context, name: String, mime: String): Pair<OutputStream, String> {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues()
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime)
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/3scan")
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                ?: throw IOException("MediaStore insert failed")
            val os = ctx.contentResolver.openOutputStream(uri) ?: throw IOException("openOutputStream failed")
            return Pair(os, "Download/3scan/$name")
        }
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val f = File(dir, name)
        return Pair(FileOutputStream(f), f.absolutePath)
    }

    /** Binary little-endian PLY, 15 bytes/point (xyz float + gray as r=g=b). Units: meters, Y up. */
    fun writePly(
        ctx: Context, snap: SceneRenderer.Snapshot, name: String,
        comment: String = "3scan grayscale point cloud; meters; Y up; ARCore world frame"
    ): String {
        val (os, path) = open(ctx, name, "application/octet-stream")
        os.use { out ->
            val header = "ply\nformat binary_little_endian 1.0\n" +
                "comment $comment\n" +
                "element vertex ${snap.count}\n" +
                "property float x\nproperty float y\nproperty float z\n" +
                "property uchar red\nproperty uchar green\nproperty uchar blue\nend_header\n"
            out.write(header.toByteArray(Charsets.US_ASCII))
            val chunk = 4096
            val bb = ByteBuffer.allocate(chunk * 15).order(ByteOrder.LITTLE_ENDIAN)
            var i = 0
            while (i < snap.count) {
                bb.clear()
                val end = minOf(snap.count, i + chunk)
                while (i < end) {
                    bb.putFloat(snap.xyz[i * 3])
                    bb.putFloat(snap.xyz[i * 3 + 1])
                    bb.putFloat(snap.xyz[i * 3 + 2])
                    val g = snap.gray[i]
                    bb.put(g); bb.put(g); bb.put(g)
                    i++
                }
                out.write(bb.array(), 0, bb.position())
            }
            out.flush()
        }
        return path
    }

    fun writePng(ctx: Context, bmp: android.graphics.Bitmap, name: String): String {
        val (os, path) = open(ctx, name, "image/png")
        os.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it); it.flush() }
        return path
    }

    fun writeText(ctx: Context, name: String, text: String): String {
        val (os, path) = open(ctx, name, "text/plain")
        os.use { it.write(text.toByteArray(Charsets.UTF_8)); it.flush() }
        return path
    }
}
