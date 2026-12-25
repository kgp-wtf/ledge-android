package ledge.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A released version, and the SHA-256 its APK must have. */
data class Release(val version: String, val hash: String)

/** An answer from the internet and its length, or -1 if that isn't known. */
class Download(val stream: InputStream, val length: Long)

/**
 * Looks for new versions on GitHub, as Ledge on Windows does: each release has
 * an update.txt with the version and the SHA-256 of the APK. Android installs an
 * update only if it is signed with the same key, and asks the user first.
 */
class Updater(
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    val installed: String,
    private val folder: File,
    private val install: (File) -> Unit,
    private val tell: (String) -> Unit,
    private val fetch: (String) -> Download = ::fromInternet,
    private val background: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    var found by mutableStateOf<Release?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    /** How much is downloaded, 0 to 1. */
    var part by mutableStateOf<Float?>(null)
        private set
    var automatic by mutableStateOf(prefs.getBoolean("updates", true))
        private set

    fun automatic(on: Boolean) {
        automatic = on
        prefs.edit { putBoolean("updates", on) }
    }

    /** The quiet check on opening Ledge, at most once a day. */
    fun checkQuietly() {
        val age = now() - prefs.getLong("checked", 0)
        // A clock that was set back must not stop the checks.
        if (automatic && found == null && age !in 0 until DAY) check(quiet = true)
    }

    fun check(quiet: Boolean = false) {
        if (checking || part != null) return
        checking = true
        scope.launch {
            val release = withContext(background) {
                runCatching { fetch("$RELEASES/latest/download/update.txt").stream.use { parse(String(it.readUpTo(4096))) } }.getOrNull()
            }
            checking = false
            if (release != null) prefs.edit { putLong("checked", now()) }
            when {
                release == null -> if (!quiet) tell("Couldn't check for updates. Try again later.")
                isNewer(release.version, installed) -> found = release
                !quiet -> tell("Ledge is up to date.")
            }
        }
    }

    fun later() {
        found = null
    }

    fun update() {
        val release = found ?: return
        if (part != null) return
        part = 0f
        scope.launch {
            val problem = withContext(background) {
                try {
                    install(download(release))
                    null
                } catch (e: Damaged) {
                    "The update was damaged on the way, so it wasn't installed."
                } catch (_: Exception) {
                    "Couldn't download the update. Try again later."
                }
            }
            part = null
            if (problem != null) tell(problem)
        }
    }

    private class Damaged : IOException()

    private fun download(release: Release): File {
        val file = File(folder, "update.apk")
        val hash = MessageDigest.getInstance("SHA-256")
        val name = release.version
        val from = fetch("$RELEASES/download/v$name/Ledge-Android-$name.apk")
        try {
            from.stream.use { stream ->
                file.outputStream().use { to ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > MOST) throw Damaged()
                        hash.update(buffer, 0, n)
                        to.write(buffer, 0, n)
                        if (from.length > 0) part = (done.toFloat() / from.length).coerceAtMost(1f)
                    }
                }
            }
            if (hash.digest().joinToString("") { "%02x".format(it) } != release.hash) throw Damaged()
            return file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    companion object {
        const val RELEASES = "https://github.com/kgp-wtf/ledge-android/releases"
        private const val DAY = 20 * 60 * 60 * 1000L
        private const val MOST = 100L shl 20

        fun parse(text: String): Release? {
            val fields = text.lines().filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
            val version = fields["version"]?.takeIf { numbers(it) != null } ?: return null
            val hash = fields["sha256"]?.lowercase()?.takeIf { Regex("[0-9a-f]{64}").matches(it) } ?: return null
            return Release(version, hash)
        }

        /** 1.10.0 as numbers. Null for anything else, as this ends up in an address. */
        private fun numbers(version: String): List<Int>? =
            version.takeIf { Regex("""\d{1,6}\.\d{1,6}\.\d{1,6}""").matches(it) }?.split('.')?.map(String::toInt)

        fun isNewer(version: String, than: String): Boolean {
            val (a, b) = (numbers(version) ?: return false) to (numbers(than) ?: return false)
            return a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: false
        }
    }
}

private fun InputStream.readUpTo(most: Int): ByteArray {
    val all = ByteArray(most)
    var size = 0
    while (size < most) {
        val n = read(all, size, most - size)
        if (n < 0) break
        size += n
    }
    return all.copyOf(size)
}

private fun fromInternet(address: String): Download {
    val connection = URL(address).openConnection() as HttpURLConnection
    connection.connectTimeout = 15_000
    connection.readTimeout = 30_000
    // Without this, Android would send the phone's model along.
    connection.setRequestProperty("User-Agent", "Ledge")
    if (connection.responseCode != HttpURLConnection.HTTP_OK) {
        connection.disconnect()
        throw IOException("answer ${connection.responseCode}")
    }
    return Download(connection.inputStream, connection.contentLengthLong)
}

/** Hands a new version of Ledge to Android, which checks its signature and asks the user. */
fun installUpdate(context: Context, apk: File) {
    val archive = context.packageManager.getPackageArchiveInfo(apk.path, 0)
    if (archive?.packageName != context.packageName) throw IOException("not Ledge")
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    params.setAppPackageName(context.packageName)
    params.setSize(apk.length())
    val id = installer.createSession(params)
    try {
        installer.openSession(id).use { session ->
            session.openWrite("ledge", 0, apk.length()).use { to ->
                apk.inputStream().use { it.copyTo(to) }
                session.fsync(to)
            }
            // Android adds its answer to this, so it has to be changeable.
            val mutable = if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val answer = PendingIntent.getBroadcast(
                context, id, Intent(context, InstallAnswer::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable,
            )
            session.commit(answer.intentSender)
        }
    } catch (e: Exception) {
        installer.abandonSession(id)
        throw e
    }
    apk.delete()
}

/** What Android says about an update that was handed to it. */
class InstallAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val ask = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            PackageInstaller.STATUS_FAILURE_STORAGE -> onProblem?.invoke("There isn't enough free space for the update.")
            else -> onProblem?.invoke("Android couldn't install the update.")
        }
    }

    companion object {
        var onProblem: ((String) -> Unit)? = null
    }
}
