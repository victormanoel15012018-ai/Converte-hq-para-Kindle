package br.com.convertehq.kindle

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Path
import android.graphics.PointF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.net.Uri
import com.github.junrar.Archive
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextFieldDefaults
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

private val Paper = Color(0xFFF1E3C5)
private val PaperLight = Color(0xFFFFF7E8)
private val PaperDark = Color(0xFFE4D0A9)
private val Ink = Color(0xFF30251D)
private val InkSoft = Color(0xFF665344)
private val Wine = Color(0xFF8E302B)
private val WineDark = Color(0xFF68231F)
private val Sepia = Color(0xFFB18A55)
private val Gold = Color(0xFFD2A653)
private val Muted = Color(0xFF806D59)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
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
    var maxPartSizeMb by remember { mutableIntStateOf(preferences.getInt("max_part_size_mb", 190).let { if (it == 180) 190 else it }) }
    var selectedComics by remember { mutableStateOf<List<SelectedComic>>(emptyList()) }
    var pendingEpubs by remember { mutableStateOf<List<PendingEpub>>(emptyList()) }
    var status by remember { mutableStateOf("Selecione arquivos CBZ, CBR ou PDF para começar.") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val openFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            pendingEpubs.forEach { it.file.delete() }
            pendingEpubs = emptyList()
            selectedComics = uris.map { uri ->
                runCatching { resolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                val name = queryDisplayName(resolver, uri) ?: "Arquivo selecionado"
                SelectedComic(uri, name, name.substringBeforeLast('.', name))
            }
            val unsupported = selectedComics.filterNot { isSupportedInput(it.originalName) }
            status = if (unsupported.isEmpty()) {
                "${selectedComics.size} arquivo(s) selecionado(s) para conversão."
            } else "Formato não suportado: ${unsupported.joinToString { it.originalName }}. Utilize CBZ, CBR ou PDF."
        }
    }

    val saveFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val exports = pendingEpubs
        if (treeUri != null && exports.isNotEmpty()) {
            scope.launch {
                busy = true
                status = "Salvando ${exports.size} arquivo(s) EPUB..."
                try {
                    withContext(Dispatchers.IO) {
                        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
                        exports.forEach { item ->
                            val safeTitle = item.title.trim().ifBlank { "HQ convertida" }.replace(Regex("""[\\\\/:*?"<>|]"""), "_")
                            val suffix = if (item.totalParts > 1) " - Parte ${item.partNumber} de ${item.totalParts}" else ""
                            val outputName = "$safeTitle$suffix.epub"
                            val destination = DocumentsContract.createDocument(resolver, parent, "application/epub+zip", outputName)
                                ?: error("Não foi possível criar $outputName.")
                            resolver.openOutputStream(destination)?.use { output -> FileInputStream(item.file).use { it.copyTo(output) } }
                                ?: error("Não foi possível gravar $outputName.")
                        }
                    }
                    status = "${exports.size} arquivo(s) EPUB exportado(s) com sucesso."
                    val record = "${selectedComics.size} arquivo(s) • ${exports.size} EPUB(s)"
                    history = (listOf(record) + history).take(10)
                    preferences.edit().putString("conversion_history", history.joinToString("\n")).apply()
                } catch (e: Exception) { status = "Falha ao salvar: ${e.message ?: "erro desconhecido"}" }
                finally { busy = false; exports.forEach { it.file.delete() }; pendingEpubs = emptyList() }
            }
        } else {
            exports.forEach { it.file.delete() }
            pendingEpubs = emptyList()
            busy = false
            status = "Exportação cancelada. Os arquivos originais continuam selecionados."
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Paper) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Ink,
                shape = RoundedCornerShape(5.dp),
                shadowElevation = 4.dp
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("✦  ACERVO DIGITAL", color = Gold, fontSize = 10.sp, letterSpacing = 1.8.sp)
                        Spacer(Modifier.weight(1f))
                        Text("EDIÇÃO Nº 001", color = PaperDark, fontSize = 9.sp, letterSpacing = 1.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text("HQ PARA", color = PaperLight, fontSize = 17.sp, letterSpacing = 2.sp)
                            Text("KINDLE", color = Gold, fontSize = 32.sp, letterSpacing = 2.5.sp)
                            Text("SUA COLEÇÃO, EM FORMATO DE LEITURA.", color = PaperDark, fontSize = 8.sp, letterSpacing = 0.7.sp)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Surface(
                            modifier = Modifier.weight(1f).height(58.dp),
                            color = Wine,
                            shape = RoundedCornerShape(3.dp)
                        ) {
                            Column(Modifier.padding(7.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                Text("01", color = PaperLight, fontSize = 8.sp)
                                Text("QUADRO", color = PaperLight, fontSize = 9.sp, letterSpacing = 0.6.sp)
                            }
                        }
                        Surface(
                            modifier = Modifier.weight(1f).height(58.dp),
                            color = Sepia,
                            shape = RoundedCornerShape(3.dp)
                        ) {
                            Column(Modifier.padding(7.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                Text("02", color = PaperLight, fontSize = 8.sp)
                                Text("PÁGINAS", color = PaperLight, fontSize = 9.sp, letterSpacing = 0.6.sp)
                            }
                        }
                        Surface(
                            modifier = Modifier.weight(1f).height(58.dp),
                            color = InkSoft,
                            shape = RoundedCornerShape(3.dp)
                        ) {
                            Column(Modifier.padding(7.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                Text("03", color = PaperLight, fontSize = 8.sp)
                                Text("EPUB", color = PaperLight, fontSize = 9.sp, letterSpacing = 0.6.sp)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(Modifier.weight(1f).height(1.dp), color = Sepia) {}
                        Text("  DA PÁGINA IMPRESSA À LEITURA DIGITAL  ", color = PaperDark, fontSize = 8.sp, letterSpacing = 0.8.sp)
                        Surface(Modifier.weight(1f).height(1.dp), color = Sepia) {}
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("SUA OFICINA DE CONVERSÃO", color = Wine, fontSize = 11.sp, letterSpacing = 1.4.sp)
                Text("Prepare seus arquivos para o Kindle.", color = Ink, fontSize = 21.sp)
                Text("CBZ / CBR / PDF  →  EPUB3 FIXED LAYOUT PARA KINDLE", color = InkSoft, fontSize = 10.sp, letterSpacing = 0.5.sp)
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = PaperLight,
                shape = RoundedCornerShape(8.dp),
                shadowElevation = 2.dp
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("01", color = Wine, fontSize = 19.sp)
                        Column(Modifier.padding(start = 9.dp)) {
                            Text("ESCOLHA SUA EDIÇÃO", color = Ink, fontSize = 14.sp, letterSpacing = 0.7.sp)
                            Text("ARQUIVOS DE ORIGEM", color = Muted, fontSize = 9.sp, letterSpacing = 1.2.sp)
                        }
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Paper,
                        shape = RoundedCornerShape(5.dp),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(if (selectedComics.isEmpty()) "▧  Nenhum arquivo adicionado" else "▧  ${selectedComics.size} arquivo(s) na seleção", color = Ink, fontSize = 14.sp)
                            Text("Adicione HQs em CBZ, CBR ou PDF para conversão em lote.", color = InkSoft, fontSize = 11.sp)
                        }
                    }
                    Button(
                        onClick = { openFiles.launch(arrayOf("*/*")) },
                        colors = ButtonDefaults.buttonColors(containerColor = Wine, contentColor = PaperLight),
                        shape = RoundedCornerShape(5.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("＋  ADICIONAR HQ(S)", letterSpacing = 1.sp) }

                    selectedComics.forEachIndexed { index, comic ->
                        Surface(Modifier.fillMaxWidth(), color = Paper, shape = RoundedCornerShape(5.dp)) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("${inputType(comic.originalName)} ${index + 1}  •  ${comic.originalName}", color = InkSoft, fontSize = 10.sp)
                                OutlinedTextField(
                                    value = comic.title,
                                    onValueChange = { value -> selectedComics = selectedComics.toMutableList().also { it[index] = it[index].copy(title = value) } },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("Título de saída") },
                                    colors = TextFieldDefaults.colors(
                                        focusedTextColor = Ink,
                                        unfocusedTextColor = Ink,
                                        focusedContainerColor = PaperLight,
                                        unfocusedContainerColor = PaperLight,
                                        focusedLabelColor = Wine,
                                        unfocusedLabelColor = Muted,
                                        focusedIndicatorColor = Wine,
                                        unfocusedIndicatorColor = Sepia,
                                        cursorColor = Wine
                                    )
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = PaperDark,
                shape = RoundedCornerShape(8.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("02  •  PRODUÇÃO", color = Wine, fontSize = 11.sp, letterSpacing = 1.2.sp)
                    Text("Transforme páginas em leitura.", color = Ink, fontSize = 17.sp)
                    Text("Cada página vira uma tela individual. Arquivos grandes são divididos entre páginas, sem cortes.", color = InkSoft, fontSize = 12.sp)
                    Button(
                        onClick = {
                            val comics = selectedComics
                            scope.launch {
                                busy = true
                                val completed = mutableListOf<PendingEpub>()
                                try {
                                    comics.forEachIndexed { index, comic ->
                                        require(comic.title.isNotBlank()) { "Informe o título de ${comic.originalName}." }
                                        status = "Convertendo ${inputType(comic.originalName)} ${index + 1} de ${comics.size}: ${comic.title}"
                                        val parts = withContext(Dispatchers.IO) {
                                            val input = resolver.openInputStream(comic.uri) ?: error("Não foi possível abrir ${comic.originalName}.")
                                            val ext = comic.originalName.substringAfterLast(".", "").lowercase(Locale.ROOT)
                                            val titledName = "${comic.title.trim()}.$ext"
                                            input.use {
                                                when (ext) {
                                                    "cbz" -> convertCbzToEpubParts(it, titledName, cacheDirectory, maxPartSizeMb.toLong() * 1024L * 1024L)
                                                    "cbr" -> convertCbrToEpubParts(it, titledName, cacheDirectory, maxPartSizeMb.toLong() * 1024L * 1024L)
                                                    "pdf" -> convertPdfToEpubParts(it, titledName, cacheDirectory, maxPartSizeMb.toLong() * 1024L * 1024L)
                                                    else -> error("Formato não suportado: ${comic.originalName}")
                                                }
                                            }
                                        }
                                        parts.forEachIndexed { partIndex, file -> completed.add(PendingEpub(file, comic.title.trim(), partIndex + 1, parts.size)) }
                                    }
                                    pendingEpubs = completed
                                    status = "Conversão concluída. Escolha a pasta para salvar ${completed.size} EPUB(s)."
                                    saveFolder.launch(null)
                                } catch (e: Exception) {
                                    completed.forEach { it.file.delete() }
                                    status = "Não foi possível concluir: ${e.message ?: "erro desconhecido"}"
                                    busy = false
                                }
                            }
                        },
                        enabled = selectedComics.isNotEmpty() && !busy && selectedComics.all { isSupportedInput(it.originalName) && it.title.isNotBlank() },
                        colors = ButtonDefaults.buttonColors(containerColor = Wine, contentColor = PaperLight, disabledContainerColor = Color(0xFFB9AA91)),
                        shape = RoundedCornerShape(5.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (busy) "PROCESSANDO..." else "✦  CONVERTER PARA EPUB  ✦", letterSpacing = 1.sp) }
                }
            }

            Surface(modifier = Modifier.fillMaxWidth(), color = PaperLight, shape = RoundedCornerShape(8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("03  •  FORMATO DA EDIÇÃO", color = Wine, fontSize = 11.sp, letterSpacing = 1.2.sp)
                    Text("Tamanho máximo por parte", color = Ink, fontSize = 15.sp)
                    Text("Ajuste o limite aproximado de cada arquivo EPUB.", color = InkSoft, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf(120, 190, 240).forEach { size ->
                            Button(
                                onClick = {
                                    maxPartSizeMb = size
                                    preferences.edit().putInt("max_part_size_mb", size).apply()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (maxPartSizeMb == size) Wine else PaperDark,
                                    contentColor = if (maxPartSizeMb == size) PaperLight else Ink
                                ),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(5.dp)
                            ) { Text("${size} MB") }
                        }
                    }
                }
            }

            Surface(modifier = Modifier.fillMaxWidth(), color = Ink, shape = RoundedCornerShape(8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("●  CENTRAL DE IMPRESSÃO", color = Gold, fontSize = 10.sp, letterSpacing = 1.4.sp)
                    Text("Andamento da conversão", color = PaperLight, fontSize = 16.sp)
                    Text(status, color = PaperDark, fontSize = 12.sp)
                }
            }

            Surface(modifier = Modifier.fillMaxWidth(), color = PaperLight, shape = RoundedCornerShape(8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("04  •  SUA COLEÇÃO", color = Wine, fontSize = 11.sp, letterSpacing = 1.2.sp)
                        Spacer(Modifier.weight(1f))
                        Text("ÚLTIMAS EDIÇÕES", color = Muted, fontSize = 9.sp)
                    }
                    if (history.isEmpty()) {
                        Text("Seu histórico aparecerá aqui após a primeira conversão.", color = InkSoft, fontSize = 12.sp)
                    } else {
                        history.take(5).forEachIndexed { index, item ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("▤", color = Wine, fontSize = 16.sp)
                                Text(item, color = Ink, fontSize = 12.sp, modifier = Modifier.padding(start = 9.dp).weight(1f))
                            }
                            if (index < history.take(5).lastIndex) Surface(Modifier.fillMaxWidth().height(1.dp), color = PaperDark) {}
                        }
                    }
                    if (history.isNotEmpty()) {
                        Text(
                            "LIMPAR HISTÓRICO",
                            color = Wine,
                            fontSize = 10.sp,
                            letterSpacing = 1.sp,
                            modifier = Modifier.padding(top = 4.dp).clickable {
                                history = emptyList()
                                preferences.edit().remove("conversion_history").apply()
                            }
                        )
                    }
                }
            }
            Text("HQ PARA KINDLE  •  CBZ / CBR → FIXED LAYOUT  •  PDF → REFLUÍVEL", color = Muted, fontSize = 9.sp, letterSpacing = 0.6.sp, modifier = Modifier.fillMaxWidth())
        }
    }
}

