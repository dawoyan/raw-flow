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

    fun find(photo: Photo): Original? = matching(photo, 1).firstOrNull()

    private fun matching(photo: Photo, limit: Int): List<Original> = runCatching {
        val size = File(photo.path).length()
        if (size <= 0) return emptyList()
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val found = mutableListOf<Original>()
        context.contentResolver.query(images, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DATE_MODIFIED), "${MediaStore.Images.Media.SIZE}=?", arrayOf(size.toString()), null)?.use {
            while (it.moveToNext()) found += Original(ContentUris.withAppendedId(images, it.getLong(0)), it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getLong(3) * 1000)
        }
        // The system photo picker gives numbers instead of names, so the file is recognised by its content: the end of a
        // photo is picture data, which stays the same when Android blanks out the location.
        val end = tail(java.io.FileInputStream(photo.path))
        found.asSequence().filter { candidate ->
            runCatching { context.contentResolver.openFileDescriptor(candidate.uri, "r")?.use { tail(java.io.FileInputStream(it.fileDescriptor)).contentEquals(end) } == true }.getOrDefault(false)
        }.take(limit).toList()
    }.getOrDefault(emptyList())

    /**
     * Everything of this photo in the gallery: the original, the current result and results of earlier edits.
     * [foreign] holds the gallery numbers of results that belong to other photos; those are never included.
     */
    fun everywhere(photo: Photo, foreign: Set<Long>): List<Uri> {
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val originals = matching(photo, 50)
        val found = originals.map { ContentUris.parseId(it.uri) }.toMutableSet()
        if (photo.state == "Ready") photo.outputUri?.let { runCatching { ContentUris.parseId(Uri.parse(it)) }.getOrNull() }?.let { found += it }
        fun taken(id: Long) = runCatching {
            context.contentResolver.query(ContentUris.withAppendedId(images, id), arrayOf(MediaStore.Images.Media.DATE_TAKEN), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
        }.getOrNull()
        // Cameras use the same names again after a while, so an earlier result must have been taken at the same second.
        val time = found.firstNotNullOfOrNull(::taken)
        if (time != null) runCatching {
            val names = (originals.map { it.name } + photo.displayName).distinct().flatMap { name -> (0..minOf(photo.revision, 40)).map { editedName(name, it) } }.distinct().take(400)
            context.contentResolver.query(images, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN),
                "${MediaStore.Images.Media.OWNER_PACKAGE_NAME}=? AND ${MediaStore.Images.Media.DISPLAY_NAME} IN (${names.joinToString(",") { "?" }})",
                (listOf(context.packageName) + names).toTypedArray(), null)?.use {
                while (it.moveToNext()) if (!it.isNull(1) && it.getLong(1) / 1000 == time / 1000) found += it.getLong(0)
            }
        }
        return (found - foreign).map { ContentUris.withAppendedId(images, it) }.filter { uri ->
            runCatching { context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media._ID), null, null, null)?.use { it.moveToFirst() } == true }.getOrDefault(false)
        }
    }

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
