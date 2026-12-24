package com.davoyans.rawflow

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/** Where a photo of the library came from in the phone's gallery. */
data class Original(val uri: Uri, val name: String, val folder: String, val modified: Long)

/** Finds the gallery file that a private copy was made from. Needs permission to see photos; without it nothing is found. */
class Originals(private val context: Context) {
    companion object {
        val permissions: Array<String> get() = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.ACCESS_MEDIA_LOCATION)
            else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
    }
    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    val allowed: Boolean get() = Environment.isExternalStorageManager() || permissions.all(::granted)

    fun find(photo: Photo): Original? = runCatching {
        val size = File(photo.path).length()
        if (size <= 0) return null
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val found = mutableListOf<Original>()
        context.contentResolver.query(images, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DATE_MODIFIED), "${MediaStore.Images.Media.SIZE}=?", arrayOf(size.toString()), null)?.use {
            while (it.moveToNext()) found += Original(ContentUris.withAppendedId(images, it.getLong(0)), it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getLong(3) * 1000)
        }
        // The system photo picker gives numbers instead of names, so the file is recognised by its content: the end of a
        // photo is picture data, which stays the same when Android blanks out the location.
        val end = tail(java.io.FileInputStream(photo.path))
        found.firstOrNull { candidate ->
            runCatching { context.contentResolver.openFileDescriptor(candidate.uri, "r")?.use { tail(java.io.FileInputStream(it.fileDescriptor)).contentEquals(end) } == true }.getOrDefault(false)
        }
    }.getOrNull()

    private fun tail(stream: java.io.FileInputStream): ByteArray = stream.use {
        val length = it.channel.size(); val bytes = ByteArray(minOf(length, 65_536L).toInt())
        it.channel.position(length - bytes.size); java.io.DataInputStream(it).readFully(bytes); bytes
    }

    fun modified(uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DATE_MODIFIED), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) * 1000 else 0L } ?: 0L
    }.getOrDefault(0L)

    /** The original's own bytes, with the location that Android otherwise blanks out, for reading its metadata. */
    fun copyTo(original: Original, file: File): Boolean = runCatching {
        val uri = if (granted(Manifest.permission.ACCESS_MEDIA_LOCATION)) MediaStore.setRequireOriginal(original.uri) else original.uri
        context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } != null
    }.getOrDefault(false)
}