private data class SelectedComic(val uri: Uri, val originalName: String, val title: String)
private data class PendingEpub(val file: File, val title: String, val partNumber: Int, val totalParts: Int)

private fun isSupportedInput(name: String): Boolean =
    name.substringAfterLast(".", "").lowercase(Locale.ROOT) in setOf("cbz", "cbr", "pdf")

private fun inputType(name: String): String = when (name.substringAfterLast(".", "").lowercase(Locale.ROOT)) {
    "pdf" -> "PDF"
    "cbz", "cbr" -> "HQ"
    else -> "Arquivo"
}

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

private fun <T> balancedPartition(items: List<T>, maxContentBytes: Long, sizeOf: (T) -> Long): List<List<T>> {
    require(items.isNotEmpty()) { "Não há páginas para dividir." }
    val sizes = items.map { sizeOf(it).coerceAtLeast(1L) }
    val total = sizes.sum()
    val limit = maxContentBytes.coerceAtLeast(1L)
    val count = kotlin.math.ceil(total.toDouble() / limit.toDouble()).toInt().coerceAtLeast(1).coerceAtMost(items.size)
    if (count == 1) return listOf(items)
    val result = mutableListOf<List<T>>()
    var start = 0
    var remaining = total
    for (part in 0 until count) {
        val leftParts = count - part
        if (leftParts == 1) { result.add(items.subList(start, items.size)); break }
        val target = remaining.toDouble() / leftParts.toDouble()
        var end = start
        var bytes = 0L
        while (end < items.size) {
            val next = sizes[end]
            val after = items.size - end - 1
            if (end > start && bytes + next > limit) break
            if (end > start && bytes >= target && after >= leftParts - 1) break
            if (after < leftParts - 1) break
            bytes += next
            end++
            if (bytes >= target && items.size - end >= leftParts - 1) break
        }
        if (end == start) { bytes = sizes[end]; end++ }
        result.add(items.subList(start, end))
        start = end
        remaining -= bytes
    }
    if (start < items.size) result.add(items.subList(start, items.size))
    return result
}

