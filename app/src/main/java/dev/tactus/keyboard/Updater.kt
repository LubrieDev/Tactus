package dev.tactus.keyboard

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks GitHub Releases for a newer version of Tactus and, when the user asks,
 * downloads and installs it.
 *
 * The check is one request to the repository's latest release, at most once a
 * day: the rest comes from the saved answer. If anything fails (no release yet, no network,
 * unexpected JSON, a tag that is not a version), there is no update and nothing is shown.
 *
 * Nothing is downloaded until “Update now” is tapped. Then the APK is fetched from this
 * repository's releases and only installed if its size and SHA-256 are the ones GitHub
 * publishes, it is Tactus, it is newer and it is signed with the same key as the installed copy.
 * Android asks for confirmation before installing. Only the app's network does this: the
 * keyboard never connects.
 */
object Updater {

    /** A newer version than the installed one. */
    data class Update(val version: String, val page: String, val apk: Apk?)

    /** A release's APK, with the sum GitHub computed when it was uploaded. */
    data class Apk(val name: String, val url: String, val size: Long, val sha256: String)

    /** Where releases come from. A debug build can change it for testing. */
    data class Source(val api: String, val page: String, val downloads: String)

    val GITHUB = Source(
        api = "https://api.github.com/repos/LubrieDev/Tactus/releases/latest",
        page = "https://github.com/LubrieDev/Tactus/releases/",
        downloads = "https://github.com/LubrieDev/Tactus/releases/download/",
    )

    class Failure(message: String) : IOException(message)

    private const val TAG = "TactusUpdate"
    private const val CHECK_EVERY_MS = 24 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 5_000
    private const val MAX_BODY_BYTES = 1024 * 1024
    private const val MAX_APK_BYTES = 200L * 1024 * 1024
    private const val PREF_CHECKED_AT = "update_checked_at"
    private const val PREF_RELEASE = "update_release"

    /** File with three lines (API, page and downloads) that only a debug build reads. */
    private const val SOURCE_OVERRIDE = "update_source.txt"

    private fun debuggable(context: Context) =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private fun sourceOverride(context: Context): Source? {
        if (!debuggable(context)) return null
        val lines = File(context.filesDir, SOURCE_OVERRIDE).takeIf { it.isFile }?.readLines()?.map(String::trim)
            ?: return null
        return if (lines.size >= 3) Source(lines[0], lines[1], lines[2]) else null
    }

    fun source(context: Context): Source = sourceOverride(context) ?: GITHUB

    /**
     * Whether this copy can install the update itself. A debug build is signed with
     * another key and Android would not allow it: only the page is offered.
     */
    fun canInstall(context: Context) = !debuggable(context) || sourceOverride(context) != null

    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    // -- check --------------------------------------------------------------------------------

    /** Blocks for up to [TIMEOUT_MS]: call it off the UI thread. */
    fun check(context: Context): Update? {
        val prefs = context.prefs()
        val source = source(context)
        val now = System.currentTimeMillis()
        val age = now - prefs.getLong(PREF_CHECKED_AT, 0L)
        var json = prefs.getString(PREF_RELEASE, null)
        // With a test source it always asks.
        if (json == null || age !in 0 until CHECK_EVERY_MS || source != GITHUB) {
            try {
                json = fetchLatest(source)
                prefs.edit().putString(PREF_RELEASE, json).putLong(PREF_CHECKED_AT, now).apply()
            } catch (e: IOException) {
                Log.d(TAG, "update check skipped: $e")
            }
        }
        return json?.let { parse(it, installedVersion(context), source) }
    }

