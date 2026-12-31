package dev.tinyasr.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/**
 * Lightweight `content://` provider for sharing generated transcript files
 * without pulling in AndroidX.
 */
class FileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = throw UnsupportedOperationException()

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val file = resolve(uri)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            addRow(arrayOf(file.name, file.length()))
        }
    }

    override fun getType(uri: Uri): String {
        val name = resolve(uri).name
        val dot = name.lastIndexOf('.')
        if (dot >= 0 && dot < name.lastIndex) {
            val ext = name.substring(dot + 1).lowercase(Locale.ROOT)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            if (!mime.isNullOrEmpty()) return mime
        }
        return "application/octet-stream"
    }

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = resolve(uri)
        if (!file.isFile) throw FileNotFoundException(file.absolutePath)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun rootFor(context: Context, name: String): File? =
        roots(context).firstOrNull { rootName(context, it) == name }

    private fun resolve(uri: Uri): File {
        val ctx = context ?: throw IllegalArgumentException("missing context for $uri")
        val segments = uri.pathSegments
        if (segments.size < 2) throw IllegalArgumentException("bad uri $uri")
        val root = rootFor(ctx, segments[0])
            ?: throw IllegalArgumentException("unknown root in $uri")
        val rel = segments.subList(1, segments.size).joinToString(File.separator)
        val file = File(root, rel)
        try {
            val rootPath = root.canonicalPath
            val filePath = file.canonicalPath
            if (filePath != rootPath && !filePath.startsWith(rootPath + File.separator)) {
                throw IllegalArgumentException("path escapes root: $uri")
            }
        } catch (e: IOException) {
            throw IllegalArgumentException("bad path in $uri", e)
        }
        return file
    }

    companion object {
        private const val AUTHORITY_SUFFIX = ".fileprovider"

        private fun authority(context: Context): String = context.packageName + AUTHORITY_SUFFIX

        private fun roots(context: Context): List<File> = buildList {
            add(context.filesDir)
            add(context.cacheDir)
            context.getExternalFilesDir(null)?.let { add(it) }
        }

        private fun rootName(context: Context, root: File): String = when {
            root.canonicalPath == context.filesDir.canonicalPath -> "files"
            root.canonicalPath == context.cacheDir.canonicalPath -> "cache"
            else -> "external"
        }

        fun getUriForFile(context: Context, file: File): Uri {
            try {
                val path = file.canonicalPath
                for (root in roots(context)) {
                    val base = root.canonicalPath
                    if (path == base || path.startsWith(base + File.separator)) {
                        val rel = path.substring(base.length).removePrefix(File.separator)
                        val builder = Uri.Builder()
                            .scheme("content")
                            .authority(authority(context))
                            .appendPath(rootName(context, root))
                        if (rel.isNotEmpty()) {
                            rel.split(File.separatorChar)
                                .filter { it.isNotEmpty() }
                                .forEach(builder::appendPath)
                        }
                        return builder.build()
                    }
                }
            } catch (e: Exception) {
                throw IllegalArgumentException("no root covers $file", e)
            }
            throw IllegalArgumentException("no root covers $file")
        }
    }
}