private fun createNumberedCover(source: File, partNumber: Int, totalParts: Int, tempDir: File): File {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.absolutePath, bounds)
    var sample = 1
    while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample).toLong() > 16_000_000L) sample *= 2
    val decodedBitmap = BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: error("Não foi possível preparar a capa original.")
    // BitmapFactory returns an immutable bitmap by default; Canvas(Bitmap) needs a mutable one.
    val bitmap = try {
        decodedBitmap.copy(Bitmap.Config.ARGB_8888, true)
            ?: error("Não foi possível criar uma cópia editável da capa.")
    } finally {
        decodedBitmap.recycle()
    }
    val output = File.createTempFile("hq-numbered-cover-", ".jpg", tempDir)
    try {
        val canvas = Canvas(bitmap)
        val bandHeight = (bitmap.height * 0.115f).coerceAtLeast(72f)
        val top = bitmap.height - bandHeight
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(218, 25, 20, 18) }
        canvas.drawRect(0f, top, bitmap.width.toFloat(), bitmap.height.toFloat(), background)
        val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(210, 166, 83) }
        canvas.drawRect(0f, top, (bitmap.width * 0.018f).coerceAtLeast(8f), bitmap.height.toFloat(), accent)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textSize = (bandHeight * 0.43f).coerceAtLeast(28f)
            setShadowLayer(3f, 1f, 2f, android.graphics.Color.BLACK)
        }
        canvas.drawText("PARTE " + partNumber + " DE " + totalParts, bitmap.width * 0.055f, top + bandHeight * 0.64f, paint)
        FileOutputStream(output).use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 97, stream)) { "Não foi possível gravar a capa numerada." }
        }
        return output
    } catch (e: Exception) {
        output.delete()
        throw e
    } finally { bitmap.recycle() }
}

