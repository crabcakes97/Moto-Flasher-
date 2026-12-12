// Penumbra.kt — Antumbra CLI driver (route (a) from the Penumbra
// evaluation: bundle the static aarch64 release binary, drive its CLI).
//
// The binary is Penumbra/Antumbra v2.0.0 (commit f721520), AGPL-3.0,
// shipped UNMODIFIED as assets/antumbra. It is statically linked
// (no INTERP, no dynamic section), so it needs no Bionic/glibc — it
// just needs root (usbfs via /dev/bus/usb, same as the fastboot /
// rootusb helpers) and a fixed working directory.
//
// Rules, from the evaluation (~/workspace/penumbra-eval/EVAL.md §2.3):
//  - run as root via `su -c`, fixed cwd = filesDir/penumbra (the
//    .antumbra_state file lives in the cwd; the binary caches
//    soc_id/meid/hw_code/hw_subcode/target_config there across
//    invocations, which is how multi-step flows stay connected).
//  - set HOME explicitly for the su invocation (dirs::config_dir
//    resolves against HOME; without it the config lands in root's home).
//  - backend -b usb (the nusb/usbfs backend the release was built with).
//  - pass --vid 0x0E8D. PID is deliberately NOT pinned: the phone
//    re-enumerates between preloader (0x2000) and BROM (0x0003) every
//    ~2.5 s, so a pinned PID misses the other mode; VID-only grabs
//    whichever MTK device is present (there is normally one on the
//    OTG bus). The connect loop retries, same as 1.1.x.
//  - every invocation does a full connect (handshake → send_auth →
//    DA upload) inside the binary; the app treats each CLI run as one
//    operation and parses stdout/stderr + exit code for the result.
//  - Antumbra has NO flash timeout, so the app kills a hung child
//    itself (1.1.21-style): no output for `inactivityTimeoutMs`, or
//    total runtime past `timeoutMs`, destroys the process forcibly
//    and reports it as a failure, never a silent hang.
//  - DA hw_subcode must equal 0x8A00 at runtime (the DA entry match
//    in Penumbra's get_da_entry). The driver logs the hw_subcode
//    whenever the binary reports it; it does NOT block on it —
//    Antumbra itself errors NoCompatibleDa if it mismatches, and
//    that error is surfaced verbatim.
//  - The driver takes ANY DA/auth file, no checks of any kind.
package com.cronch.motoflasher.brom

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Penumbra {
    const val VERSION = "2.0.0"
    const val COMMIT = "f721520"
    // 2.0.21: rebuilt Antumbra (write-offset fix + 300 s write
    // timeout + RUST_LOG/debug-to-stdout logger). Old pin c0257dd7…
    // (6,213,928 B) backed up at penumbra-eval/antumbra-2.0.0-writeoffsetfix.
    // 2.0.28: engine patched again (write-flash sends the partition
    // name straight to the DA). 2.0.30: these pins caught up to that
    // binary — 2.0.28/2.0.29 shipped the new engine with the OLD pins
    // (47914bd0…, 7,286,848 B), so install failed on-device.
    const val EXPECTED_SHA256 = "67927b8f9309239cbbb30055de4c391400dd41feaad980cff7cd825097c7401a"
    const val EXPECTED_SIZE: Long = 7286888L
    /**
     * 2.0.21: full-detail logging (Settings "Verbose log", default ON).
     * ON: every Antumbra run gets `-v` + `RUST_LOG=debug`, so the log
     * shows info + debug lines (the binary prints debug to stdout as
     * well as its antumbra.log file). OFF: no -v, no RUST_LOG — info
     * lines only. Set from MainActivity prefs at startup.
     */
    @Volatile
    var verboseLog: Boolean = true

    const val VID_MTK: Int = 0x0E8D
    const val PRELOADER_PID: Int = 0x2000
    const val BROM_PID: Int = 0x0003
    const val DA_HW_SUBCODE_EXPECTED: Int = 0x8A00
    const val MT6835_HW_CODE: Int = 0x1209

    data class Result(
        val exitCode: Int,
        val output: String,
        // 2.0.26: per-run detail for the log + blankflash summary.
        val durationMs: Long = 0L,
        val lastMessage: String = "",
        val timedOut: Boolean = false,
        val deviceDead: Boolean = false,
        val securityDenied: Boolean = false,
    ) {
        val ok: Boolean get() = exitCode == 0
    }

    data class StorageInfo(
        val storageType: String,
        val totalSize: Long,
        val blockSize: Long,
        val userSize: Long,
        val boot1Size: Long,
        val partitionCount: Int,
    )

    private fun workDir(ctx: Context): File = File(ctx.filesDir, "penumbra").apply { mkdirs() }
    fun binFile(ctx: Context): File = File(workDir(ctx), "antumbra")
    fun stateFile(ctx: Context): File = File(workDir(ctx), ".antumbra_state")

    /** Extract assets/antumbra and verify size + SHA-256. Returns error or null. */
    fun install(ctx: Context): String? {
        return try {
            val bin = binFile(ctx)
            var fresh = false
            if (!bin.exists() || bin.length() != EXPECTED_SIZE || sha256(bin) != EXPECTED_SHA256) {
                ctx.assets.open("antumbra").use { input ->
                    bin.outputStream().use { output -> input.copyTo(output) }
                }
                bin.setExecutable(true, false)
                fresh = true
            }
            val sha = sha256(bin)
            if (bin.length() != EXPECTED_SIZE) {
                return "antumbra install failed: size ${bin.length()} (expected $EXPECTED_SIZE), SHA-256 $sha (expected $EXPECTED_SHA256)"
            }
            if (sha != EXPECTED_SHA256) {
                return "antumbra install failed: SHA-256 $sha (expected $EXPECTED_SHA256), size ${bin.length()} (expected $EXPECTED_SIZE) — the bundled binary is NOT the pinned fixed build, refusing to run it"
            }
            if (fresh) {
                // Stale persisted state from an older binary would lie
                // about the device; a fresh install starts clean.
                try { stateFile(ctx).delete() } catch (_: Exception) {}
            }
            null
        } catch (e: Exception) {
            "antumbra install failed: ${e.message}"
        }
    }

    fun isInstalled(ctx: Context): Boolean {
        val bin = binFile(ctx)
        return bin.exists() && bin.canExecute() && bin.length() == EXPECTED_SIZE
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            var n: Int
            while (input.read(buf).also { n = it } > 0) digest.update(buf, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * Run one Antumbra CLI invocation as root, from the fixed work dir,
     * with HOME set to it. [cmdArgs] are the CLI arguments AFTER the
     * connection flags (subcommand + its args). da/auth are the picked
     * files (null = no -d/-a flags, e.g. --version). Lines are streamed
     * to onLine as they arrive. A run with no output for
     * [inactivityTimeoutMs], or past [timeoutMs] total, is killed and
     * reported as exit -1 — Antumbra has no timeout of its own.
     */
    fun run(
        ctx: Context,
        cmdArgs: List<String>,
        da: File? = null,
        auth: File? = null,
        onLine: (String) -> Unit,
        timeoutMs: Long = 300_000L,
        inactivityTimeoutMs: Long = 120_000L,
    ): Result {
        val bin = binFile(ctx)
        val dir = workDir(ctx)
        val head = mutableListOf<String>()
        head += "-b"; head += "usb"
        head += "--vid"; head += "0x%04X".format(VID_MTK)
        if (da != null) { head += "-d"; head += da.absolutePath }
        if (auth != null) { head += "-a"; head += auth.absolutePath }
        // 2.0.21: verbose log ON (default) = -v + RUST_LOG=debug, so
        // the log carries Antumbra's debug lines too, PC-style. The
        // env is part of the logged command line below.
        if (verboseLog) head += "-v"
        val all = head + cmdArgs
        val quoted = all.joinToString(" ") { shellQuote(it) }
        val rustLog = if (verboseLog) "RUST_LOG=debug " else ""
        val cmd = "cd ${shellQuote(dir.absolutePath)} && HOME=${shellQuote(dir.absolutePath)} $rustLog${shellQuote(bin.absolutePath)} $quoted"
        return runSuWithWatchdog(cmd, onLine, timeoutMs, inactivityTimeoutMs)
    }

    /** `antumbra --version` with no device flags: the first on-phone test. */
    fun version(ctx: Context, onLine: (String) -> Unit): Result {
        val bin = binFile(ctx)
        val dir = workDir(ctx)
        val cmd = "cd ${shellQuote(dir.absolutePath)} && HOME=${shellQuote(dir.absolutePath)} ${shellQuote(bin.absolutePath)} --version"
        return runSuWithWatchdog(cmd, onLine, 30_000L, 10_000L)
    }

    // 2.0.26: a run is "dead session" when Antumbra's GetHwInfo
    // keeps failing — the DA stopped answering (seen after a
    // security deny wedges the phone side). Antumbra retries
    // GetHwInfo 3 times per cycle, then starts a second cycle and
    // only then gives up on a write with a timeout, burning ~25 s
    // per doomed run. One full failed cycle (3 failures) is
    // enough: stop the run there and say so plainly.
    private const val GETHWINFO_FAIL_LIMIT = 3

    // The last line that says something about the device or the DA
    // (not chunk traffic). Used for the end-of-run log line.
    private fun isDeviceMessage(line: String): Boolean {
        if (line.isBlank()) return false
        if (line.contains("[TX]") || line.contains("[RX]")) return false
        return line.contains("Antumbra") ||
            line.contains("Error") ||
            line.contains("deny", ignoreCase = true) ||
            line.contains("Unsupported command") ||
            line.contains("Timeout") ||
            line.contains("FAILED")
    }

    private fun runSuWithWatchdog(
        cmd: String,
        onLine: (String) -> Unit,
        timeoutMs: Long,
        inactivityTimeoutMs: Long,
    ): Result {
        // Verbose: show the exact command before it runs, so the log
        // tells you what was attempted, not just what it printed.
        onLine("\$ $cmd")
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        onLine("start ${timeFmt.format(Date())}")
        val out = StringBuilder()
        var lastMessage = ""
        return try {
            val proc = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val started = System.currentTimeMillis()
            val lastOutput = java.util.concurrent.atomic.AtomicLong(started)
            val killed = java.util.concurrent.atomic.AtomicBoolean(false)
            val deviceDead = java.util.concurrent.atomic.AtomicBoolean(false)
            var getHwInfoFails = 0
            val watchdog = Thread {
                while (true) {
                    try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                    val now = System.currentTimeMillis()
                    if (now - started > timeoutMs || now - lastOutput.get() > inactivityTimeoutMs) {
                        killed.set(true)
                        try { proc.destroyForcibly() } catch (_: Exception) {}
                        return@Thread
                    }
                    try {
                        if (proc.waitFor(1, java.util.concurrent.TimeUnit.MILLISECONDS)) return@Thread
                    } catch (_: Exception) { return@Thread }
                }
            }.apply { isDaemon = true; start() }
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        lastOutput.set(System.currentTimeMillis())
                        out.append(line).append('\n')
                        onLine(line!!)
                        if (isDeviceMessage(line!!)) lastMessage = line!!.trim()
                        // Dead-session pattern: GetHwInfo failing
                        // over and over means the DA is not
                        // answering. Stop now instead of burning
                        // the rest of Antumbra's retries and its
                        // write timeout. This only fires during the
                        // info phase, before any write starts.
                        if (line!!.contains("GetHwInfo attempt") && line!!.contains("failed")) {
                            getHwInfoFails++
                            if (getHwInfoFails >= GETHWINFO_FAIL_LIMIT) {
                                deviceDead.set(true)
                                try { proc.destroyForcibly() } catch (_: Exception) {}
                                break
                            }
                        }
                        if (killed.get()) break
                    }
                }
            } catch (_: Exception) {
                // Stream closed by the watchdog kill; fall through.
            } finally {
                watchdog.interrupt()
            }
            val code = try { proc.waitFor() } catch (_: Exception) { -1 }
            val elapsed = System.currentTimeMillis() - started
            val output = out.toString()
            val securityDenied = output.contains("Security deny", ignoreCase = true)
            val timedOut = killed.get() || output.contains("Error: Timeout")
            onLine("end ${timeFmt.format(Date())} — took ${elapsed}ms, exit=$code")
            if (lastMessage.isNotEmpty()) onLine("last device message: $lastMessage")
            if (deviceDead.get()) {
                val hint = "The device stopped answering (GetHwInfo failed $getHwInfoFails times). The phone side is wedged. Force reboot the target phone (hold power until it restarts), then reconnect and run again."
                out.append(hint).append('\n')
                onLine(hint)
                Result(-1, out.toString(), elapsed, lastMessage, timedOut = false, deviceDead = true, securityDenied = securityDenied)
            } else if (killed.get()) {
                val hint = "Antumbra stopped: no output for ${inactivityTimeoutMs / 1000}s, or total over ${timeoutMs / 1000}s. The binary has no flash timeout of its own, so the app stops hung runs. The phone may have re-enumerated mid-run. Tap the button again."
                out.append(hint).append('\n')
                onLine(hint)
                Result(-1, out.toString(), elapsed, lastMessage, timedOut = true, deviceDead = false, securityDenied = securityDenied)
            } else {
                Result(code, output, elapsed, lastMessage, timedOut = timedOut, deviceDead = false, securityDenied = securityDenied)
            }
        } catch (e: Exception) {
            out.append("ERROR: ${e.message}\n")
            onLine("ERROR: ${e.message}")
            Result(-1, out.toString(), 0L, lastMessage)
        }
    }

    /** List MTK USB devices (VID 0E8D) via root shell + sysfs. No DA needed. */
    fun detectMtk(ctx: Context, onLine: (String) -> Unit): List<Pair<Int, Int>> {
        val found = mutableListOf<Pair<Int, Int>>()
        val cmd = "for d in /sys/bus/usb/devices/*/idVendor; do v=\$(cat \"\$d\" 2>/dev/null); p=\$(cat \"\${d%/*}/idProduct\" 2>/dev/null); echo \"\$v \$p\"; done"
        val r = com.cronch.motoflasher.Fastboot.runSu(cmd, onLine)
        for (line in r.output.lines()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 2) {
                try {
                    val vid = parts[0].toInt(16)
                    val pid = parts[1].toInt(16)
                    if (vid == VID_MTK) found += vid to pid
                } catch (_: Exception) {
                }
            }
        }
        return found
    }

    /** Parse `antumbra pgpt` output (info! lines) into a partition list. */
    fun parsePgpt(output: String): List<GptPartition> {
        val re = Regex("""Name:\s*(\S+)\s+Addr:\s*0x([0-9A-Fa-f]+)\s+Size:\s*0x([0-9A-Fa-f]+)""")
        val out = mutableListOf<GptPartition>()
        for (m in re.findAll(output)) {
            val name = m.groupValues[1]
            val addr = m.groupValues[2].toLongOrNull(16) ?: continue
            val size = m.groupValues[3].toLongOrNull(16) ?: continue
            out += GptPartition(name = name, startByte = addr, sizeBytes = size, guid = "")
        }
        return out
    }

    /** Parse `antumbra storage-info` output. Null when it does not parse. */
    fun parseStorageInfo(output: String): StorageInfo? {
        fun hex(label: String): Long? {
            val m = Regex("""$label:\s*0x([0-9A-Fa-f]+)""").find(output) ?: return null
            return m.groupValues[1].toLongOrNull(16)
        }
        val type = Regex("""Storage Type:\s*(\S+)""").find(output)?.groupValues?.getOrNull(1) ?: return null
        val total = hex("Total Size") ?: return null
        val block = hex("Block Size") ?: 512L
        val user = hex("User size") ?: total
        val boot1 = hex("Boot 1 size") ?: 0L
        val count = Regex("""Number of Partitions:\s*(\d+)""").find(output)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        return StorageInfo(
            storageType = type,
            totalSize = total,
            blockSize = block,
            userSize = user,
            boot1Size = boot1,
            partitionCount = count,
        )
    }

    /** Quick root check: `su -c id` should report uid=0 (fresh, never cached). */
    fun hasRootFresh(onLine: (String) -> Unit): Boolean {
        val r = com.cronch.motoflasher.Fastboot.runSu("id", onLine)
        val ok = r.exitCode == 0 && r.output.contains("uid=0")
        if (!ok) onLine("hasRoot: su exit=${r.exitCode} output='${r.output.trim()}'")
        return ok
    }
}
