// BromDownloads.kt — finished-file delivery to public Downloads (SPEC 5.13).
//
// Rule: every finished file the user needs to find lands in
// Download/MotoFlasher/<sub>/ so it shows in the Files app. Android/data is
// not accessible natively on Android, so the app-private external dir is
// never a delivery location for finished files.
//
// Primary path is a MediaStore Downloads insert (RELATIVE_PATH
// "Download/MotoFlasher/<sub>/"): it needs no extra permission on
// targetSdk 34, needs no root, and the file is visible in Files at once.
// Fallback, only if the MediaStore insert fails, is a copy through the
// app's existing root shell (Fastboot.runSu): the host is rooted anyway,
// and a finished file must never be silently dropped. The fallback logs
// loudly which path was used so the log always says where the file went.
//
// 2.0.29 (on-device EACCES, 2026-12-06): republishing a name that
// already exists in Downloads used to break two ways — MediaStore
// uniquified the new file ("name (1).img") so the size check read
// the OLD file ("wrote MORE than expected"), and the size check ran
// before MediaProvider finished flushing ("wrote fewer bytes").
// publishViaMediaStore now clears the old entry + raw file first,
// checks the copied byte count, and polls the size briefly. The
// root-cp fallback now chowns the result to the app uid (664, dir
// 775) so a root-copied file is never left unreadable to the app.
package com.cronch.motoflasher.brom

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import com.cronch.motoflasher.Fastboot
import java.io.File

object BromDownloads {

