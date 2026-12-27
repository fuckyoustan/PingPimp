package org.pingpimp.tweaks

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Custom banner storage — the app-side twin of the WebUI banner flow: a
 * user-picked image (GIF/JPG/PNG/WebP, max 5 MB) is copied into the app's
 * private `files/banners` directory and referenced by file name from
 * [TweakConfig.customBanner]. The home banner falls back to the bundled
 * drawable whenever the file is missing.
 */
object BannerStore {
    /** Same limit the WebUI upload enforces. */
    const val MAX_BYTES: Long = 5L * 1024 * 1024

    /** Same formats the WebUI upload accepts. */
    val EXTENSIONS = listOf("gif", "jpg", "jpeg", "png", "webp")

    private fun dir(context: Context): File = File(context.filesDir, "banners").apply { mkdirs() }

    /** The stored banner file, or null when no custom banner is set. */
    fun currentFile(context: Context, name: String): File? =
        if (name.isBlank() || name != File(name).name || '/' in name || '\\' in name) null
        else File(dir(context), name).takeIf { it.isFile }

    /** Outcome of a banner copy, mapped to user-facing strings in Settings. */
    enum class Result { OK, TOO_LARGE, BAD_FORMAT, FAILED }

    /**
     * Copies [uri] to `files/banners/custom_banner.[ext]`, replacing any
     * previous custom banner. Returns the outcome; on [Result.OK] the caller
     * persists the file name in [TweakConfig.customBanner].
     */
    fun save(context: Context, uri: Uri, ext: String): Result {
        if (ext.lowercase() !in EXTENSIONS) return Result.BAD_FORMAT
        var pending: File? = null
        return try {
            val directory = dir(context)
            val target = File(directory, "custom_banner.${ext.lowercase()}")
            val staging = File.createTempFile("banner-", ".tmp", directory)
            pending = staging
            val input = context.contentResolver.openInputStream(uri) ?: return Result.FAILED
            input.use { stream ->
                staging.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_BYTES) {
                            return Result.TOO_LARGE
                        }
                        out.write(buffer, 0, read)
                    }
                }
            }
            if (!staging.renameTo(target)) return Result.FAILED
            directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
            Result.OK
        } catch (e: Exception) {
            Result.FAILED
        } finally {
            pending?.delete()
        }
    }

    /** Removes every stored banner so the home banner returns to the default. */
    fun clear(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }
}
