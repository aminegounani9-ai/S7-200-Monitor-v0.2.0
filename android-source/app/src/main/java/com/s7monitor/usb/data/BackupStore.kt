package com.s7monitor.usb.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.s7monitor.core.backup.BackupArchive
import com.s7monitor.core.backup.BackupContents
import com.s7monitor.core.backup.BackupInfo
import java.io.File
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Backup archives in the application's private storage. */
class BackupStore(context: Context) {
    private val folder = folder(context)

    class Item(val file: File, val contents: BackupContents?, val problem: String?)

    /** Newest first. A file that cannot be read is listed with its problem, not hidden. */
    fun list(): List<Item> = folder.listFiles { file -> file.extension == "zip" }.orEmpty().map { file ->
        try {
            Item(file, BackupArchive.read(file), null)
        } catch (error: Exception) {
            Item(file, null, error.message ?: error.javaClass.simpleName)
        }
    }.sortedByDescending { it.contents?.info?.createdAt ?: it.file.lastModified() }

    fun save(info: BackupInfo, files: Map<String, ByteArray>): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(info.createdAt))
        val name = info.plcName.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("").take(40)
        val target = File(folder, "$name-$stamp.zip")
        check(!target.exists()) { "Backup already exists: ${target.name}" }
        BackupArchive.create(target, info, files)
        return target
    }

    companion object {
        fun folder(context: Context) = File(context.filesDir, "backups").apply { mkdirs() }

        fun shareIntent(file: File): Intent {
            val uri = Uri.parse("content://com.s7monitor.usb.backups/${Uri.encode(file.name)}")
            return Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newRawUri(file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}

/** Lets another application read one shared backup. Read only, limited to the backup folder. */
class BackupProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/zip"

    private fun file(uri: Uri): File {
        val name = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException("Invalid backup address")
        return BackupStore.folder(context!!).listFiles().orEmpty().firstOrNull { it.name == name }
            ?: throw FileNotFoundException("Unknown backup")
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Backups are read only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
        val file = file(uri)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            addRow(arrayOf<Any>(file.name, file.length()))
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
}