private fun convertCbzToEpubParts(input: InputStream, originalName: String, tempDir: File, maxPartBytes: Long = 190L * 1024L * 1024L): List<File> {
    val source = File.createTempFile("hq-source-", ".cbz", tempDir)
    val outputs = mutableListOf<File>()
    val covers = mutableListOf<File>()
    var coverSource: File? = null
    try {
        FileOutputStream(source).use { input.copyTo(it) }
        ZipFile(source).use { archive ->
            val pages = archive.entries().asSequence().filter { !it.isDirectory }.mapNotNull { entry ->
                val ext = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val media = when (ext) {
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "gif" -> "image/gif"
                    else -> null
                } ?: return@mapNotNull null
                ComicPage(entry.name, media, "")
            }.sortedWith(compareByNatural { it.entryName }).toList()
            require(pages.isNotEmpty()) { "O CBZ não contém imagens reconhecidas." }
            val first = archive.getEntry(pages.first().entryName)!!
            coverSource = File.createTempFile("hq-cover-source-", ".img", tempDir)
            archive.getInputStream(first).use { sourceStream -> FileOutputStream(coverSource!!).use { sourceStream.copyTo(it) } }
            val groups = balancedPartition(pages, (maxPartBytes - first.size.coerceAtLeast(0L)).coerceAtLeast(1L)) {
                archive.getEntry(it.entryName)?.size?.coerceAtLeast(0L) ?: 0L
            }
            val base = originalName.substringBeforeLast('.', originalName)
            groups.forEachIndexed { groupIndex, group ->
                val part = groupIndex + 1
                val title = if (groups.size == 1) base else base + " - Parte " + part + " de " + groups.size
                val cover = createNumberedCover(coverSource!!, part, groups.size, tempDir)
                covers.add(cover)
                val prepared = mutableListOf(ComicPage("numbered-cover", "image/jpeg", "images/page1.jpg", cover))
                val story = if (groupIndex == 0) group.drop(1) else group
                story.forEachIndexed { index, page ->
                    val ext = page.entryName.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
                    prepared.add(page.copy(imagePath = "images/page" + (index + 2) + "." + ext))
                }
                val output = File.createTempFile("hq-converted-", ".epub", tempDir)
                outputs.add(output)
                writeEpubPart(archive, prepared, title, output)
                validateEpubArchive(output, prepared)
            }
        }
        return outputs
    } catch (e: Exception) {
        outputs.forEach { it.delete() }
        throw e
    } finally {
        covers.forEach { it.delete() }
        coverSource?.delete()
        source.delete()
    }
}

