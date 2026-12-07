package com.wallper.live.wallpaper

import android.content.Context
import android.net.Uri
import com.wallper.live.core.WallpaperRole

/**
 * Addresses of the "what is on screen now" pictures that the system wallpaper settings show
 * for our live wallpaper (Android 16+), one per screen. The address stays the same while the
 * clip changes, so the settings always get the cover of the clip that plays right now.
 */
object WallpaperThumbnails {

    fun authority(context: Context) = "${context.packageName}.thumbnail"

    fun uri(context: Context, role: WallpaperRole): Uri =
        Uri.Builder().scheme("content").authority(authority(context)).appendPath(segmentOf(role)).build()

    fun segmentOf(role: WallpaperRole): String = role.name.lowercase()

    /** The screen a thumbnail address points at, or null for anything else. */
    fun roleOf(pathSegments: List<String>): WallpaperRole? =
        pathSegments.singleOrNull()?.let { segment -> WallpaperRole.entries.firstOrNull { segmentOf(it) == segment } }
}
