package br.com.convertehq.kindle

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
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
                ConverterScreen(contentResolver)
            }
        }
    }
}

@Composable
private fun ConverterScreen(resolver: ContentResolver) {
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var selectedName by remember { mutableStateOf("Nenhum arquivo selecionado") }
    var status by remember { mutableStateOf("Selecione uma HQ em formato CBZ para começar.") }
    var busy by remember { mutableStateOf(false) }
    var pendingEpub by remember { mutableStateOf<ByteArray?>(null) }
    val scope = rememberCoroutineScope()

    val openFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            selectedUri = uri
            selectedName = queryDisplayName(resolver, uri) ?: "HQ selecionada"
            status = if (selectedName.lowercase(Locale.ROOT).endsWith(".cbz")) {
                "Arquivo pronto para conversão."
            } else {
                "Nesta versão inicial, a conversão está habilitada para arquivos CBZ."
            }
            pendingEpub = null
        }
    }

    val saveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/epub+zip")
    ) { destination ->
        val bytes = pendingEpub
        if (destination != null && bytes != null) {
            scope.launch {
                busy = true
                status = "Salvando EPUB..."
                try {
                    withContext(Dispatchers.IO) {
                        resolver.openOutputStream(destination)?.use { it.write(bytes) }
                            ?: error("Não foi possível abrir o destino.")
                    }
                    status = "EPUB exportado com sucesso."
                } catch (e: Exception) {
                    status = "Falha ao salvar: ${e.message ?: "erro desconhecido"}"
                } finally {
                    busy = false
                    pendingEpub = null
                }
            }
        } else {
            pendingEpub = null
            busy = false
            status = "Exportação cancelada. O arquivo original continua selecionado."
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
        Column(
            modifier = Modifier.fillMaxSize().padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text("HQ PARA KINDLE", color = Accent, fontSize = 13.sp)
            Text("Converta suas HQs.", color = Color.White, fontSize = 29.sp)
            Text(
                "Transforme arquivos CBZ em EPUB de layout fixo para leitura.",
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
                            val result = withContext(Dispatchers.IO) {
                                if (!selectedName.lowercase(Locale.ROOT).endsWith(".cbz")) {
                                    error("Formato não suportado nesta versão.")
                                }
                                val input = resolver.openInputStream(uri)
                                    ?: error("Não foi possível abrir o arquivo.")
                                input.use { convertCbzToEpub(it, selectedName) }
                            }
                            pendingEpub = result
                            saveFile.launch(selectedName.substringBeforeLast('.', selectedName) + ".epub")
                        } catch (e: Exception) {
                            status = "Não foi possível converter: ${e.message ?: "erro desconhecido"}"
                            busy = false
                        }
                    }
                },
                enabled = selectedUri != null && !busy &&
                    selectedName.lowercase(Locale.ROOT).endsWith(".cbz"),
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
                Column(Modifier.padding(16.dp)) {
                    Text("STATUS", color = Muted, fontSize = 11.sp)
                    Spacer(Modifier.height(7.dp))
                    Text(status, color = Color.White, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("Versão inicial • CBZ → EPUB3 Fixed Layout", color = Muted, fontSize = 12.sp)
        }
    }
}

private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
    val cursor = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
    return cursor?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}

private data class ComicPage(val name: String, val bytes: ByteArray, val mediaType: String)

private fun convertCbzToEpub(input: InputStream, originalName: String): ByteArray {
    val pages = mutableListOf<ComicPage>()
    ZipInputStream(BufferedInputStream(input)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.isDirectory) {
                val name = entry.name
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val media = when (ext) {
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "gif" -> "image/gif"
                    else -> null
                }
                if (media != null) {
                    val out = ByteArrayOutputStream()
                    zip.copyTo(out)
                    pages += ComicPage(name, out.toByteArray(), media)
                }
            }
            zip.closeEntry()
        }
    }
    require(pages.isNotEmpty()) { "O CBZ não contém imagens reconhecidas." }
    val ordered = pages.sortedWith(compareByNatural { it.name })
    val title = originalName.substringBeforeLast('.', originalName)
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { epub ->
        fun add(path: String, bytes: ByteArray, stored: Boolean = false) {
            val entry = ZipEntry(path)
            if (stored) {
                entry.method = ZipEntry.STORED
                entry.size = bytes.size.toLong()
                val crc = java.util.zip.CRC32().apply { update(bytes) }
                entry.crc = crc.value
            }
            epub.putNextEntry(entry)
            epub.write(bytes)
            epub.closeEntry()
        }
        add("mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII), true)
        add("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
 <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""".toByteArray())
        val manifest = StringBuilder()
        val spine = StringBuilder()
        val nav = StringBuilder()
        ordered.forEachIndexed { index, page ->
            val id = "page${index + 1}"
            val imageName = "images/${id}.${page.name.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)}"
            add("OEBPS/$imageName", page.bytes)
            manifest.append("""<item id="$id" href="$imageName" media-type="${page.mediaType}"/>""")
            manifest.append("""<item id="xhtml${index + 1}" href="page${index + 1}.xhtml" media-type="application/xhtml+xml"/>""")
            spine.append("""<itemref idref="xhtml${index + 1}"/>""")
            nav.append("""<li><a href="page${index + 1}.xhtml">Página ${index + 1}</a></li>""")
            val xhtml = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>${xmlEscape(title)} - Página ${index + 1}</title>
<meta name="viewport" content="width=1200,height=1800"/>
<style>html,body{margin:0;padding:0;width:100%;height:100%;background:#fff}img{display:block;width:100%;height:100%;object-fit:contain}</style>
</head><body><img src="$imageName" alt="Página ${index + 1}"/></body></html>"""
            add("OEBPS/page${index + 1}.xhtml", xhtml.toByteArray())
        }
        val navDoc = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Sumário</title></head><body><nav epub:type="toc" id="toc"><h1>Sumário</h1><ol>$nav</ol></nav></body></html>"""
        add("OEBPS/nav.xhtml", navDoc.toByteArray())
        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid" xml:lang="pt-BR" prefix="rendition: http://www.idpf.org/vocab/rendition/#">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="bookid">urn:uuid:${java.util.UUID.randomUUID()}</dc:identifier>
<dc:title>${xmlEscape(title)}</dc:title><dc:language>pt-BR</dc:language>
<meta property="dcterms:modified">${java.time.Instant.now().toString().substring(0,19)}Z</meta>
<meta property="rendition:layout">pre-paginated</meta><meta property="rendition:orientation">auto</meta><meta property="rendition:spread">auto</meta>
</metadata>
<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest>
<spine page-progression-direction="ltr">$spine</spine>
</package>"""
        add("OEBPS/content.opf", opf.toByteArray())
    }
    return output.toByteArray()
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
