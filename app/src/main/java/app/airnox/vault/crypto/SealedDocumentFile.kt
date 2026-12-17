package app.airnox.vault.crypto

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The file half of a sealed document: atomic writes, reads, and moving a corrupt file aside. When a file counts
 * as corrupt is each repository's own rule. */
internal class SealedDocumentFile(private val label: String) {

    /** Writes [bytes] to [target] atomically: a temp file, fsynced, then renamed over. Without the fsync a power
     * loss could bring back an older replay floor. */
    fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        setOwnerOnly(tmp)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("$label: could not persist ${target.name}")
        }
        setOwnerOnly(target)
        fsyncDir(target.parentFile) // persist the directory entry (the rename itself) too
    }

    /** Rename [f] out of the way as `<name>.corrupt-<yyyyMMddTHHmmssZ>` (UTC), matching the desktop's archive
     * naming, with a numeric suffix on a same-second collision so a second corruption never silently overwrites
     * the first. */
    fun archiveCorrupt(f: File): Boolean {
        if (!f.isFile) return false
        val stamp = STAMP.format(Instant.now())
        var target = File(f.parentFile, "${f.name}.corrupt-$stamp")
        var n = 1
        while (target.exists()) target = File(f.parentFile, "${f.name}.corrupt-$stamp-${n++}")
        return f.renameTo(target)
    }

    /** Delete [name] in [dir] together with every trace of it: the `.corrupt-*` archives (each an OLD sealed
     * document) and any `.tmp` left by an interrupted write. "Forget this" that leaves recoverable residue behind
     * is the one outcome a wipe must not quietly produce. */
    fun sweepResidue(dir: File, name: String): Boolean {
        val f = File(dir, name)
        val ok = !f.exists() || f.delete()
        val leftovers = sweepLeftovers(dir, name)
        return leftovers && ok && !f.exists()
    }

    /** Delete the traces of [name] in [dir] and leave [name] itself: its `.corrupt-*` archives and any `.tmp` left
     * by an interrupted write. */
    fun sweepLeftovers(dir: File, name: String): Boolean {
        var ok = true
        val residue = dir.listFiles { s -> s.name == "$name.tmp" || s.name.startsWith("$name.corrupt-") }
        residue?.forEach { if (it.exists() && !it.delete()) ok = false }
        fsyncDir(dir) // persist the unlink(s), so a crash cannot resurrect what was forgotten
        return ok
    }

    /** Best-effort fsync of a directory, so a rename or an unlink survives a power loss. */
    private fun fsyncDir(dir: File?) {
        if (dir == null) return
        try {
            val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        } catch (e: Exception) {
            // see above — non-fatal by contract
        }
    }

    /** filesDir is already UID-isolated; set owner-only explicitly to mirror the desktop's 0600 intent. */
    private fun setOwnerOnly(f: File) {
        f.setReadable(false, /* ownerOnly = */ false)
        f.setReadable(true, /* ownerOnly = */ true)
        f.setWritable(false, /* ownerOnly = */ false)
        f.setWritable(true, /* ownerOnly = */ true)
        f.setExecutable(false, /* ownerOnly = */ false)
    }

    private companion object {
        val STAMP: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    }
}

/** Whether [dir] holds a file whose name [matches]: how a storage answers "a document is sealed under this key" for
 * its envelope. Only a proven absence of [dir] answers false: a listing that fails, or a status check that cannot
 * tell (an I/O error, a denied lookup), answers true, so a fault never reads as "none sealed". */
internal fun holdsDocument(dir: File, matches: (String) -> Boolean): Boolean {
    val names = dir.list() ?: return !Files.notExists(dir.toPath())
    return names.any(matches)
}