    /**
     * GitHub's answer. With no release yet (404) or another status, “no release” is
     * saved, so as not to ask again until tomorrow; with no network nothing is saved.
     */
    private fun fetchLatest(source: Source): String {
        val conn = URL(source.api).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            conn.setRequestProperty("User-Agent", "Tactus (+https://github.com/LubrieDev/Tactus)")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return "{}"
            val body = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    body.write(buf, 0, n)
                    if (body.size() > MAX_BODY_BYTES) return "{}"
                }
            }
            return body.toString("UTF-8")
        } finally {
            conn.disconnect()
        }
    }

    /** The release in [json] if it is newer than [current] and its link is from this repository. */
    fun parse(json: String, current: String, source: Source = GITHUB): Update? = try {
        val release = JSONObject(json)
        val tag = release.getString("tag_name")
        val page = release.getString("html_url")
        val latest = version(tag)
        val installed = version(current)
        if (!page.startsWith(source.page) || latest == null || installed == null || compare(latest, installed) <= 0) {
            null
        } else {
            Update(latest.joinToString("."), page, apk(release, tag, source))
        }
    } catch (e: org.json.JSONException) {
        null
    }

    /** The release's APK: a plain name, from this tag's downloads, with size and sum. */
    private fun apk(release: JSONObject, tag: String, source: Source): Apk? {
        val assets = release.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            val size = a.optLong("size")
            val sha256 = a.optString("digest").removePrefix("sha256:").lowercase()
            val plain = name.isNotEmpty() && !name.startsWith('.') && name.all { it.isLetterOrDigit() && it.code < 128 || it in "._-+" }
            if (plain && name.startsWith("Tactus-") && name.endsWith(".apk") &&
                url == "${source.downloads}$tag/$name" &&
                size in 1..MAX_APK_BYTES &&
                sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f'}
            ) {
                return Apk(name, url, size, sha256)
            }
        }
        return null
    }

    /** `v1.2.3` or `1.2.3`. A pre-release (`1.2.3-rc1`) does not count. */
    fun version(text: String): List<Int>? {
        val parts = text.trim().removePrefix("v").removePrefix("V").split('.')
        if (parts.size != 3) return null
        return parts.map { p -> p.toIntOrNull()?.takeIf { it >= 0 && p.all(Char::isDigit) } ?: return null }
    }

    private fun compare(a: List<Int>, b: List<Int>): Int =
        a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x.compareTo(y) } ?: 0

    // -- download -----------------------------------------------------------------------------

    private fun downloadDir(context: Context) = File(context.cacheDir, "update")

    /** Deletes the APK of an earlier update: it is no longer needed. */
    fun cleanDownloads(context: Context) {
        downloadDir(context).listFiles()?.filter(File::isFile)?.forEach(File::delete)
    }

    /**
     * Downloads [apk] reporting `(bytes, total)` and checks its size and SHA-256. Returns
     * the file only if they match; otherwise it leaves nothing behind. [cancel] stops it between blocks.
     */
    fun download(context: Context, apk: Apk, cancel: AtomicBoolean, progress: (Long, Long) -> Unit): File {
        val dir = downloadDir(context).apply { mkdirs() }
        val target = File(dir, apk.name)
        val part = File(dir, "${apk.name}.part")
        try {
            fetchTo(context, apk, part, cancel, progress)
            if (!part.renameTo(target)) throw IOException("rename")
            return target
        } finally {
            part.delete()
        }
    }

    private fun fetchTo(context: Context, apk: Apk, part: File, cancel: AtomicBoolean, progress: (Long, Long) -> Unit) {
        // GitHub redirects to its storage, also https: HttpURLConnection follows it.
        val conn = URL(apk.url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "Tactus (+https://github.com/LubrieDev/Tactus)")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${conn.responseCode}")
            val digest = MessageDigest.getInstance("SHA-256")
            var got = 0L
            progress(0, apk.size)
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancel.get()) throw Failure(context.getString(R.string.update_err_cancelled))
                        val n = input.read(buf)
                        if (n < 0) break
                        got += n
                        if (got > apk.size) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        progress(got, apk.size)
                    }
                    out.fd.sync()
                }
            }
            if (got != apk.size) throw Failure(context.getString(R.string.update_err_incomplete))
            val sum = digest.digest().joinToString("") { "%02x".format(it) }
            if (sum != apk.sha256) throw Failure(context.getString(R.string.update_err_checksum))
        } finally {
            conn.disconnect()
        }
    }

    // -- install ------------------------------------------------------------------------------

    /** That the APK is Tactus, newer and signed with the same key. Android would require it anyway; this way the error is clear. */
    fun verify(context: Context, file: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.path, flags)
            ?: throw Failure(context.getString(R.string.update_err_not_tactus))
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (archive.packageName != context.packageName) throw Failure(context.getString(R.string.update_err_not_tactus))
        if (archive.longVersionCode <= installed.longVersionCode) throw Failure(context.getString(R.string.update_err_not_newer))
        val theirs = signers(archive)
        if (theirs != null && theirs != signers(installed)) throw Failure(context.getString(R.string.update_err_other_key))
    }

    private fun signers(info: PackageInfo): Set<String>? =
        info.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()

    /**
     * Hands the APK to the Android installer. The result reaches [onResult] on the main
     * thread; if all goes well, Android closes Tactus to replace it and nothing arrives.
     */
    fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                session.openWrite("tactus.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, InstallReceiver::class.java)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
            } catch (e: Exception) {
                session.abandon()
                throw e
            }
        }
    }

    /** Result of [install]: `null` if it was installed, or the reason if not. */
    var onResult: ((String?) -> Unit)? = null

    class InstallReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            val result = when (status) {
                PackageInstaller.STATUS_SUCCESS -> null
                PackageInstaller.STATUS_FAILURE_ABORTED -> context.getString(R.string.update_err_aborted)
                PackageInstaller.STATUS_FAILURE_CONFLICT,
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> context.getString(R.string.update_err_other_key)
                PackageInstaller.STATUS_FAILURE_STORAGE -> context.getString(R.string.update_err_storage)
                else -> intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?: context.getString(R.string.update_err_unknown)
            }
            Handler(Looper.getMainLooper()).post { onResult?.invoke(result) }
        }
    }
}
