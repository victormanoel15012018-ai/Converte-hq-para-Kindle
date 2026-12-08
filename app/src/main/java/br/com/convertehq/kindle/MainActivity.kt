package br.com.convertehq.kindle

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.net.Uri
import com.github.junrar.Archive
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.PDXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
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
    var status by remember { mutableStateOf("Selecione arquivos CBZ, CBR, PDF ou EPUB para começar.") }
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
                val hqCount = selectedComics.count { inputType(it.originalName) == "HQ" }
                val documentCount = selectedComics.size - hqCount
                "${selectedComics.size} arquivo(s) selecionado(s): ${hqCount} HQ(s) e ${documentCount} documento(s)."
            } else "Formato não suportado: ${unsupported.joinToString { it.originalName }}. Use CBZ, CBR, PDF ou EPUB."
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
                Text("CBZ / CBR → HQ EM PÁGINAS  •  PDF / EPUB → TEXTO E DOCUMENTOS", color = InkSoft, fontSize = 10.sp, letterSpacing = 0.5.sp)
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
                            Text("Adicione HQs ou documentos para conversão em lote.", color = InkSoft, fontSize = 11.sp)
                        }
                    }
                    Button(
                        onClick = { openFiles.launch(arrayOf("*/*")) },
                        colors = ButtonDefaults.buttonColors(containerColor = Wine, contentColor = PaperLight),
                        shape = RoundedCornerShape(5.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("＋  ADICIONAR ARQUIVO(S)", letterSpacing = 1.sp) }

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
                                                    "epub" -> prepareEpubForKindle(it, titledName, cacheDirectory)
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
    name.substringAfterLast(".", "").lowercase(Locale.ROOT) in setOf("cbz", "cbr", "pdf", "epub")

private fun inputType(name: String): String = when (name.substringAfterLast(".", "").lowercase(Locale.ROOT)) {
    "cbz", "cbr" -> "HQ"
    "pdf" -> "PDF"
    "epub" -> "EPUB"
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

private fun convertCbzToEpubParts(
    input: InputStream,
    originalName: String,
    tempDir: File,
    maxPartBytes: Long = 180L * 1024L * 1024L
): List<File> {
    val source = File.createTempFile("hq-source-", ".cbz", tempDir)
    val outputs = mutableListOf<File>()
    try {
        FileOutputStream(source).use { target -> input.copyTo(target) }
        ZipFile(source).use { archive ->
            val pages = archive.entries().asSequence()
                .filter { !it.isDirectory }
                .mapNotNull { entry ->
                    val ext = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val media = when (ext) {
                        "jpg", "jpeg" -> "image/jpeg"
                        "png" -> "image/png"
                        "webp" -> "image/webp"
                        "gif" -> "image/gif"
                        else -> null
                    } ?: return@mapNotNull null
                    ComicPage(entry.name, media, "")
                }
                .sortedWith(compareByNatural { it.entryName })
                .toList()
            require(pages.isNotEmpty()) { "O CBZ não contém imagens reconhecidas." }

            val groups = mutableListOf<MutableList<ComicPage>>()
            var current = mutableListOf<ComicPage>()
            var currentBytes = 0L
            pages.forEach { page ->
                val size = archive.getEntry(page.entryName)?.size?.coerceAtLeast(0L) ?: 0L
                if (current.isNotEmpty() && currentBytes + size > maxPartBytes) {
                    groups.add(current)
                    current = mutableListOf()
                    currentBytes = 0L
                }
                current.add(page)
                currentBytes += size
            }
            if (current.isNotEmpty()) groups.add(current)

            val baseTitle = originalName.substringBeforeLast('.', originalName)
            groups.forEachIndexed { groupIndex, group ->
                val partNumber = groupIndex + 1
                val partTitle = if (groups.size == 1) baseTitle
                    else "$baseTitle - Parte $partNumber de ${groups.size}"
                val prepared = group.mapIndexed { index, page ->
                    val ext = page.entryName.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
                    page.copy(imagePath = "images/page${index + 1}.$ext")
                }
                val output = File.createTempFile("hq-converted-", ".epub", tempDir)
                outputs.add(output)
                writeEpubPart(archive, prepared, partTitle, output)
                validateEpubArchive(output, prepared)
            }
        }
        return outputs
    } catch (e: Exception) {
        outputs.forEach { it.delete() }
        throw e
    } finally {
        source.delete()
    }
}

private fun convertCbrToEpubParts(
    input: InputStream,
    originalName: String,
    tempDir: File,
    maxPartBytes: Long = 180L * 1024L * 1024L
): List<File> {
    val source = File.createTempFile("hq-source-", ".cbr", tempDir)
    val extractedPages = mutableListOf<File>()
    val outputs = mutableListOf<File>()
    try {
        FileOutputStream(source).use { target -> input.copyTo(target) }
        Archive(source).use { archive ->
            require(!archive.hasBrokenHeaders()) {
                "O arquivo CBR possui cabeçalhos danificados ou incompatíveis."
            }
            val imageHeaders = archive.fileHeaders
                .filter { !it.isDirectory && isComicImage(it.fileName) }
                .sortedWith(Comparator { a, b -> naturalCompare(a.fileName, b.fileName) })
            require(imageHeaders.isNotEmpty()) { "O CBR não contém imagens reconhecidas." }
            require(imageHeaders.none { it.isEncrypted }) {
                "Este CBR contém páginas protegidas por senha. Arquivos criptografados ainda não são aceitos."
            }

            imageHeaders.forEachIndexed { index, header ->
                val extension = header.fileName.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
                val pageFile = File.createTempFile("hq-page-", ".$extension", tempDir)
                try {
                    FileOutputStream(pageFile).use { output -> archive.extractFile(header, output) }
                    require(pageFile.length() > 0L) {
                        "Não foi possível extrair a página ${index + 1} do CBR."
                    }
                    extractedPages.add(pageFile)
                } catch (e: Exception) {
                    pageFile.delete()
                    throw e
                }
            }
        }

        val groups = mutableListOf<MutableList<File>>()
        var current = mutableListOf<File>()
        var currentBytes = 0L
        extractedPages.forEach { pageFile ->
            val size = pageFile.length()
            if (current.isNotEmpty() && currentBytes + size > maxPartBytes) {
                groups.add(current)
                current = mutableListOf()
                currentBytes = 0L
            }
            current.add(pageFile)
            currentBytes += size
        }
        if (current.isNotEmpty()) groups.add(current)

        val baseTitle = originalName.substringBeforeLast(".", originalName)
        groups.forEachIndexed { groupIndex, group ->
            val title = if (groups.size == 1) baseTitle
                else "$baseTitle - Parte ${groupIndex + 1} de ${groups.size}"
            val prepared = group.mapIndexed { index, file ->
                ComicPage(
                    entryName = file.name,
                    mediaType = detectImageMediaType(file),
                    imagePath = "images/page${index + 1}.${file.extension}",
                    localFile = file
                )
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
        extractedPages.forEach { it.delete() }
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

private data class ExtractedPdfImage(
    val file: File,
    val path: String,
    val isCover: Boolean = false
)

private data class ExtractedPdfPage(
    val number: Int,
    val text: String,
    val images: List<ExtractedPdfImage> = emptyList()
)

private fun convertPdfToEpubParts(
    input: InputStream,
    originalName: String,
    tempDir: File,
    maxPartBytes: Long = 190L * 1024L * 1024L
): List<File> {
    val source = File.createTempFile("hq-source-", ".pdf", tempDir)
    val outputs = mutableListOf<File>()
    val extractedImages = mutableListOf<File>()
    try {
        FileOutputStream(source).use { target -> input.copyTo(target) }
        val extractedPages = mutableListOf<ExtractedPdfPage>()
        PDDocument.load(source).use { document ->
            require(!document.isEncrypted) {
                "Este PDF está protegido por senha e não pode ser convertido."
            }
            require(document.numberOfPages > 0) { "O PDF não contém páginas." }
            for (pageIndex in 0 until document.numberOfPages) {
                val page = document.getPage(pageIndex)
                val stripper = PDFTextStripper().apply {
                    sortByPosition = true
                    startPage = pageIndex + 1
                    endPage = pageIndex + 1
                }
                val text = stripper.getText(document).replace("\\u0000", "").trim()
                val pageImages = mutableListOf<ExtractedPdfImage>()

                // A primeira página é preservada como capa visual completa.
                // O restante do livro continua em texto selecionável.
                if (pageIndex > 0) {
                    val resources = page.resources
                    resources?.xObjectNames?.forEach { name ->
                        val xObject: PDXObject? = resources.getXObject(name)
                        if (xObject is PDImageXObject) {
                            val bitmap = xObject.image
                            val imageFile = File.createTempFile("pdf-image-", ".jpg", tempDir)
                            try {
                                FileOutputStream(imageFile).use { out ->
                                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                                        "Não foi possível extrair uma imagem da página ${pageIndex + 1}."
                                    }
                                }
                                pageImages.add(
                                    ExtractedPdfImage(
                                        imageFile,
                                        "images/page${pageIndex + 1}-image${pageImages.size + 1}.jpg"
                                    )
                                )
                                extractedImages.add(imageFile)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                }
                extractedPages.add(ExtractedPdfPage(pageIndex + 1, text, pageImages))
            }
        }

        // Renderiza somente a primeira página para preservar a capa original.
        // As páginas seguintes não são rasterizadas: texto e imagens são separados.
        val coverFile = File.createTempFile("pdf-cover-", ".jpg", tempDir)
        ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(0).use { page ->
                    val scale = minOf(
                        2.0,
                        kotlin.math.sqrt(12_000_000.0 / (page.width.toDouble() * page.height.toDouble()))
                    ).coerceAtLeast(0.5)
                    val bitmap = Bitmap.createBitmap(
                        (page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888
                    )
                    try {
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        FileOutputStream(coverFile).use { out ->
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                                "Não foi possível preservar a capa do PDF."
                            }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
        extractedImages.add(coverFile)
        extractedPages[0] = extractedPages[0].copy(
            images = listOf(ExtractedPdfImage(coverFile, "images/cover.jpg", isCover = true))
        )

        val totalCharacters = extractedPages.sumOf { it.text.length }
        val minimumText = maxOf(200, extractedPages.size * 20)
        require(totalCharacters >= minimumText) {
            "Este PDF não contém texto selecionável suficiente para uma conversão textual ($totalCharacters caracteres extraídos). Ele pode ser digitalizado como imagem. A conversão por OCR ainda não está disponível."
        }

        val groups = mutableListOf<MutableList<ExtractedPdfPage>>()
        var current = mutableListOf<ExtractedPdfPage>()
        var currentBytes = 0L
        extractedPages.forEach { page ->
            val estimate = page.text.toByteArray(Charsets.UTF_8).size.toLong() + 512L +
                page.images.sumOf { it.file.length() }
            if (current.isNotEmpty() && currentBytes + estimate > maxPartBytes) {
                groups.add(current)
                current = mutableListOf()
                currentBytes = 0L
            }
            current.add(page)
            currentBytes += estimate
        }
        if (current.isNotEmpty()) groups.add(current)

        val baseTitle = originalName.substringBeforeLast(".", originalName)
        groups.forEachIndexed { groupIndex, group ->
            val title = if (groups.size == 1) baseTitle
                else "$baseTitle - Parte ${groupIndex + 1} de ${groups.size}"
            val output = File.createTempFile("hq-converted-", ".epub", tempDir)
            outputs.add(output)
            writeReflowablePdfEpub(group, title, output)
            validateReflowableEpub(output, group.size)
        }
        return outputs
    } catch (e: Exception) {
        outputs.forEach { it.delete() }
        throw e
    } finally {
        extractedImages.forEach { it.delete() }
        source.delete()
    }
}

private fun writeReflowablePdfEpub(pages: List<ExtractedPdfPage>, title: String, output: File) {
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
body{font-family:serif;line-height:1.55;margin:5%;color:#222}
h1{font-size:1.5em;margin:0 0 1em}
.page{margin:0 0 2em;break-after:page}
.page-label{font-size:.75em;color:#777;border-bottom:1px solid #bbb;padding-bottom:.4em}
.content{white-space:pre-wrap;overflow-wrap:anywhere}
figure{margin:1em 0;text-align:center}
figure img{max-width:100%;height:auto;object-fit:contain}
.cover img{width:100%;max-height:90vh}
""".trimIndent())
        val manifest = StringBuilder("""<item id="css" href="styles/book.css" media-type="text/css"/>""")
        val spine = StringBuilder()
        val nav = StringBuilder()
        var imageIndex = 0
        pages.forEachIndexed { index, page ->
            val id = index + 1
            manifest.append("""<item id="page$id" href="page$id.xhtml" media-type="application/xhtml+xml"/>""")
            spine.append("""<itemref idref="page$id"/>""")
            nav.append("""<li><a href="page$id.xhtml">Página ${page.number}</a></li>""")
            val imageMarkup = StringBuilder()
            page.images.forEach { image ->
                imageIndex++
                val itemId = "image$imageIndex"
                val href = image.path
                val coverProperty = if (image.isCover) """ properties="cover-image"""" else ""
                manifest.append("""<item id="$itemId" href="$href" media-type="image/jpeg"$coverProperty/>""")
                imageMarkup.append(
                    """<figure class="${if (image.isCover) "cover" else "illustration"}"><img src="$href" alt="${if (image.isCover) "Capa original do documento" else "Imagem extraída do PDF"}"/></figure>"""
                )
            }
            page.images.forEach { image -> addFile("OEBPS/${image.path}", image.file) }
            val safeText = xmlEscape(page.text)
            val body = safeText.split("\n").joinToString("<br/>")
            add("OEBPS/page$id.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="pt-BR">
<head><title>${xmlEscape(title)} - Página ${page.number}</title><link rel="stylesheet" type="text/css" href="styles/book.css"/></head>
<body><section class="page">$imageMarkup<h1>${xmlEscape(title)}</h1><div class="page-label">Página original ${page.number}</div><p class="content">$body</p></section></body></html>""")
        }
        add("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Sumário</title></head><body><nav epub:type="toc" id="toc"><h1>Sumário</h1><ol>$nav</ol></nav></body></html>""")
        add("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid" xml:lang="pt-BR">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="bookid">urn:uuid:${java.util.UUID.randomUUID()}</dc:identifier><dc:title>${xmlEscape(title)}</dc:title><dc:language>pt-BR</dc:language><meta property="dcterms:modified">${java.time.Instant.now().toString().substring(0,19)}Z</meta><meta property="rendition:layout">reflowable</meta></metadata>
<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest>
<spine>$spine</spine></package>""")
    }
}

private fun validateReflowableEpub(file: File, pageCount: Int) {
    require(file.isFile && file.length() > 0L) { "O EPUB refluível gerado está vazio." }
    ZipFile(file).use { zip ->
        val names = zip.entries().asSequence().map { it.name }.toSet()
        require("mimetype" in names && "META-INF/container.xml" in names && "OEBPS/content.opf" in names && "OEBPS/nav.xhtml" in names) {
            "Estrutura EPUB3 incompleta."
        }
        val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).bufferedReader().use { it.readText() }
        require(opf.contains("version=\"3.0\"") && opf.contains("reflowable")) { "O arquivo não declara EPUB3 refluível." }
        repeat(pageCount) { require("OEBPS/page${it + 1}.xhtml" in names) { "Página textual ausente no EPUB." } }
        val pageEntries = names.filter { it.startsWith("OEBPS/page") && it.endsWith(".xhtml") }
        pageEntries.forEach { pagePath ->
            val pageXhtml = zip.getInputStream(zip.getEntry(pagePath)).bufferedReader().use { it.readText() }
            Regex("""(?:src|href)="([^"]+)"""").findAll(pageXhtml).forEach { match ->
                val resource = match.groupValues[1]
                if (resource.startsWith("images/")) {
                    require("OEBPS/$resource" in names) {
                        "Imagem referenciada mas ausente no EPUB: $resource"
                    }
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
