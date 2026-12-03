package br.com.convertehq.kindle

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.provider.DocumentsContract
import android.net.Uri
import com.github.junrar.Archive
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private val Ink = Color(0xFF101014)
private val Panel = Color(0xFF1B1B22)
private val Accent = Color(0xFFE53945)
private val Muted = Color(0xFFAAAAB5)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                cleanupTemporaryFiles(cacheDir)
                ConverterScreen(contentResolver, cacheDir)
            }
        }
    }
}

@Composable
private fun ConverterScreen(resolver: ContentResolver, cacheDirectory: File) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("hq_kindle_settings", android.content.Context.MODE_PRIVATE) }
    var history by remember {
        mutableStateOf(preferences.getString("conversion_history", "").orEmpty()
            .split("\n").filter { it.isNotBlank() }.take(10))
    }
    var maxPartSizeMb by remember { mutableIntStateOf(preferences.getInt("max_part_size_mb", 180)) }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var selectedName by remember { mutableStateOf("Nenhum arquivo selecionado") }
    var status by remember { mutableStateOf("Selecione uma HQ em formato CBZ, CBR ou PDF para começar.") }
    var busy by remember { mutableStateOf(false) }
    var pendingEpubs by remember { mutableStateOf<List<File>>(emptyList()) }
    val scope = rememberCoroutineScope()

    val openFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            selectedUri = uri
            selectedName = queryDisplayName(resolver, uri) ?: "HQ selecionada"
            status = if (isSupportedComic(selectedName)) {
                "Arquivo pronto para conversão."
            } else {
                "Formato reconhecido. CBZ, CBR e PDF podem ser convertidos nesta versão."
            }
            pendingEpubs.forEach { it.delete() }
            pendingEpubs = emptyList()
        }
    }

    val saveFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val files = pendingEpubs
        if (treeUri != null && files.isNotEmpty()) {
            scope.launch {
                busy = true
                status = "Salvando ${files.size} arquivo(s) EPUB..."
                try {
                    withContext(Dispatchers.IO) {
                        val parent = DocumentsContract.buildDocumentUriUsingTree(
                            treeUri, DocumentsContract.getTreeDocumentId(treeUri)
                        )
                        val baseName = selectedName.substringBeforeLast('.', selectedName)
                            .replace(Regex("""[\\/:*?"<>|]"""), "_")
                        files.forEachIndexed { index, file ->
                            val partLabel = if (files.size > 1) " - Parte ${index + 1} de ${files.size}" else ""
                            val outputName = "$baseName$partLabel.epub"
                            val destination = DocumentsContract.createDocument(
                                resolver, parent, "application/epub+zip", outputName
                            ) ?: error("Não foi possível criar $outputName.")
                            resolver.openOutputStream(destination)?.use { output -> 
                                FileInputStream(file).use { input -> input.copyTo(output) }
                            } ?: error("Não foi possível gravar $outputName.")
                        }
                    }
                    status = "${files.size} arquivo(s) EPUB exportado(s) com sucesso."
                    val record = "$selectedName • ${files.size} EPUB(s)"
                    history = (listOf(record) + history).take(10)
                    preferences.edit().putString("conversion_history", history.joinToString("\n")).apply()
                } catch (e: Exception) {
                    status = "Falha ao salvar: ${e.message ?: "erro desconhecido"}"
                } finally {
                    busy = false
                    files.forEach { it.delete() }
                    pendingEpubs = emptyList()
                }
            }
        } else {
            files.forEach { it.delete() }
            pendingEpubs = emptyList()
            busy = false
            status = "Exportação cancelada. O arquivo original continua selecionado."
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text("HQ PARA KINDLE", color = Accent, fontSize = 13.sp)
            Text("Converta suas HQs.", color = Color.White, fontSize = 29.sp)
            Text(
                "Transforme arquivos CBZ, CBR e PDF em EPUB de layout fixo para leitura.",
                color = Muted,
                fontSize = 15.sp
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Panel,
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("ARQUIVO DE ORIGEM", color = Muted, fontSize = 11.sp)
                    Text(selectedName, color = Color.White, fontSize = 16.sp)
                    Button(
                        onClick = { openFile.launch(arrayOf("*/*")) },
                        colors = ButtonDefaults.buttonColors(containerColor = Accent),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Selecionar HQ")
                    }
                }
            }
            Button(
                onClick = {
                    val uri = selectedUri ?: return@Button
                    scope.launch {
                        busy = true
                        status = "Lendo páginas e montando EPUB..."
                        try {
                            val results = withContext(Dispatchers.IO) {
                                val input = resolver.openInputStream(uri)
                                    ?: error("Não foi possível abrir o arquivo.")
                                input.use {
                                    when (selectedName.substringAfterLast(".", "").lowercase(Locale.ROOT)) {
                                        "cbz" -> convertCbzToEpubParts(it, selectedName, cacheDirectory, maxPartSizeMb.toLong() * 1024L * 1024L)
                                        "cbr" -> convertCbrToEpubParts(it, selectedName, cacheDirectory, maxPartSizeMb.toLong() * 1024L * 1024L)
                                        "pdf" -> convertPdfToEpubParts(it, selectedName, cacheDirectory, maxPartSizeMb.toLong() * 1024L * 1024L)
                                        else -> error("Formato não suportado. Selecione CBZ, CBR ou PDF.")
                                    }
                                }
                            }
                            pendingEpubs = results
                            saveFolder.launch(null)
                        } catch (e: Exception) {
                            status = "Não foi possível converter: ${e.message ?: "erro desconhecido"}"
                            busy = false
                        }
                    }
                },
                enabled = selectedUri != null && !busy && isSupportedComic(selectedName),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Accent,
                    disabledContainerColor = Color(0xFF494950)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (busy) "Processando..." else "Converter para EPUB")
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Panel,
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("TAMANHO MÁXIMO POR PARTE", color = Muted, fontSize = 11.sp)
                    Text("Ajuste o limite aproximado de cada EPUB.", color = Color.White, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(120, 180, 240).forEach { size ->
                            Button(
                                onClick = {
                                    maxPartSizeMb = size
                                    preferences.edit().putInt("max_part_size_mb", size).apply()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (maxPartSizeMb == size) Accent else Color(0xFF393940)
                                ),
                                modifier = Modifier.weight(1f)
                            ) { Text("$size MB") }
                        }
                    }
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Panel,
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("STATUS", color = Muted, fontSize = 11.sp)
                    Spacer(Modifier.height(7.dp))
                    Text(status, color = Color.White, fontSize = 14.sp)
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Panel,
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("HISTÓRICO RECENTE", color = Muted, fontSize = 11.sp)
                    if (history.isEmpty()) {
                        Text("As conversões concluídas aparecerão aqui.", color = Color.White, fontSize = 13.sp)
                    } else {
                        history.take(5).forEach { item ->
                            Text("• $item", color = Color.White, fontSize = 12.sp)
                        }
                    }
                    if (history.isNotEmpty()) {
                        Text(
                            "Limpar histórico",
                            color = Accent,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 4.dp).clickable {
                                history = emptyList()
                                preferences.edit().remove("conversion_history").apply()
                            }
                        )
                    }
                }
            }
            Text("CBZ/CBR/PDF → EPUB3 Fixed Layout", color = Muted, fontSize = 12.sp)
        }
    }
}

private fun isSupportedComic(name: String): Boolean =
    name.substringAfterLast(".", "").lowercase(Locale.ROOT) in setOf("cbz", "cbr", "pdf")

private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
    val cursor = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
    return cursor?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}

private data class ComicPage(
    val entryName: String,
    val mediaType: String,
    val imagePath: String,
    val localFile: File? = null
)

// Remaining conversion and EPUB functions are unchanged.
