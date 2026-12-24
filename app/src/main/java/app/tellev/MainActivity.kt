package app.tellev

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import app.tellev.R
import app.tellev.core.i18n.AppLocale
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.CharacterSummary
import app.tellev.core.storage.CharacterImporter
import app.tellev.util.UriUtils
import app.tellev.ui.TellevRoot
import app.tellev.ui.theme.TellevTheme
import app.tellev.ui.theme.isDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : ComponentActivity() {
    internal val graph: TellevGraph by lazy { TellevGraph.create(this) }
    private val characterImporter = CharacterImporter()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
        // 重建后即刻以新语言解析非 Composable 侧的文案（ViewModel 消息等）。
        UiStrings.init(resources)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(
                LocalTellevGraph provides graph,
                LocalPluginHub provides graph.pluginHub,
            ) {
                val theme = app.tellev.feature.plugins.rememberDisplayTheme(graph)
                val interfaceStyle by graph.interfaceStyleFlow.collectAsState()
                TellevTheme(
                    darkTheme = theme.mode.isDarkTheme(isSystemInDarkTheme()),
                    accent = theme.accent,
                    interfaceStyle = interfaceStyle,
                ) {
                    app.tellev.feature.plugins.PluginStartup(graph.pluginManager.permissionReview) { TellevRoot() }
                }
            }
        }
        handleImportIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleImportIntent(intent)
    }

    private fun handleImportIntent(intent: Intent?) {
        if (intent != null) {
            val isRecoveryDeepLink = intent.data?.scheme == "tellev" && intent.data?.host == "recovery"
            if (isRecoveryDeepLink || intent.getBooleanExtra("extra_recovery", false)) {
                graph.pluginManager.enterRecoveryMode("通过启动参数进入原生故障恢复模式")
                return
            }
        }
        val uri = intent?.importUri() ?: return
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    importCharacterFromUri(uri)
                }
            }
            result
                .onSuccess { name -> Toast.makeText(this@MainActivity, getString(R.string.main_import_success, name), Toast.LENGTH_SHORT).show() }
                .onFailure { error -> Toast.makeText(this@MainActivity, getString(R.string.main_import_failed, error.message ?: getString(R.string.main_error_read_file)), Toast.LENGTH_LONG).show() }
        }
    }

    private suspend fun importCharacterFromUri(uri: Uri): String {
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error(getString(R.string.main_error_read_file))
        val fileName = UriUtils.resolveDisplayName(this, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "imported_character"
        val parsed = characterImporter.importFromBytes(bytes, fileName)
        val existingIds = graph.dataStore.listCharacters().map(CharacterSummary::id).toSet()
        val imported = when {
            parsed.id.isBlank() || parsed.id == "imported_character" -> parsed.copy(id = "char_${UUID.randomUUID()}")
            parsed.id in existingIds -> parsed.copy(id = "${parsed.id}_${UUID.randomUUID().toString().take(8)}")
            else -> parsed
        }
        graph.dataStore.importCharacter(imported, bytes, fileName)
        graph.importedCardSignal.value = graph.importedCardSignal.value + 1L
        return imported.name
    }

    private fun Intent.importUri(): Uri? = when (action) {
        Intent.ACTION_VIEW -> data
        @Suppress("DEPRECATION")
        Intent.ACTION_SEND -> getParcelableExtra(Intent.EXTRA_STREAM)
        else -> null
    }
}
