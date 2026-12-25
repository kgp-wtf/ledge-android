package ledge.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File

class Model(app: android.app.Application) : AndroidViewModel(app) {
    @Suppress("DEPRECATION")
    val ledge = Ledge(
        app.getSharedPreferences("ledge", Context.MODE_PRIVATE), viewModelScope,
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path, app.cacheDir,
        { readStorages(app) },
    )
    val updater = Updater(
        app.getSharedPreferences("ledge", Context.MODE_PRIVATE), viewModelScope,
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(), app.cacheDir,
        install = {
            // Installing ends Ledge, so a copy or move has to finish first.
            while (ledge.work != null) Thread.sleep(300)
            installUpdate(app, it)
        }, tell = { ledge.message = it },
    )

    init {
        InstallAnswer.onProblem = { ledge.message = it }
    }

    override fun onCleared() {
        InstallAnswer.onProblem = null
    }
}

/** Whether Ledge may see all files. Android 11 has its own permission for that. */
private fun hasAccess(context: Context) =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
    else ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

/** The top folder of each storage. Before Android 11 it follows from Ledge's own folder in there. */
private fun volumes(context: Context): List<Pair<StorageVolume, File>> {
    val manager = context.getSystemService(StorageManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        return manager.storageVolumes.mapNotNull { volume -> volume.directory?.let { volume to it } }
    }
    return context.getExternalFilesDirs(null).filterNotNull().mapNotNull { own ->
        val top = File(own.path.substringBefore("/Android/"))
        manager.getStorageVolume(top)?.let { it to top }
    }
}

@Suppress("DEPRECATION")
private fun readStorages(context: Context): Pair<List<Storage>, List<Shortcut>> {
    val storages = volumes(context).map { (volume, folder) ->
        val space = runCatching { StatFs(folder.path) }.getOrNull()
        Storage(
            folder.path, if (volume.isPrimary) "Internal storage" else volume.getDescription(context),
            !volume.isPrimary, space?.availableBytes ?: 0, space?.totalBytes ?: 0,
        )
    }
    val shortcuts = listOf(
        Triple(Environment.DIRECTORY_DOWNLOADS, "Downloads", Glyph.Download),
        Triple(Environment.DIRECTORY_DCIM, "Camera", Glyph.Camera),
        Triple(Environment.DIRECTORY_PICTURES, "Pictures", Glyph.Picture),
        Triple(Environment.DIRECTORY_MOVIES, "Videos", Glyph.Video),
        Triple(Environment.DIRECTORY_MUSIC, "Music", Glyph.Music),
        Triple(Environment.DIRECTORY_DOCUMENTS, "Documents", Glyph.Document),
    ).mapNotNull { (type, name, glyph) ->
        Environment.getExternalStoragePublicDirectory(type).takeIf(File::isDirectory)?.let { Shortcut(it.path, name, glyph) }
    }
    return storages to shortcuts
}

class MainActivity : ComponentActivity() {
    private val model: Model by viewModels()
    private var allowed by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        val doors = Doors(::open, ::share)
        setContent {
            val dark = when (model.ledge.theme) {
                Theme.System -> isSystemInDarkTheme()
                Theme.Light -> false
                Theme.Dark -> true
            }
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
            }
            LedgeTheme(dark) {
                if (allowed) Screen(model.ledge, doors, model.updater) else Welcome(::askAccess)
                val busy = model.ledge.work != null
                LaunchedEffect(busy) {
                    // Android may pause Ledge once the screen is off.
                    if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        look()
    }

    private fun look() {
        allowed = hasAccess(this)
        if (allowed) {
            model.ledge.refresh()
            model.ledge.tidy()
            model.updater.checkQuietly()
        }
    }

    private val asked = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        look()
        // After two refusals Android doesn't ask any more; only its settings help then.
        if (!allowed && !shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun askAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            asked.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun uriOf(path: String) = FileProvider.getUriForFile(this, "$packageName.files", File(path))

    private fun open(path: String) {
        val name = nameOf(path)
        val show = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(path), mimeOf(name) ?: "*/*")
        // Editors may save their changes.
        go(show.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION), "No app can open this file.")
    }

    private fun share(paths: List<String>) {
        val uris = ArrayList(paths.map(::uriOf))
        val types = paths.map { mimeOf(nameOf(it)) ?: "*/*" }.distinct()
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.setType(types.singleOrNull() ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        go(Intent.createChooser(send, null), "No app can share this.")
    }

    private fun go(intent: Intent, otherwise: String) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            model.ledge.message = otherwise
        } catch (_: RuntimeException) {
            // Such as too many files at once, or a place Android won't share from.
            model.ledge.message = "Android couldn't pass this on to another app."
        }
    }
}

@Composable
fun Welcome(allow: () -> Unit) = Column(
    Modifier.fillMaxSize().glow().safeDrawingPadding().padding(32.dp),
    Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Text("Ledge", color = look.text, fontSize = 34.sp, fontWeight = FontWeight.Bold)
    Text(
        "To show and manage your files, Ledge needs access to them. They stay on this phone: Ledge goes online only to look for its own updates.",
        color = look.dim, fontSize = 16.sp, textAlign = TextAlign.Center,
    )
    Button(allow) { Text(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "Open settings" else "Allow access") }
}
