package com.s7monitor.core.export

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Spreadsheet programs run cells starting with these characters as formulas. */
private fun neutralise(cell: String): String =
    if (cell.isNotEmpty() && cell[0] in "=+-@\t\r" && cell.toDoubleOrNull() == null) "'$cell" else cell

object CsvWriter {
    /** Writes UTF-8 with a byte order mark so Excel shows accents correctly. */
    fun write(output: OutputStream, header: List<String>, rows: Sequence<List<String>>) {
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.write("\uFEFF")
        (sequenceOf(header) + rows).forEach { row ->
            writer.write(row.joinToString(",") { quote(neutralise(it)) })
            writer.write("\r\n")
        }
        writer.flush()
    }

    private fun quote(cell: String): String =
        if (cell.any { it in ",\"\r\n" }) "\"" + cell.replace("\"", "\"\"") + "\"" else cell
}

/** Minimal single-sheet Excel workbook. All cells are text, so nothing is reinterpreted. */
object XlsxWriter {
    const val MAX_ROWS = 1_048_576

    fun write(output: OutputStream, sheetName: String, header: List<String>, rows: Sequence<List<String>>) {
        val zip = ZipOutputStream(output)
        zip.text(
            "[Content_Types].xml",
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>"""
        )
        zip.text(
            "_rels/.rels",
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"""
        )
        zip.text(
            "xl/workbook.xml",
            """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="${escape(sheetName.take(31))}" sheetId="1" r:id="rId1"/></sheets></workbook>"""
        )
        zip.text(
            "xl/_rels/workbook.xml.rels",
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>"""
        )
        zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
        val writer = zip.writer(Charsets.UTF_8)
        writer.write(XML)
        writer.write("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
        (sequenceOf(header) + rows).take(MAX_ROWS).forEachIndexed { index, row ->
            writer.write("""<row r="${index + 1}">""")
            row.forEach { writer.write("""<c t="inlineStr"><is><t xml:space="preserve">${escape(it)}</t></is></c>""") }
            writer.write("</row>")
        }
        writer.write("</sheetData></worksheet>")
        writer.flush()
        zip.closeEntry()
        zip.finish()
    }

    private const val XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""

    private fun ZipOutputStream.text(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write((XML + content).toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun escape(text: String): String = buildString {
        for (c in text) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c < ' ' && c != '\n' && c != '\t' -> append(' ')
            else -> append(c)
        }
    }
}
