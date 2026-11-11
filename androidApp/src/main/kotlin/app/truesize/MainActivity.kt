package app.truesize

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.truesize.android.AndroidPlatform
import app.truesize.app.AppController
import app.truesize.print.DocumentRef
import app.truesize.ui.TrueSizeApp
import java.lang.ref.WeakReference

/** Keeps the controller alive across rotation. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    var activityRef: WeakReference<Activity> = WeakReference(null)
    private val services = AndroidPlatform.create(app) { activityRef.get() }
    val controller = AppController(services, viewModelScope)

    override fun onCleared() {
        services.discovery.stop()
        services.httpClient.close()
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var vm: AppViewModel

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openUri(uri, null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        vm = ViewModelProvider(this)[AppViewModel::class.java]
        vm.activityRef = WeakReference(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!vm.controller.back()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        setContent {
            TrueSizeApp(vm.controller, onPickFile = { pickFile.launch(arrayOf("application/pdf", "image/*")) })
        }
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.activityRef = WeakReference(this)
    }

    /** "Open with" (VIEW) and "Share to" (SEND). */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            else -> null
        }
        if (uri != null) {
            vm.controller.finishOnboardingIfNeeded()
            openUri(uri, intent.type)
        }
    }

    private fun openUri(uri: Uri, typeHint: String?) {
        val name = displayName(uri) ?: uri.lastPathSegment ?: "Pattern"
        val mime = contentResolver.getType(uri) ?: typeHint
        vm.controller.openDocument(DocumentRef(uri.toString(), name, mime))
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c: Cursor ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
