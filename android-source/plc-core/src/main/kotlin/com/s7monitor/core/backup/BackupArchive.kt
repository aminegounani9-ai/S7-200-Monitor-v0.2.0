package com.s7monitor.core.backup

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** What an archive really contains. Never call a data export a program backup. */
enum class BackupKind {
    /** Some memory areas read from the PLC. Cannot restore a PLC. */
    PARTIAL_DATA_EXPORT,

    /** Compiled program block copied from the CPU. Not readable text, and not a full PLC backup. */
    PROGRAM_BLOCK_COPY,

    /** A file the user imported, such as a STEP 7-Micro/WIN project. Not read from the PLC. */
    IMPORTED_PROJECT_FILE
}

data class BackupInfo(
    val kind: BackupKind,
    val createdAt: Long,
    val plcName: String,
    val machine: String = "",
    val unit: String = "",
    val description: String = "",
    val notes: String = "",
    /** Identification text read from the CPU, empty when none was read. */
    val cpuIdentification: String = "",
    val appVersion: String = ""
)

class BackupContents(val info: BackupInfo, val hashes: Map<String, String>)

class IntegrityException(message: String) : Exception(message)

/** A ZIP holding the saved files and a manifest with the SHA-256 of each one. */
object BackupArchive {
    private const val MANIFEST = "manifest.properties"
    private const val FORMAT = "1"

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun sha256(file: File): String = file.inputStream().use { sha256(it) }

    /** Writes to a temporary file first, so an interrupted backup never looks complete. */
    fun create(target: File, info: BackupInfo, files: Map<String, ByteArray>) {
        require(files.isNotEmpty()) { "Nothing to save" }
        val manifest = Properties().apply {
            setProperty("format", FORMAT)
            setProperty("kind", info.kind.name)
            setProperty("createdAt", info.createdAt.toString())
            setProperty("plcName", info.plcName)
            setProperty("machine", info.machine)
            setProperty("unit", info.unit)
            setProperty("description", info.description)
            setProperty("notes", info.notes)
            setProperty("cpuIdentification", info.cpuIdentification)
            setProperty("appVersion", info.appVersion)
            files.forEach { (name, data) -> setProperty("sha256.$name", sha256(data.inputStream())) }
        }
        val temporary = File(target.path + ".tmp")
        ZipOutputStream(temporary.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            // Encoded first: Properties.store must not close the archive.
            zip.write(java.io.ByteArrayOutputStream().also { manifest.store(it, null) }.toByteArray())
            zip.closeEntry()
            files.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry("data/$name"))
                zip.write(data)
                zip.closeEntry()
            }
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw java.io.IOException("Could not save ${target.name}")
        }
    }

    /** Reads the manifest without checking the data files. */
    fun read(file: File): BackupContents = ZipFile(file).use { readManifest(it) }

    /** Recomputes every hash and refuses missing, altered or unlisted files. */
    fun verify(file: File): BackupContents = ZipFile(file).use { zip ->
        val contents = readManifest(zip)
        val present = zip.entries().asSequence().map { it.name }.filter { it != MANIFEST }.toSet()
        val listed = contents.hashes.keys.map { "data/$it" }.toSet()
        if (present != listed) throw IntegrityException("Files do not match the manifest")
        contents.hashes.forEach { (name, expected) ->
            val actual = zip.getInputStream(zip.getEntry("data/$name")).use { sha256(it) }
            if (actual != expected) throw IntegrityException("$name was altered")
        }
        contents
    }

    private fun readManifest(zip: ZipFile): BackupContents {
        val entry = zip.getEntry(MANIFEST) ?: throw IntegrityException("Manifest is missing")
        val manifest = Properties().apply { zip.getInputStream(entry).use { load(it) } }
        if (manifest.getProperty("format") != FORMAT) throw IntegrityException("Unknown backup format")
        fun text(key: String) = manifest.getProperty(key, "")
        val kind = BackupKind.entries.firstOrNull { it.name == text("kind") }
            ?: throw IntegrityException("Unknown backup kind")
        val hashes = manifest.stringPropertyNames().filter { it.startsWith("sha256.") }.sorted()
            .associate { it.removePrefix("sha256.") to manifest.getProperty(it) }
        if (hashes.isEmpty()) throw IntegrityException("Backup is empty")
        return BackupContents(
            BackupInfo(
                kind, text("createdAt").toLongOrNull() ?: throw IntegrityException("Invalid date"),
                text("plcName"), text("machine"), text("unit"), text("description"), text("notes"),
                text("cpuIdentification"), text("appVersion")
            ),
            hashes
        )
    }
}