private fun convertCbrToEpubParts(input: InputStream, originalName: String, tempDir: File, maxPartBytes: Long = 190L * 1024L * 1024L): List<File> {
    val source = File.createTempFile("hq-source-", ".cbr", tempDir)
    val pages = mutableListOf<File>()
    val covers = mutableListOf<File>()
    val outputs = mutableListOf<File>()
    try {
        FileOutputStream(source).use { input.copyTo(it) }
        Archive(source).use { archive ->
            require(!archive.hasBrokenHeaders()) { "O arquivo CBR possui cabeçalhos danificados ou incompatíveis." }
            val headers = archive.fileHeaders.filter { !it.isDirectory && isComicImage(it.fileName) }
                .sortedWith(Comparator { a, b -> naturalCompare(a.fileName, b.fileName) })
            require(headers.isNotEmpty()) { "O CBR não contém imagens reconhecidas." }
            require(headers.none { it.isEncrypted }) { "Este CBR contém páginas protegidas por senha. Arquivos criptografados ainda não são aceitos." }
            headers.forEachIndexed { index, header ->
                val ext = header.fileName.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
                val file = File.createTempFile("hq-page-", "." + ext, tempDir)
                try {
                    FileOutputStream(file).use { archive.extractFile(header, it) }
                    require(file.length() > 0L) { "Não foi possível extrair a página " + (index + 1) + " do CBR." }
                    pages.add(file)
                } catch (e: Exception) { file.delete(); throw e }
            }
        }
        val coverSource = pages.first()
        val groups = balancedPartition(pages, (maxPartBytes - coverSource.length()).coerceAtLeast(1L)) { it.length() }
        val base = originalName.substringBeforeLast(".", originalName)
        groups.forEachIndexed { groupIndex, group ->
            val part = groupIndex + 1
            val title = if (groups.size == 1) base else base + " - Parte " + part + " de " + groups.size
            val cover = createNumberedCover(coverSource, part, groups.size, tempDir)
            covers.add(cover)
            val prepared = mutableListOf(ComicPage("numbered-cover", "image/jpeg", "images/page1.jpg", cover))
            val story = if (groupIndex == 0) group.drop(1) else group
            story.forEachIndexed { index, file ->
                prepared.add(ComicPage(file.name, detectImageMediaType(file), "images/page" + (index + 2) + "." + file.extension, file))
            }
            val output = File.createTempFile("hq-converted-", ".epub", tempDir)
            outputs.add(output)
            writeEpubPart(null, prepared, title, output)
            validateEpubArchive(output, prepared)
        }
        return outputs
    } catch (e: Exception) {
        outputs.forEach { it.delete() }
        throw e
    } finally {
        covers.forEach { it.delete() }
        pages.forEach { it.delete() }
        source.delete()
    }
}

private fun isComicImage(name: String): Boolean =
    name.substringAfterLast(".", "").lowercase(Locale.ROOT) in
        setOf("jpg", "jpeg", "png", "webp", "gif")

private fun detectImageMediaType(file: File): String = when (file.extension.lowercase(Locale.ROOT)) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    else -> error("Formato de imagem não reconhecido.")
}

private data class PdfTextLine(
    val text: String,
    val left: Float,
    val top: Float,
    val fontSize: Float,
    val fontName: String
)

private data class ExtractedPdfImage(
    val file: File, val path: String, val left: Float, val top: Float,
    val width: Float, val height: Float, val isCover: Boolean = false
)

private data class ExtractedPdfPage(
    val number: Int, val width: Float, val height: Float,
    val textLines: List<PdfTextLine>, val images: List<ExtractedPdfImage> = emptyList()
)

private class PositionedPdfTextStripper : PDFTextStripper() {
    val positionedLines = mutableListOf<PdfTextLine>()

    override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
        val first = textPositions.firstOrNull() ?: return
        if (text.isBlank()) return
        positionedLines.add(
            PdfTextLine(
                text.replace("\u0000", ""),
                first.xDirAdj,
                (first.yDirAdj - first.heightDir).coerceAtLeast(0f),
                first.fontSizeInPt.coerceIn(4f, 72f),
                first.font?.name.orEmpty()
            )
        )
    }
}

private class PdfPageImageExtractor(
    private val sourcePage: PDPage, private val tempDir: File, private val pageNumber: Int
) : PDFGraphicsStreamEngine(sourcePage) {
    val extracted = mutableListOf<ExtractedPdfImage>()

    fun extract(): List<ExtractedPdfImage> {
        processPage(sourcePage)
        return extracted
    }

    override fun drawImage(pdImage: PDImage) {
        val matrix = graphicsState.currentTransformationMatrix
        val scaleX = matrix.scalingFactorX
        val scaleY = matrix.scalingFactorY
        val width = kotlin.math.abs(scaleX)
        val height = kotlin.math.abs(scaleY)
        if (width < 1f || height < 1f) return
        val left = if (scaleX < 0f) matrix.translateX - width else matrix.translateX
        val bottom = if (scaleY < 0f) matrix.translateY - height else matrix.translateY
        val top = (sourcePage.mediaBox.height - bottom - height).coerceAtLeast(0f)
        val bitmap = pdImage.image ?: return
        val imageFile = File.createTempFile("pdf-image-$pageNumber-", ".jpg", tempDir)
        try {
            FileOutputStream(imageFile).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                    "Não foi possível extrair uma imagem da página $pageNumber."
                }
            }
            extracted.add(
                ExtractedPdfImage(
                    imageFile,
                    "images/page$pageNumber-image${extracted.size + 1}.jpg",
                    left.coerceAtLeast(0f), top, width, height
                )
            )
        } finally {
            bitmap.recycle()
        }
    }

    override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {}
    override fun clip(windingRule: Path.FillType) {}
    override fun moveTo(x: Float, y: Float) {}
    override fun lineTo(x: Float, y: Float) {}
    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {}
    override fun getCurrentPoint(): PointF = PointF(0f, 0f)
    override fun closePath() {}
    override fun endPath() {}
    override fun strokePath() {}
    override fun fillPath(windingRule: Path.FillType) {}
    override fun fillAndStrokePath(windingRule: Path.FillType) {}
    override fun shadingFill(shadingName: COSName) {}
}

