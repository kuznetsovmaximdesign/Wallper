package com.wallper.live.wallpaper

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.wallper.live.WallperApplication
import com.wallper.live.core.WallpaperRole
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serves the cover of the clip that plays on each screen (see [WallpaperThumbnails]), so the
 * system wallpaper settings show the real wallpaper instead of the app icon. Read-only, and it
 * only ever hands out those two pictures.
 */
class WallpaperThumbnailProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = WallpaperThumbnails.roleOf(uri.pathSegments)?.let { MIME }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Thumbnails are read-only")
        val file = coverFor(uri) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val role = WallpaperThumbnails.roleOf(uri.pathSegments) ?: return null
        val file = coverFor(uri)
        val columns = projection?.filter { it in COLUMNS }?.toTypedArray() ?: COLUMNS
        return MatrixCursor(columns, 1).apply {
            if (file != null) {
                addRow(
                    columns.map {
                        when (it) {
                            OpenableColumns.DISPLAY_NAME -> "${WallpaperThumbnails.segmentOf(role)}.jpg"
                            else -> file.length()
                        }
                    },
                )
            }
        }
    }

    private fun coverFor(uri: Uri): File? {
        val role: WallpaperRole = WallpaperThumbnails.roleOf(uri.pathSegments) ?: return null
        val container = (context?.applicationContext as? WallperApplication)?.container ?: return null
        return runBlocking {
            withTimeoutOrNull(LOOKUP_TIMEOUT_MS) {
                val clipId = container.settings.settings.first().clipIdFor(role) ?: return@withTimeoutOrNull null
                container.library.loaded().firstOrNull { it.id == clipId }?.let(container.library::coverOf)
            }
        }?.takeIf { it.isFile && it.length() > 0 }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    private companion object {
        const val MIME = "image/jpeg"
        const val LOOKUP_TIMEOUT_MS = 3_000L
        val COLUMNS = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    }
}