    // Public path the user sees in the Files app for a published file.
    fun publicPath(subDir: String, displayName: String): File =
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MotoFlasher/$subDir/$displayName",
        )

    // Publish srcFile to Download/MotoFlasher/<subDir>/<displayName>.
    // Returns the public File on success, or null on failure (the failure
    // is logged loudly by the caller-visible onLog, never swallowed).
    fun publish(
        ctx: Context,
        srcFile: File,
        subDir: String,
        displayName: String,
        onLog: (String) -> Unit,
    ): File? {
        if (!srcFile.exists() || srcFile.length() == 0L) {
            onLog("DOWNLOADS FAILED: source missing or empty: ${srcFile.absolutePath}")
            return null
        }
        val cleanSub = subDir.trim('/').replace("..", "")
        val dest = publicPath(cleanSub, displayName)
        val viaStore = publishViaMediaStore(ctx, srcFile, cleanSub, displayName, dest, onLog)
        if (viaStore != null) return viaStore
        onLog("DOWNLOADS: MediaStore insert failed for $displayName — falling back to root cp")
        return publishViaRoot(srcFile, dest, onLog)
    }

    private fun publishViaMediaStore(
        ctx: Context,
        srcFile: File,
        subDir: String,
        displayName: String,
        dest: File,
        onLog: (String) -> Unit,
    ): File? {
        return try {
            // 2.0.29: republishing over an existing name must replace
            // it, not sit next to it. Clear the old MediaStore entry
            // and any raw file at dest first — otherwise MediaStore
            // uniquifies the new file ("name (1).img") and dest still
            // points at the old bytes, which is how the size check
            // saw "MORE than expected" on-device.
            clearDest(ctx, subDir, displayName, dest, onLog)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/MotoFlasher/$subDir/")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            }
            val uri = ctx.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values,
            ) ?: run {
                onLog("DOWNLOADS FAILED: MediaStore insert returned null for $displayName")
                return null
            }
            var copied = -1L
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { input -> copied = input.copyTo(out) }
                out.flush()
            } ?: run {
                onLog("DOWNLOADS FAILED: MediaStore output stream null for $displayName")
                ctx.contentResolver.delete(uri, null, null)
                return null
            }
            if (copied != srcFile.length()) {
                onLog(
                    "DOWNLOADS FAILED: MediaStore copy moved $copied of " +
                        "${srcFile.length()} bytes for $displayName",
                )
                ctx.contentResolver.delete(uri, null, null)
                return null
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                ctx.contentResolver.update(uri, done, null, null)
            }
            // 2.0.29: MediaProvider writes through a pipe, so the
            // file size can lag a beat behind the stream close.
            // Poll briefly before calling it a short write
            // (on-device: 3,338,960 of 3,477,904 bytes at check time).
            var waitedMs = 0
            while (dest.length() != srcFile.length() && waitedMs < 2000) {
                Thread.sleep(50)
                waitedMs += 50
            }
            if (!dest.exists() || dest.length() != srcFile.length()) {
                onLog(
                    "DOWNLOADS FAILED: MediaStore wrote ${dest.length()} bytes, " +
                        "expected ${srcFile.length()} for $displayName",
                )
                // Drop the bad entry so no corrupt partial file is
                // left in Downloads next to the root-cp copy.
                ctx.contentResolver.delete(uri, null, null)
                return null
            }
            onLog("Download: ${dest.absolutePath} (${dest.length()} bytes)")
            dest
        } catch (e: Exception) {
            onLog("DOWNLOADS FAILED: MediaStore publish of $displayName failed: ${e.message}")
            null
        }
    }

    // Remove whatever already sits at the publish target: MediaStore
    // entries with the same name + relative path, plus a raw file
    // left by an earlier root-cp publish (never registered in
    // MediaStore, so the entry delete alone would miss it).
    private fun clearDest(
        ctx: Context,
        subDir: String,
        displayName: String,
        dest: File,
        onLog: (String) -> Unit,
    ) {
        try {
            val rel = "Download/MotoFlasher/$subDir/"
            ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
                arrayOf(displayName, rel),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val entry = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0),
                    )
                    ctx.contentResolver.delete(entry, null, null)
                }
            }
        } catch (e: Exception) {
            onLog("DOWNLOADS: could not clear old $displayName entry: ${e.message}")
        }
        if (dest.exists() && !dest.delete() && dest.exists()) {
            // Root-owned leftover from an earlier root-cp publish —
            // the app cannot delete it, root can.
            Fastboot.runSu("rm -f '${shellQuote(dest.absolutePath)}'", {})
        }
    }

    private fun publishViaRoot(srcFile: File, dest: File, onLog: (String) -> Unit): File? {
        return try {
            val dir = dest.parentFile ?: return null
            val mkdir = Fastboot.runSu("mkdir -p '${shellQuote(dir.absolutePath)}'", {})
            if (!mkdir.ok) {
                onLog("DOWNLOADS FAILED: root mkdir failed for ${dir.absolutePath}: ${mkdir.output}")
                return null
            }
            val cp = Fastboot.runSu(
                "cp '${shellQuote(srcFile.absolutePath)}' '${shellQuote(dest.absolutePath)}'",
                {},
            )
            if (!cp.ok || !dest.exists() || dest.length() != srcFile.length()) {
                onLog(
                    "DOWNLOADS FAILED: root cp failed for ${srcFile.name} " +
                        "(exit ${cp.exitCode}): ${cp.output.trim()}",
                )
                return null
            }
            // 2.0.29: a root-copied file is root-owned with the
            // source's private mode — the app cannot read it back
            // (EACCES on the Val flash buttons, on-device
            // 2026-12-06). Hand it to the app: chown to the app
            // uid, 664 on the file, 775 on the dir. Tried on both
            // the emulated path and the /data/media backing path —
            // FUSE does not always pass chown through.
            val uid = Process.myUid()
            val mediaDest = dest.absolutePath.replaceFirst("/storage/emulated/0/", "/data/media/0/")
            val mediaDir = dir.absolutePath.replaceFirst("/storage/emulated/0/", "/data/media/0/")
            Fastboot.runSu(
                "chown $uid:$uid '${shellQuote(dest.absolutePath)}' 2>/dev/null; " +
                    "chmod 664 '${shellQuote(dest.absolutePath)}' 2>/dev/null; " +
                    "chown $uid:$uid '${shellQuote(mediaDest)}' 2>/dev/null; " +
                    "chmod 664 '${shellQuote(mediaDest)}' 2>/dev/null; " +
                    "chown $uid:$uid '${shellQuote(dir.absolutePath)}' 2>/dev/null; " +
                    "chmod 775 '${shellQuote(dir.absolutePath)}' 2>/dev/null; " +
                    "chown $uid:$uid '${shellQuote(mediaDir)}' 2>/dev/null; " +
                    "chmod 775 '${shellQuote(mediaDir)}' 2>/dev/null; true",
                {},
            )
            val readable = try {
                dest.inputStream().use { true }
            } catch (e: Exception) {
                false
            }
            if (readable) {
                onLog("Download (via root cp): ${dest.absolutePath} (${dest.length()} bytes)")
            } else {
                onLog(
                    "DOWNLOADS WARNING: root-copied ${dest.absolutePath} is not readable " +
                        "by the app even after chown/chmod — the private copy at " +
                        "${srcFile.absolutePath} is the one to use",
                )
            }
            dest
        } catch (e: Exception) {
            onLog("DOWNLOADS FAILED: root cp publish of ${srcFile.name} failed: ${e.message}")
            null
        }
    }

    private fun shellQuote(s: String): String = s.replace("'", "'\\''")
}