private fun pdfCssNumber(value: Float): String = String.format(Locale.US, "%.2f", value)

private fun convertPdfToEpubParts(input: InputStream, originalName: String, tempDir: File, maxPartBytes: Long = 190L * 1024L * 1024L): List<File> {
    val source = File.createTempFile("hq-source-", ".pdf", tempDir)
    val pages = mutableListOf<File>()
    val covers = mutableListOf<File>()
    val outputs = mutableListOf<File>()
    try {
        FileOutputStream(source).use { input.copyTo(it) }
        ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                require(renderer.pageCount > 0) { "O PDF não contém páginas." }
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        val scale = minOf(2.0, kotlin.math.sqrt(18_000_000.0 / (page.width.toDouble() * page.height.toDouble()))).coerceAtLeast(0.5)
                        val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        val file = File.createTempFile("hq-page-", ".jpg", tempDir)
                        try {
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            FileOutputStream(file).use { out ->
                                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)) { "Não foi possível renderizar a página " + (index + 1) + " do PDF." }
                            }
                            pages.add(file)
                        } catch (e: Exception) { file.delete(); throw e }
                        finally { bitmap.recycle() }
                    }
                }
            }
        }
        require(pages.isNotEmpty()) { "Não foi possível renderizar as páginas do PDF." }
        val coverSource = pages.first()
        val groups = balancedPartition(pages, (maxPartBytes - coverSource.length()).coerceAtLeast(1L)) { it.length() }
        val base = originalName.substringBeforeLast(".", originalName)
        groups.forEachIndexed { groupIndex, group ->
            val part = groupIndex + 1
            val title = if (groups.size == 1) base else base + " - Parte " + part + " de " + groups.size
            val cover = createNumberedCover(coverSource, part, groups.size, tempDir)
            covers.add(cover)
            val prepared = mutableListOf(ComicPage("numbered-cover", "image/jpeg", "images/page1.jpg", cover))
            val story = if (groupIndex == 0) group.drop(1) else group
            story.forEachIndexed { index, file ->
                prepared.add(ComicPage(file.name, "image/jpeg", "images/page" + (index + 2) + ".jpg", file))
            }
            val output = File.createTempFile("hq-converted-", ".epub", tempDir)
            outputs.add(output)
            writeEpubPart(null, prepared, title, output)
            validateEpubArchive(output, prepared)
        }
        return outputs
    } catch (e: Exception) {
        outputs.forEach { it.delete() }
        throw e
    } finally {
        covers.forEach { it.delete() }
        pages.forEach { it.delete() }
        source.delete()
    }
}

