package dev.tinyasr.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream

/**
 * Owns the app's model directory (`filesDir/tinyasr`).
 *
 * Supports all model artifacts published under `TelegramMessenger/TinyASR`:
 * - `*.tzf` / `*.tzf.gz` (`TZF1`–`TZF9` language packs)
 * - `silero_vad.onnx` / `silero_vad.onnx.gz` (required VAD)
 * - `tinylid.bin` / `tinylid.bin.gz` (`TLID` spoken language ID)
 * - `tinypar.tpar` / `tinypar.tpar.gz` (`TPAR` paragraph segmentation)
 *
 * Files live in internal storage so installed models survive smooth in-place
 * APK updates without requiring uninstall.
 */
object ModelStore {

    private const val TAG = "tinyasr"

    const val VAD = "silero_vad.onnx"
    const val LID = "tinylid.bin"
    const val PAR = "tinypar.tpar"

    private const val IO_BUF = 1 shl 16
    private val DUPLICATE_SUFFIX = Pattern.compile("\\s*\\(\\d+\\)$")
    private val SAFE_NAME = Pattern.compile("[^a-zA-Z0-9._-]")

    @Volatile
    private var dirPath: File? = null

    fun dir(context: Context): File {
        val dir = File(context.filesDir, "tinyasr")
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "could not create $dir")
        }
        dirPath = dir
        return dir
    }

    fun vadFile(): File {
        val dir = dirPath ?: throw IllegalStateException("model directory not initialised")
        return File(dir, VAD)
    }

    fun vad(context: Context): File = File(dir(context), VAD)
    fun lid(context: Context): File = File(dir(context), LID)
    fun par(context: Context): File = File(dir(context), PAR)

    fun hasVad(context: Context): Boolean = vad(context).let { it.isFile && it.length() > 0L }
    fun hasLid(context: Context): Boolean = lid(context).let { it.isFile && it.length() > 0L }
    fun hasPar(context: Context): Boolean = par(context).let { it.isFile && it.length() > 0L }

    /** Installed `.tzf` packs sorted case-insensitively by filename. */
    fun packs(context: Context): List<File> {
        val files = dir(context).listFiles() ?: return emptyList()
        return files
            .filter { it.isFile && it.length() > 0L && it.name.lowercase(Locale.ROOT).endsWith(".tzf") }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    fun isKnown(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        val n = normalizeCandidateName(name).lowercase(Locale.ROOT)
        return n.endsWith(".tzf") || n == VAD || n == LID || n == PAR || n.endsWith(".tpar")
    }

    /**
     * Checks whether a shared/opened URI looks like a TinyASR model file so
     * `ACTION_SEND` / `ACTION_VIEW` routes downloads directly to model import
     * instead of audio decoding.
     */
    fun looksLikeModel(context: Context, uri: Uri?, mimeType: String?): Boolean {
        if (uri == null) return false
        val rawName = displayName(context, uri).lowercase(Locale.ROOT)
        if (rawName.contains(".tzf") ||
            rawName.contains("silero_vad") ||
            rawName.contains("tinylid") ||
            rawName.contains("tinypar") ||
            rawName.endsWith(".onnx") ||
            rawName.endsWith(".tpar") ||
            rawName.endsWith(".gz") ||
            rawName.endsWith(".gzip")
        ) {
            return true
        }
        val mime = mimeType?.lowercase(Locale.ROOT) ?: ""
        return mime.contains("gzip")
    }

    /** Copies any bundled files under `assets/models` (no-op when none are shipped). */
    fun installBundled(context: Context) {
        val names = try {
            context.assets.list("models")
        } catch (_: IOException) {
            null
        } ?: return
        for (name in names) {
            if (isKnown(name)) {
                copyAsset(context, name)
            }
        }
    }

    /**
     * Imports a single document URI into the internal model directory.
     *
     * Handles plain and gzipped HuggingFace files (`*.tzf.gz`,
     * `silero_vad.onnx.gz`, `tinylid.bin.gz`, `tinypar.tpar.gz`), double-gzip
     * wrappers, duplicate suffixes (`en.tzf.gz (1)`, `en.tzf (1).gz`), trailing
     * transport suffixes (`.bin`, `.txt`), and opaque `content://` URIs via
     * header magic sniffing.
     */
    @Throws(IOException::class)
    fun importUri(context: Context, uri: Uri): File {
        val originalName = displayName(context, uri)
        val candidate = normalizeCandidateName(originalName)
        val modelDir = dir(context)
        val stamp = System.nanoTime()
        val tmpA = File(modelDir, "import-$stamp.part")
        val tmpB = File(modelDir, "import-$stamp.dec")

        try {
            val raw = context.contentResolver.openInputStream(uri)
                ?: throw IOException("cannot read $originalName")
            raw.use { copyStream(it, tmpA) }

            if (tmpA.length() == 0L) {
                throw IOException("$originalName is empty")
            }

            // Decompress up to 2 gzip layers (handles double-compressed downloads).
            var payload = tmpA
            var spare = tmpB
            var pass = 0
            while (pass < 2 && isGzipFile(payload)) {
                try {
                    GZIPInputStream(BufferedInputStream(FileInputStream(payload), IO_BUF), IO_BUF)
                        .use { copyStream(it, spare) }
                } catch (e: IOException) {
                    throw IOException("failed to decompress $originalName: ${e.message}", e)
                }
                val swap = payload
                payload = spare
                spare = swap
                pass++
            }

            val resolvedName = resolveTargetName(payload, candidate, originalName)
            validate(payload, resolvedName)

            val out = File(modelDir, resolvedName)
            replaceFile(payload, out)
            Log.i(TAG, "imported $resolvedName (${out.length()} bytes) from $originalName")
            return out
        } finally {
            deleteQuietly(tmpA)
            deleteQuietly(tmpB)
        }
    }

    /** Returns the TZF format version (`1`..`9`) or `0` if not a valid TZF header. */
    fun tzfVersion(pack: File?): Int {
        if (pack == null || !pack.isFile || pack.length() < 4L) return 0
        return try {
            val head = readHeader(pack, 4)
            if (isTzfHeader(head)) head[3].toInt() - '0'.code else 0
        } catch (_: IOException) {
            0
        }
    }

    /**
     * Reads language codes directly from a `TZF3`–`TZF9` header without loading
     * the native engine. Returns an empty list for `TZF1`/`TZF2` or on error.
     */
    fun readLanguages(pack: File?): List<String> {
        val langs = ArrayList<String>()
        if (pack == null || !pack.isFile || pack.length() < 16L) return langs
        try {
            DataInputStream(BufferedInputStream(FileInputStream(pack), 16384)).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!isTzfHeader(magic)) return langs
                val ver = magic[3].toInt().toChar()
                if (ver < '3' || ver > '9') return langs

                val nSettings = readLeInt(input)
                if (nSettings < 0 || nSettings > 4096) return langs
                repeat(nSettings) {
                    val keyLen = readLeUnsignedShort(input)
                    if (keyLen > 512) return langs
                    skipFully(input, (keyLen + 4).toLong())
                }

                val nText = readLeInt(input)
                if (nText < 0 || nText > 4096) return langs
                repeat(nText) {
                    val keyLen = readLeUnsignedShort(input)
                    if (keyLen > 512) return langs
                    val keyBytes = ByteArray(keyLen)
                    input.readFully(keyBytes)
                    val valLen = readLeUnsignedShort(input)
                    if (valLen > 2048) return langs
                    val valBytes = ByteArray(valLen)
                    input.readFully(valBytes)
                    val key = String(keyBytes, Charsets.UTF_8)
                    // Match "lang.0", "lang.1", ... (exclude "lang.0.full_stop", etc.)
                    if (key.startsWith("lang.") && key.indexOf('.', 5) < 0) {
                        val code = String(valBytes, Charsets.UTF_8).trim().lowercase(Locale.ROOT)
                        if (code.isNotEmpty() && code !in langs) {
                            langs.add(code)
                        }
                    }
                }
            }
        } catch (_: IOException) {
            // Fall back to cached or filename-derived language codes.
        }
        return langs
    }

    fun describe(context: Context): String {
        val installed = packs(context)
        if (installed.isEmpty()) {
            return if (hasVad(context)) "VAD ready · no packs" else "No models installed"
        }
        return installed.joinToString(" · ") { f ->
            val ver = tzfVersion(f)
            val tag = if (ver > 0) " [TZF$ver]" else ""
            String.format(Locale.US, "%s%s %.1f MB", f.name, tag, f.length() / 1048576.0)
        }
    }

    /** All installed model files sorted with `.tzf` packs first, then VAD/LID/PAR. */
    fun installedFiles(context: Context): List<File> {
        val files = dir(context).listFiles() ?: return emptyList()
        val packsList = files
            .filter { it.isFile && it.length() > 0L && it.name.lowercase(Locale.ROOT).endsWith(".tzf") }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        val extras = listOf(VAD, LID, PAR)
            .map { File(dir(context), it) }
            .filter { it.isFile && it.length() > 0L }
        return packsList + extras
    }

    /** Deletes a single installed model file (`.tzf`, VAD, LID, or PAR) safely. */
    fun deleteFile(context: Context, file: File): Boolean {
        val dirCanon = try {
            dir(context).canonicalPath
        } catch (_: IOException) {
            return false
        }
        val fileCanon = try {
            file.canonicalPath
        } catch (_: IOException) {
            return false
        }
        if (!fileCanon.startsWith(dirCanon + File.separator)) return false
        if (!isKnown(file.name)) return false
        val removed = file.delete()
        if (removed) {
            log(context, "deleted ${file.name}")
        }
        return removed
    }

    /** Deletes a single installed `.tzf` pack safely. */
    fun deletePack(context: Context, pack: File): Boolean = deleteFile(context, pack)

    /** Total size in bytes of all installed model files inside `filesDir/tinyasr`. */
    fun totalBytes(context: Context): Long = installedFiles(context).sumOf { it.length() }

    fun log(context: Context, line: String) {
        val file = File(context.filesDir, "tinyasr.log")
        if (file.length() > 64 * 1024L) {
            val old = File(context.filesDir, "tinyasr.old.log")
            deleteQuietly(old)
            file.renameTo(old)
        }
        try {
            OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8).use { writer ->
                writer.write(SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()))
                writer.write("  ")
                writer.write(line)
                writer.write('\n'.code)
            }
        } catch (e: IOException) {
            Log.w(TAG, "log write failed", e)
        }
    }

    fun readLog(context: Context): String {
        val file = File(context.filesDir, "tinyasr.log")
        if (!file.isFile) return ""
        return try {
            file.readText(Charsets.UTF_8)
        } catch (e: IOException) {
            "cannot read log: $e"
        }
    }

    // --- internals ---

    private fun normalizeCandidateName(raw: String?): String {
        var name = sanitize((raw ?: "").trim())
        repeat(6) {
            val prev = name
            name = DUPLICATE_SUFFIX.matcher(name).replaceAll("").trim()
            val lower = name.lowercase(Locale.ROOT)
            name = when {
                lower.endsWith(".gz") -> name.dropLast(3).trim()
                lower.endsWith(".gzip") -> name.dropLast(5).trim()
                lower.endsWith(".tzf.bin") || lower.endsWith(".onnx.bin") ||
                    lower.endsWith(".tpar.bin") -> name.dropLast(4).trim()
                lower.endsWith(".tzf.txt") || lower.endsWith(".onnx.txt") ||
                    lower.endsWith(".tpar.txt") -> name.dropLast(4).trim()
                else -> name
            }
            if (name == prev) return name
        }
        return name
    }

    @Throws(IOException::class)
    private fun resolveTargetName(payload: File, candidate: String, originalName: String): String {
        val head = readHeader(payload, 8)
        val lower = candidate.lowercase(Locale.ROOT)

        if (isTzfHeader(head)) {
            var base = when {
                lower.endsWith(".tzf") -> candidate.dropLast(4)
                lower.contains(".tzf") -> candidate.substring(0, lower.indexOf(".tzf"))
                else -> derivePackStem(payload, candidate)
            }
            base = SAFE_NAME.matcher(base).replaceAll("_").replace(Regex("_+"), "_").trim('_')
            if (base.isEmpty() || base.startsWith('.')) {
                base = "model"
            }
            return "$base.tzf"
        }

        if (isTlidHeader(head)) return LID
        if (isTparHeader(head) || lower == PAR || lower.contains("tinypar") || lower.endsWith(".tpar")) {
            return PAR
        }
        if (lower == VAD || lower.contains("silero") || lower.endsWith(".onnx")) {
            return VAD
        }
        if (lower == LID || lower.contains("tinylid")) {
            throw IOException("$originalName is not a valid TLID model")
        }
        if (looksLikeOnnxProtobuf(payload, head)) {
            return VAD
        }

        throw IOException(
            "Unsupported file '$originalName' — pick *.tzf / *.tzf.gz, $VAD, $LID, or $PAR"
        )
    }

    private fun derivePackStem(payload: File, fallback: String): String {
        val langs = readLanguages(payload)
        if (langs.isNotEmpty()) {
            return langs.joinToString("-")
        }
        val clean = SAFE_NAME.matcher(fallback).replaceAll("_").trim('_')
        return clean.ifEmpty { "model" }
    }

    @Throws(IOException::class)
    private fun isGzipFile(file: File): Boolean {
        if (file.length() < 2L) return false
        val head = readHeader(file, 2)
        return (head[0].toInt() and 0xff) == 0x1f && (head[1].toInt() and 0xff) == 0x8b
    }

    private fun isTzfHeader(head: ByteArray): Boolean =
        head.size >= 4 &&
            head[0] == 'T'.code.toByte() &&
            head[1] == 'Z'.code.toByte() &&
            head[2] == 'F'.code.toByte() &&
            head[3] in '1'.code.toByte()..'9'.code.toByte()

    private fun isTlidHeader(head: ByteArray): Boolean =
        head.size >= 4 &&
            head[0] == 'T'.code.toByte() &&
            head[1] == 'L'.code.toByte() &&
            head[2] == 'I'.code.toByte() &&
            head[3] == 'D'.code.toByte()

    private fun isTparHeader(head: ByteArray): Boolean =
        head.size >= 4 &&
            head[0] == 'T'.code.toByte() &&
            head[1] == 'P'.code.toByte() &&
            head[2] == 'A'.code.toByte() &&
            head[3] == 'R'.code.toByte()

    /** Heuristic fallback for opaque URIs delivering Silero VAD ONNX protobuf bytes. */
    private fun looksLikeOnnxProtobuf(file: File, head: ByteArray): Boolean {
        if (file.length() < 100_000L || file.length() > 10_000_000L || head.isEmpty()) return false
        val tag = head[0].toInt() and 0xff
        return tag == 0x08 || tag == 0x0a || tag == 0x12 || tag == 0x1a || tag == 0x22 || tag == 0x3a
    }

    @Throws(IOException::class)
    private fun readHeader(file: File, maxBytes: Int): ByteArray {
        val buf = ByteArray(maxBytes)
        FileInputStream(file).use { input ->
            var off = 0
            while (off < maxBytes) {
                val n = input.read(buf, off, maxBytes - off)
                if (n < 0) break
                off += n
            }
            return if (off < maxBytes) buf.copyOf(off) else buf
        }
    }

    @Throws(IOException::class)
    private fun validate(file: File, name: String) {
        val head = readHeader(file, 4)
        if (head.size < 4) throw IOException("$name is too small to be a model")
        val lower = name.lowercase(Locale.ROOT)
        when {
            lower.endsWith(".tzf") -> {
                if (!isTzfHeader(head)) {
                    throw IOException("$name is not a valid TZF1–TZF9 pack")
                }
            }
            lower == LID -> {
                if (!isTlidHeader(head)) {
                    throw IOException("$name is not a valid TLID model")
                }
            }
            lower == VAD -> {
                if (file.length() < 64L) {
                    throw IOException("$name is too small to be a valid ONNX VAD model")
                }
            }
            lower == PAR -> {
                if (file.length() < 64L) {
                    throw IOException("$name is too small to be a valid tinypar model")
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun copyStream(input: InputStream, outFile: File) {
        BufferedOutputStream(FileOutputStream(outFile), IO_BUF).use { os ->
            val buf = ByteArray(IO_BUF)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                os.write(buf, 0, n)
            }
            os.flush()
        }
    }

    @Throws(IOException::class)
    private fun replaceFile(src: File, dst: File) {
        deleteQuietly(dst)
        if (src.renameTo(dst)) return
        BufferedInputStream(FileInputStream(src), IO_BUF).use { copyStream(it, dst) }
        deleteQuietly(src)
    }

    @Throws(IOException::class)
    private fun copyAsset(context: Context, name: String) {
        val out = File(dir(context), name)
        val expected = context.assets.open("models/$name").use { it.available().toLong() }
        if (out.exists() && out.length() > 0L && (expected <= 0L || out.length() == expected)) {
            return
        }
        val tmp = File(dir(context), "$name.part")
        context.assets.open("models/$name").use { copyStream(it, tmp) }
        replaceFile(tmp, out)
        Log.i(TAG, "installed bundled $name (${out.length()} bytes)")
    }

    private fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrEmpty()) return sanitize(name)
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to URI path segment.
        }
        return sanitize(uri.lastPathSegment ?: "model")
    }

    private fun sanitize(name: String): String {
        val slash = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\'))
        var base = if (slash >= 0) name.substring(slash + 1) else name
        val colon = base.lastIndexOf(':')
        if (colon >= 0 && base.indexOf('.') < colon) {
            base = base.substring(colon + 1)
        }
        return base
    }

    private fun deleteQuietly(file: File?) {
        if (file != null && file.exists()) {
            file.delete()
        }
    }

    @Throws(IOException::class)
    private fun readLeUnsignedShort(input: DataInputStream): Int {
        val b0 = input.readUnsignedByte()
        val b1 = input.readUnsignedByte()
        return b0 or (b1 shl 8)
    }

    @Throws(IOException::class)
    private fun readLeInt(input: DataInputStream): Int {
        val b0 = input.readUnsignedByte()
        val b1 = input.readUnsignedByte()
        val b2 = input.readUnsignedByte()
        val b3 = input.readUnsignedByte()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    @Throws(IOException::class)
    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) throw EOFException()
                remaining--
            }
        }
    }
}
