package org.pingpimp.tweaks

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Maps a foreground package to the preset family Smart Auto should use.
 *
 * Name lists alone only ever cover apps someone thought to type in, so the
 * order is: signals the app itself declares first, name hints last.
 *  1. Game: the manifest category or FLAG_IS_GAME, or a known publisher prefix.
 *  2. Manifest category (`android:appCategory`): video and audio mean streaming,
 *     social means social. Any app that declares it is covered in every country,
 *     known or not.
 *  3. Browser: an app that accepts plain http(s) links for any host (a filter
 *     with no host restriction) is a browser. Apps that only open their own
 *     links, such as Instagram or YouTube, declare specific hosts and do not match.
 *  4. Package-name hints, for the many apps that declare no category.
 *
 * Results are cached per package: installing or updating an app does not change
 * how it is classified until the daemon restarts, which is fine for a tuning hint.
 */
internal class AppClassifier(private val context: Context) {
    private val cache = HashMap<String, Preset>()
    private val browsers: Set<String> by lazy { findBrowsers() }
    private val telegramClients: Set<String> by lazy { findTelegramClients() }

    fun classify(pkg: String): Preset {
        if (pkg.isEmpty() || pkg == context.packageName) return Preset.DEFAULT
        return cache.getOrPut(pkg) { resolve(pkg) }
    }

    @Suppress("DEPRECATION")
    private fun resolve(pkg: String): Preset {
        val info = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
        val category = info?.category ?: ApplicationInfo.CATEGORY_UNDEFINED
        val lower = pkg.lowercase()
        if (GAME_PREFIXES.any { pkg.startsWith(it) } ||
            category == ApplicationInfo.CATEGORY_GAME ||
            (info != null && (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0)
        ) return Preset.GAME
        when (category) {
            ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_AUDIO -> return Preset.STREAMING
            ApplicationInfo.CATEGORY_SOCIAL -> return Preset.SOCIAL
        }
        // Third-party Telegram clients rarely carry the name, but they all open tg:// links.
        if (pkg in telegramClients) return Preset.SOCIAL
        if (pkg in browsers) return Preset.BROWSING
        val tokens = lower.split('.', '_', '-').filter { it.isNotEmpty() }
        return when {
            matches(lower, tokens, STREAMING_SUBSTR, STREAMING_TOKEN) -> Preset.STREAMING
            matches(lower, tokens, SOCIAL_SUBSTR, SOCIAL_TOKEN) -> Preset.SOCIAL
            matches(lower, tokens, BROWSING_SUBSTR, BROWSING_TOKEN) -> Preset.BROWSING
            else -> Preset.DEFAULT
        }
    }

    /** Long hints match anywhere in the name; short ones (tv, line, vk) only as a whole dotted word. */
    private fun matches(name: String, tokens: List<String>, substr: List<String>, token: Set<String>): Boolean =
        substr.any { name.contains(it) } || tokens.any { it in token }

    /** Packages with an http(s) VIEW filter that names no host: real browsers, not apps that only own some links. */
    private fun findBrowsers(): Set<String> = runCatching {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        context.packageManager
            .queryIntentActivities(probe, PackageManager.MATCH_ALL)
            .filter { r -> r.filter?.let { it.countDataAuthorities() == 0 } == true }
            .map { it.activityInfo.packageName }
            .toSet()
    }.getOrDefault(emptySet())

    private fun findTelegramClients(): Set<String> = runCatching {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?domain=telegram"))
        context.packageManager
            .queryIntentActivities(probe, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .toSet()
    }.getOrDefault(emptySet())

    private companion object {
        val GAME_PREFIXES = listOf(
            "com.tencent.ig", "com.pubg", "com.activision", "com.mobile.legends", "com.moonton",
            "com.garena", "com.supercell", "com.miHoYo", "com.HoYoverse", "com.epicgames", "com.riotgames",
        )
        val STREAMING_SUBSTR = listOf(
            "youtube", "netflix", "spotify", "twitch", "hotstar", "primevideo", "disney", "mxtech",
            "music", "video", "movie", "stream", "player", "anime", "iptv", "radio", "podcast",
            "vimeo", "dailymotion", "soundcloud", "deezer", "tidal", "crunchyroll", "bilibili",
            "iqiyi", "youku", "vidio", "wetv", "tving", "hulu", "peacock", "paramount",
            "jellyfin", "kodi", "shahid", "jiocinema", "zee5", "sonyliv", "catchplay", "sonara",
        )
        val STREAMING_TOKEN = setOf("vlc", "tv", "hbo", "emby", "dazn", "plex", "viu", "nrk", "bbc", "itv")
        val SOCIAL_SUBSTR = listOf(
            "whatsapp", "telegram", "instagram", "facebook", "twitter", "tiktok", "discord", "snapchat",
            "messenger", "threads", "reddit", "pinterest", "linkedin", "kakao", "wechat", "viber",
            "weibo", "bluesky", "mastodon", "tumblr", "sharechat", "douyin", "kuaishou", "xiaohongshu",
            "bereal", "zhihu", "social", "tencent.mm", "thoughtcrime.securesms", "entinygram",
        )
        val SOCIAL_TOKEN = setOf("line", "vk", "imo", "zalo", "kik")
        val BROWSING_SUBSTR = listOf(
            "chrome", "firefox", "browser", "opera", "brave", "duckduckgo", "vivaldi", "sbrowser",
        )
        val BROWSING_TOKEN = setOf("edge", "kiwi", "via", "puffin")
    }
}