private fun writeFixedLayoutPdfEpub(pages: List<ExtractedPdfPage>, title: String, output: File) {
    ZipOutputStream(FileOutputStream(output)).use { epub ->
        fun add(path: String, value: String, stored: Boolean = false) {
            val data = value.toByteArray(Charsets.UTF_8)
            val entry = ZipEntry(path)
            if (stored) {
                entry.method = ZipEntry.STORED
                entry.size = data.size.toLong()
                entry.crc = java.util.zip.CRC32().apply { update(data) }.value
            }
            epub.putNextEntry(entry); epub.write(data); epub.closeEntry()
        }
        fun addFile(path: String, file: File) {
            epub.putNextEntry(ZipEntry(path))
            file.inputStream().use { it.copyTo(epub) }
            epub.closeEntry()
        }
        add("mimetype", "application/epub+zip", true)
        add("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
        add("OEBPS/styles/book.css", """
html,body{margin:0;padding:0;background:#fff}
body{font-family:serif;color:#111}
.page{position:relative;overflow:hidden;margin:0;padding:0;background:#fff}
.pdf-image{position:absolute;display:block;max-width:none;object-fit:fill}
.pdf-line{position:absolute;display:block;margin:0;padding:0;white-space:pre;line-height:1;font-family:serif;color:#111}
""".trimIndent())
        val manifest = StringBuilder("""<item id="css" href="styles/book.css" media-type="text/css"/>""")
        val spine = StringBuilder()
        val nav = StringBuilder()
        var imageIndex = 0
        pages.forEachIndexed { index, page ->
            val id = index + 1
            manifest.append("""<item id="page$id" href="page$id.xhtml" media-type="application/xhtml+xml"/>""")
            spine.append("""<itemref idref="page$id"/>""")
            nav.append("""<li><a href="page$id.xhtml">Página original ${page.number}</a></li>""")
            val imageMarkup = StringBuilder()
            page.images.forEach { image ->
                imageIndex++
                val itemId = "image$imageIndex"
                val href = image.path
                val coverProperty = if (image.isCover) """ properties="cover-image"""" else ""
                manifest.append("""<item id="$itemId" href="$href" media-type="image/jpeg"$coverProperty/>""")
                imageMarkup.append(
                    """<img class="pdf-image" src="$href" alt="${if (image.isCover) "Capa original do documento" else "Imagem original do PDF"}" style="left:${pdfCssNumber(image.left)}pt;top:${pdfCssNumber(image.top)}pt;width:${pdfCssNumber(image.width)}pt;height:${pdfCssNumber(image.height)}pt;"/>"""
                )
                addFile("OEBPS/$href", image.file)
            }
            val textMarkup = page.textLines.joinToString("") { line ->
                val bold = if (line.fontName.contains("Bold", true)) "font-weight:bold;" else ""
                val italic = if (line.fontName.contains("Italic", true) || line.fontName.contains("Oblique", true)) "font-style:italic;" else ""
                """<span class="pdf-line" style="left:${pdfCssNumber(line.left)}pt;top:${pdfCssNumber(line.top)}pt;font-size:${pdfCssNumber(line.fontSize)}pt;$bold$italic">${xmlEscape(line.text)}</span>"""
            }
            add("OEBPS/page$id.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="pt-BR">
<head>
<title>${xmlEscape(title)} - Página original ${page.number}</title>
<meta name="viewport" content="width=${pdfCssNumber(page.width)},height=${pdfCssNumber(page.height)}"/>
<link rel="stylesheet" type="text/css" href="styles/book.css"/>
</head>
<body><div class="page" style="width:${pdfCssNumber(page.width)}pt;height:${pdfCssNumber(page.height)}pt;">$imageMarkup$textMarkup</div></body>
</html>""")
        }
        val first = pages.first()
        add("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Sumário</title></head><body><nav epub:type="toc" id="toc"><h1>Sumário</h1><ol>$nav</ol></nav></body></html>""")
        add("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid" xml:lang="pt-BR">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="bookid">urn:uuid:${java.util.UUID.randomUUID()}</dc:identifier><dc:title>${xmlEscape(title)}</dc:title><dc:language>pt-BR</dc:language><meta property="dcterms:modified">${java.time.Instant.now().toString().substring(0,19)}Z</meta><meta property="rendition:layout">pre-paginated</meta><meta property="rendition:orientation">portrait</meta><meta property="rendition:spread">none</meta><meta property="rendition:viewport">width=${pdfCssNumber(first.width)},height=${pdfCssNumber(first.height)}</meta></metadata>
<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest>
<spine page-progression-direction="ltr">$spine</spine></package>""")
    }
}

private fun validateFixedLayoutPdfEpub(file: File, pageCount: Int) {
    require(file.isFile && file.length() > 0L) { "O EPUB de layout fixo gerado está vazio." }
    ZipFile(file).use { zip ->
        val names = zip.entries().asSequence().map { it.name }.toSet()
        require("mimetype" in names && "META-INF/container.xml" in names && "OEBPS/content.opf" in names && "OEBPS/nav.xhtml" in names) {
            "Estrutura EPUB3 incompleta."
        }
        val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).bufferedReader().use { it.readText() }
        require(opf.contains("version=\"3.0\"") && opf.contains("pre-paginated")) {
            "O arquivo não declara EPUB3 de layout fixo."
        }
        repeat(pageCount) { require("OEBPS/page${it + 1}.xhtml" in names) { "Página ausente no EPUB." } }
        val pageEntries = names.filter { it.startsWith("OEBPS/page") && it.endsWith(".xhtml") }
        pageEntries.forEach { pagePath ->
            val pageXhtml = zip.getInputStream(zip.getEntry(pagePath)).bufferedReader().use { it.readText() }
            Regex("""(?:src|href)="([^"]+)"""").findAll(pageXhtml).forEach { match ->
                val resource = match.groupValues[1]
                if (resource.startsWith("images/")) {
                    require("OEBPS/$resource" in names) { "Imagem referenciada mas ausente no EPUB: $resource" }
                }
            }
        }
    }
}

private fun prepareEpubForKindle(input: InputStream, originalName: String, tempDir: File): List<File> {
    val output = File.createTempFile("hq-converted-", ".epub", tempDir)
    try {
        FileOutputStream(output).use { target -> input.copyTo(target) }
        ZipFile(output).use { zip ->
            require(zip.getEntry("mimetype") != null && zip.getEntry("META-INF/container.xml") != null) {
                "O arquivo não possui a estrutura básica de um EPUB válido."
            }
            val container = zip.getInputStream(zip.getEntry("META-INF/container.xml")).bufferedReader().use { it.readText() }
            val opfPath = Regex("""full-path=["']([^"']+.opf)["']""").find(container)?.groupValues?.get(1)
                ?: error("Não foi possível localizar o pacote OPF do EPUB.")
            require(zip.getEntry(opfPath) != null) { "O pacote OPF do EPUB não foi encontrado." }
        }
        return listOf(output)
    } catch (e: Exception) {
        output.delete()
        throw e
    } finally {
        bitmap.recycle()
    }
}

private fun writeEpubPart(
    archive: ZipFile?,
    prepared: List<ComicPage>,
    title: String,
    output: File
) {
    ZipOutputStream(FileOutputStream(output)).use { epub ->
        fun addText(path: String, value: String, stored: Boolean = false) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            val entry = ZipEntry(path)
            if (stored) {
                entry.method = ZipEntry.STORED
                entry.size = bytes.size.toLong()
                entry.crc = java.util.zip.CRC32().apply { update(bytes) }.value
            }
            epub.putNextEntry(entry)
            epub.write(bytes)
            epub.closeEntry()
        }
        addText("mimetype", "application/epub+zip", true)
        addText("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
 <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""")
        prepared.forEach { page ->
            epub.putNextEntry(ZipEntry("OEBPS/${page.imagePath}"))
            val localFile = page.localFile
            if (localFile != null) {
                FileInputStream(localFile).use { it.copyTo(epub) }
            } else {
                val zipEntry = archive?.getEntry(page.entryName)
                    ?: error("Página não encontrada no arquivo: ${page.entryName}")
                archive.getInputStream(zipEntry).use { it.copyTo(epub) }
            }
            epub.closeEntry()
        }
        val manifest = StringBuilder()
        val spine = StringBuilder()
        val nav = StringBuilder()
        prepared.forEachIndexed { index, page ->
            val n = index + 1
            val coverProperty = if (index == 0) " properties=\"cover-image\"" else ""
            manifest.append("""<item id="image$n" href="${page.imagePath}" media-type="${page.mediaType}"$coverProperty/>""")
            manifest.append("""<item id="xhtml$n" href="page$n.xhtml" media-type="application/xhtml+xml"/>""")
            spine.append("""<itemref idref="xhtml$n"/>""")
            nav.append("""<li><a href="page$n.xhtml">Página $n</a></li>""")
            addText("OEBPS/page$n.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>${xmlEscape(title)} - Página $n</title>
<meta name="viewport" content="width=1200,height=1800"/>
<style>html,body{margin:0;padding:0;width:100%;height:100%;background:#fff}img{display:block;width:100%;height:100%;object-fit:contain}</style>
</head><body><img src="${page.imagePath}" alt="Página $n"/></body></html>""")
        }
        addText("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Sumário</title></head><body><nav epub:type="toc" id="toc"><h1>Sumário</h1><ol>$nav</ol></nav></body></html>""")
        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid" xml:lang="pt-BR" prefix="rendition: http://www.idpf.org/vocab/rendition/#">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="bookid">urn:uuid:${java.util.UUID.randomUUID()}</dc:identifier>
<dc:title>${xmlEscape(title)}</dc:title><dc:language>pt-BR</dc:language>
<meta property="dcterms:modified">${java.time.Instant.now().toString().substring(0,19)}Z</meta>
<meta property="rendition:layout">pre-paginated</meta><meta property="rendition:orientation">auto</meta><meta property="rendition:spread">none</meta>
</metadata>
<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest>
<spine page-progression-direction="ltr">$spine</spine>
</package>"""
        addText("OEBPS/content.opf", opf)
    }
}

private fun validateEpubArchive(file: File, pages: List<ComicPage>) {
    require(file.isFile && file.length() > 0L) { "O EPUB gerado está vazio." }
    ZipFile(file).use { epub ->
        val entries = epub.entries().asSequence().associateBy { it.name }
        require(entries.containsKey("mimetype")) { "EPUB sem arquivo mimetype." }
        require(entries.containsKey("META-INF/container.xml")) { "EPUB sem container.xml." }
        require(entries.containsKey("OEBPS/content.opf")) { "EPUB sem manifesto OPF." }
        require(entries.containsKey("OEBPS/nav.xhtml")) { "EPUB sem navegação." }

        val mime = epub.getInputStream(entries.getValue("mimetype")).bufferedReader().use { it.readText() }
        require(mime == "application/epub+zip") { "Tipo MIME interno inválido." }

        val opf = epub.getInputStream(entries.getValue("OEBPS/content.opf")).bufferedReader().use { it.readText() }
        require(opf.contains("rendition:layout") && opf.contains("pre-paginated")) {
            "O pacote não declara layout fixo."
        }

        pages.forEachIndexed { index, page ->
            val n = index + 1
            require(entries.containsKey("OEBPS/${page.imagePath}")) {
                "Imagem ausente na página $n."
            }
            require(entries.containsKey("OEBPS/page$n.xhtml")) {
                "Documento XHTML ausente na página $n."
            }
            require(opf.contains("id=\"xhtml$n\"")) {
                "Página $n ausente do manifesto EPUB."
            }
        }
    }
}

private fun cleanupTemporaryFiles(directory: File) {
    val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
    directory.listFiles()?.forEach { file ->
        if ((file.name.startsWith("hq-source-") || file.name.startsWith("hq-converted-") || file.name.startsWith("hq-page-")) &&
            file.lastModified() < cutoff
        ) {
            file.delete()
        }
    }
}

private fun xmlEscape(value: String): String = value
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&apos;")

private fun compareByNatural(selector: (ComicPage) -> String): Comparator<ComicPage> =
    Comparator { a, b -> naturalCompare(selector(a), selector(b)) }

private fun naturalCompare(left: String, right: String): Int {
    val regex = Regex("(\\d+|\\D+)")
    val a = regex.findAll(left.lowercase(Locale.ROOT)).map { it.value }.toList()
    val b = regex.findAll(right.lowercase(Locale.ROOT)).map { it.value }.toList()
    for (i in 0 until minOf(a.size, b.size)) {
        val x = a[i]
        val y = b[i]
        val result = if (x.all(Char::isDigit) && y.all(Char::isDigit)) {
            x.toBigInteger().compareTo(y.toBigInteger())
        } else x.compareTo(y)
        if (result != 0) return result
    }
    return a.size.compareTo(b.size)
}
