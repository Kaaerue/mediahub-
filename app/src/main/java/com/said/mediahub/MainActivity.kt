package com.said.mediahub

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme { App() } }
    }
}

private const val PREFS = "mediahub"
private const val KEY_SRC = "src"

data class Item(
    val uri: Uri,
    val name: String,
    val mime: String,
    val size: Long,
    val modified: Long
)

enum class Filter(val label: String) {
    ALL("Semua"), IMAGE("Gambar"), VIDEO("Video"), DOC("Dokumen")
}

// ---- folder sumber (permission dipersist) ----

private fun savedSrc(ctx: Context): Uri? =
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SRC, null)?.toUri()

private fun saveSrc(ctx: Context, uri: Uri) {
    ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_SRC, uri.toString()) }
}

// ---- operasi file ----

private fun listItems(ctx: Context, tree: Uri): List<Item> {
    val dir = DocumentFile.fromTreeUri(ctx, tree) ?: return emptyList()
    return dir.listFiles()
        .filter { it.isFile }
        .map {
            Item(
                it.uri,
                it.name ?: "tanpa-nama",
                it.type ?: "application/octet-stream",
                it.length(),
                it.lastModified()
            )
        }
        .sortedByDescending { it.modified }
}

private fun copyToDownloads(ctx: Context, item: Item): Boolean {
    val resolver = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, item.name)
        put(MediaStore.Downloads.MIME_TYPE, item.mime)
        put(MediaStore.Downloads.RELATIVE_PATH, "Download/MediaHub")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
    return runCatching {
        resolver.openInputStream(item.uri)!!.use { input ->
            resolver.openOutputStream(target)!!.use { input.copyTo(it) }
        }
        resolver.update(
            target,
            ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
            null,
            null
        )
        true
    }.getOrElse {
        resolver.delete(target, null, null)
        false
    }
}

private fun openItem(ctx: Context, item: Item) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(item.uri, item.mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(Intent.createChooser(intent, "Buka dengan")) }
}

private fun formatSize(b: Long) = when {
    b >= 1_048_576 -> "%.1f MB".format(b / 1_048_576.0)
    b >= 1024 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}

// ---- UI ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var src by remember { mutableStateOf(savedSrc(ctx)) }
    var files by remember { mutableStateOf<List<Item>>(emptyList()) }
    var filter by remember { mutableStateOf(Filter.ALL) }
    var reload by remember { mutableIntStateOf(0) }
    val selected = remember { mutableStateListOf<Uri>() }

    val pickSrc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            saveSrc(ctx, uri)
            src = uri
        }
    }

    LaunchedEffect(src, reload) {
        files = withContext(Dispatchers.IO) { src?.let { listItems(ctx, it) } ?: emptyList() }
        selected.clear()
    }

    val shown = files.filter { f ->
        when (filter) {
            Filter.ALL -> true
            Filter.IMAGE -> f.mime.startsWith("image/")
            Filter.VIDEO -> f.mime.startsWith("video/")
            Filter.DOC -> !f.mime.startsWith("image/") && !f.mime.startsWith("video/")
        }
    }

    fun saveSelected() {
        val chosen = files.filter { it.uri in selected }
        scope.launch {
            val ok = withContext(Dispatchers.IO) { chosen.count { copyToDownloads(ctx, it) } }
            selected.clear()
            snackbar.showSnackbar("$ok dari ${chosen.size} file disimpan ke Download/MediaHub")
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MediaHub") },
                actions = { TextButton(onClick = { reload++ }) { Text("Muat ulang") } }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${selected.size} dipilih", modifier = Modifier.weight(1f))
                    Button(
                        onClick = { saveSelected() },
                        enabled = selected.isNotEmpty()
                    ) { Text("Simpan ke Download") }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (src == null) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "Pilih folder sumber, misalnya:\nAndroid/media/com.whatsapp/WhatsApp/Media/.Statuses",
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { pickSrc.launch(null) }) { Text("Pilih folder sumber") }
                }
            } else {
                Row(
                    Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Filter.entries.forEach { f ->
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = { Text(f.label) }
                        )
                    }
                    TextButton(onClick = { pickSrc.launch(src) }) { Text("Ganti sumber") }
                }
                Text("${shown.size} file", modifier = Modifier.padding(horizontal = 16.dp))
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.uri.toString() }) { item ->
                        FileRow(
                            item = item,
                            checked = item.uri in selected,
                            onToggle = {
                                if (item.uri in selected) selected.remove(item.uri)
                                else selected.add(item.uri)
                            },
                            onOpen = { openItem(ctx, item) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FileRow(item: Item, checked: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onToggle),
        leadingContent = {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                if (item.mime.startsWith("image/")) {
                    AsyncImage(
                        model = item.uri,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(if (item.mime.startsWith("video/")) "🎬" else "📄")
                }
            }
        },
        headlineContent = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            val date = DateFormat
                .getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(item.modified))
            Text("${formatSize(item.size)} • $date")
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onOpen) { Text("Buka") }
                Checkbox(checked = checked, onCheckedChange = { onToggle() })
            }
        }
    )
}
