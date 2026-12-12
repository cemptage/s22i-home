package org.s22ihome.app.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * The tiles on the home screen. Each tile lists candidate packages in order of preference;
 * the first one installed is launched. A tile with nothing installed shows how to get it.
 *
 * Package names are the public Play Store / F-Droid / GitHub ids.
 */
data class AppTile(
    val key: String,
    val label: String,
    val candidates: List<String>,
    val emoji: String,
    val howToGet: String,
)

object AppCatalog {

    val media = listOf(
        AppTile(
            "youtube", "YouTube",
            listOf(
                "com.liskovsoft.smarttubetv.beta", // SmartTube: open source, TV-style UI, runs on old Android
                "com.liskovsoft.smarttubetv",
                "com.google.android.youtube",
                "org.schabi.newpipe",              // NewPipe: open source, no Google services needed
                "com.google.android.youtube.tv",
            ),
            "▶", "Install SmartTube (github.com/yuliskov/SmartTube) — works without Google Play. See docs/MEDIA_APPS.md",
        ),
        AppTile(
            "netflix", "Netflix", listOf("com.netflix.mediaclient", "com.netflix.ninja"),
            "N", "Needs Google Play or Aurora Store, and Widevine DRM. Run tools/s22i/check-console.sh first — see docs/MEDIA_APPS.md",
        ),
        AppTile("prime", "Prime Video", listOf("com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom"), "P", "Install from Google Play / Aurora Store"),
        AppTile("disney", "Disney+", listOf("com.disney.disneyplus"), "D", "Install from Google Play / Aurora Store"),
        AppTile("plex", "Plex", listOf("com.plexapp.android"), "⧉", "Install from Google Play / Aurora Store"),
        AppTile("jellyfin", "Jellyfin", listOf("org.jellyfin.mobile", "org.jellyfin.androidtv"), "J", "Install from F-Droid or GitHub"),
        AppTile("spotify", "Spotify", listOf("com.spotify.music"), "♫", "Install from Google Play / Aurora Store"),
        AppTile("browser", "Browser", listOf("org.mozilla.firefox", "com.android.chrome", "org.chromium.webview_shell"), "🌐", "Install Firefox (fenix) from GitHub or F-Droid"),
    )

    val training = listOf(
        AppTile("zwift", "Zwift", listOf("com.zwift.zwiftgame"), "Z", "Zwift's tablet app needs Android 9+; otherwise run it on a tablet/PC and pair with “Hyperborea” over Bluetooth"),
        AppTile("mywhoosh", "MyWhoosh", listOf("com.mywhoosh.whooshgame"), "W", "Install from Google Play / Aurora Store, then pair with the bike's FTMS signal"),
        AppTile("rouvy", "Rouvy", listOf("cz.virtualtraining.rouvy"), "R", "Install from Google Play / Aurora Store"),
        AppTile("kinomap", "Kinomap", listOf("com.kinomap.training"), "K", "Install from Google Play / Aurora Store"),
        AppTile("strava", "Strava app", listOf("com.strava"), "S", "Optional — rides upload automatically without it"),
    )

    fun installedPackage(context: Context, tile: AppTile): String? =
        tile.candidates.firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }

    /** Launch intent, or null when nothing from [tile] is installed. */
    fun launchIntent(context: Context, tile: AppTile): Intent? {
        if (tile.key == "browser") {
            installedPackage(context, tile)?.let { pkg ->
                return context.packageManager.getLaunchIntentForPackage(pkg)
            }
            // Any app that can open web pages.
            val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
            val handlers = context.packageManager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
            return if (handlers.isNotEmpty()) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else null
        }
        val pkg = installedPackage(context, tile) ?: return null
        return context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Every launchable app on the console, for the "All apps" drawer. */
    fun allApps(context: Context, exclude: String): List<Pair<String, String>> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(main, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != exclude && !it.first.startsWith("com.ifit.") }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }
}
