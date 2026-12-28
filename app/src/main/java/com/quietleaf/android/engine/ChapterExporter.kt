package com.quietleaf.android.engine

import com.quietleaf.android.model.NovelChapterSession
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class ExportContentMode(val label: String) {
    TRANSLATED("Перевод"),
    ORIGINAL("Оригинал"),
    BILINGUAL("Билингва")
}

enum class ExportFormat(val label: String, val mimeType: String, val extension: String) {
    TXT("TXT", "text/plain", "txt"),
    EPUB("EPUB", "application/epub+zip", "epub")
}

/**
 * Pure-JVM chapter exporter generating valid UTF-8 TXT and EPUB 3.0 archives
 * for Android Storage Access Framework (no storage permissions required).
 */
object ChapterExporter {
    private val badFileCharsRegex = Regex("""[\\/:*?"<>|\u0000-\u001F]+""")

    fun safeFileName(title: String, ext: String): String {
        val cleanExt = ext.trim().lowercase().removePrefix(".")
        val base = title
            .replace(badFileCharsRegex, " ")
            .replace("..", "")
            .trim()
            .replace(Regex("""\s+"""), "_")
            .take(64)
            .trim('_')
            .ifBlank { "quietleaf_chapter" }
        return "$base.$cleanExt"
    }

    fun buildTxt(chapter: NovelChapterSession, mode: ExportContentMode): ByteArray {
        val heading = when (mode) {
            ExportContentMode.ORIGINAL -> chapter.title
            ExportContentMode.TRANSLATED, ExportContentMode.BILINGUAL -> chapter.translatedTitle ?: chapter.title
        }
        val sb = StringBuilder()
        sb.append(heading.trim()).append("\n\n")
        for (p in chapter.paragraphs) {
            if (p.isImage) continue
            when (mode) {
                ExportContentMode.ORIGINAL -> sb.append(p.original.trim()).append("\n\n")
                ExportContentMode.TRANSLATED -> sb.append((p.translated ?: p.original).trim()).append("\n\n")
                ExportContentMode.BILINGUAL -> {
                    sb.append(p.original.trim()).append("\n")
                    if (!p.translated.isNullOrBlank()) {
                        sb.append(p.translated.trim()).append("\n")
                    }
                    sb.append("\n")
                }
            }
        }
        return sb.toString().trimEnd().plus("\n").toByteArray(Charsets.UTF_8)
    }

    fun buildEpub(chapter: NovelChapterSession, mode: ExportContentMode): ByteArray {
        val title = when (mode) {
            ExportContentMode.ORIGINAL -> chapter.title
            ExportContentMode.TRANSLATED, ExportContentMode.BILINGUAL -> chapter.translatedTitle ?: chapter.title
        }.ifBlank { "Глава" }
        val bookId = "urn:uuid:${UUID.nameUUIDFromBytes(chapter.sourceUrl.ifBlank { title }.toByteArray(Charsets.UTF_8))}"
        val lang = if (mode == ExportContentMode.ORIGINAL) "und" else "ru"

        val bodyHtml = buildString {
            append("<h1>").append(escapeXml(title)).append("</h1>\n")
            for (p in chapter.paragraphs) {
                if (p.isImage) continue
                when (mode) {
                    ExportContentMode.ORIGINAL -> {
                        append("<p>").append(escapeXml(p.original.trim())).append("</p>\n")
                    }
                    ExportContentMode.TRANSLATED -> {
                        append("<p>").append(escapeXml((p.translated ?: p.original).trim())).append("</p>\n")
                    }
                    ExportContentMode.BILINGUAL -> {
                        append("<p class=\"orig\">").append(escapeXml(p.original.trim())).append("</p>\n")
                        if (!p.translated.isNullOrBlank()) {
                            append("<p class=\"trans\">").append(escapeXml(p.translated.trim())).append("</p>\n")
                        }
                    }
                }
            }
        }

        val chapterXhtml = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="$lang">
<head>
  <meta charset="UTF-8" />
  <title>${escapeXml(title)}</title>
  <style>
    body { font-family: serif; line-height: 1.6; margin: 1em; }
    .orig { color: #666; font-size: 0.9em; margin-bottom: 0.25em; }
    .trans { margin-top: 0; margin-bottom: 1.1em; }
  </style>
</head>
<body>
$bodyHtml</body>
</html>
"""

        val navXhtml = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$lang">
<head><meta charset="UTF-8" /><title>${escapeXml(title)}</title></head>
<body>
  <nav epub:type="toc" id="toc">
    <ol><li><a href="chapter.xhtml">${escapeXml(title)}</a></li></ol>
  </nav>
</body>
</html>
"""

        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">$bookId</dc:identifier>
    <dc:title>${escapeXml(title)}</dc:title>
    <dc:language>$lang</dc:language>
    <dc:creator>QuietLeaf</dc:creator>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav" />
    <item id="ch1" href="chapter.xhtml" media-type="application/xhtml+xml" />
  </manifest>
  <spine>
    <itemref idref="ch1" />
  </spine>
</package>
"""

        val containerXml = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml" />
  </rootfiles>
</container>
"""

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            // EPUB spec requires `mimetype` first and uncompressed (STORED)
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply { update(mimeBytes) }.value
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                this.crc = crc
            }
            zos.putNextEntry(mimeEntry)
            zos.write(mimeBytes)
            zos.closeEntry()

            putUtf8Entry(zos, "META-INF/container.xml", containerXml)
            putUtf8Entry(zos, "OEBPS/content.opf", opf)
            putUtf8Entry(zos, "OEBPS/nav.xhtml", navXhtml)
            putUtf8Entry(zos, "OEBPS/chapter.xhtml", chapterXhtml)
        }
        return out.toByteArray()
    }

    fun validateEpubBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 100) return false
        val found = mutableSetOf<String>()
        return runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var first = true
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (first) {
                        if (entry.name != "mimetype") return@use false
                        first = false
                    }
                    found.add(entry.name)
                    zis.closeEntry()
                }
                found.contains("mimetype") &&
                    found.contains("META-INF/container.xml") &&
                    found.contains("OEBPS/content.opf") &&
                    found.contains("OEBPS/chapter.xhtml")
            }
        }.getOrDefault(false)
    }

    private fun putUtf8Entry(zos: ZipOutputStream, name: String, content: String) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        zos.putNextEntry(ZipEntry(name))
        zos.write(bytes)
        zos.closeEntry()
    }

    internal fun escapeXml(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> if (ch >= ' ' || ch == '\n' || ch == '\r' || ch == '\t') sb.append(ch)
            }
        }
        return sb.toString()
    }
}
