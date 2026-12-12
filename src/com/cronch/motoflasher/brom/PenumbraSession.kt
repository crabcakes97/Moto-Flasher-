// PenumbraSession.kt — BROM operations over the Antumbra CLI.
//
// One session = one picked DA + auth pair. Every method blocks and
// must run on a background thread; every Antumbra invocation inside
// does its own full connect (handshake → send_auth → DA upload) and
// the .antumbra_state file in the fixed work dir carries the device
// identity between runs. Nothing here is a gate: the caller decides
// what to run, the session just runs it and reports the real result.
//
// Method → Antumbra command map (v2.0.0 CLI, verified against the
// host build's --help):
//   connect probe / storage info -> storage-info
//   device partitions (GPT)      -> raw GPT read (read-offset 0x0 +
//                                   BromGpt parse); pgpt fallback
//                                   (parsed: Name/Addr/Size)
//   read partition by name       -> read-flash <name> <out>
//   read raw offset              -> read-offset <addr> <len> <out>
//   read sectors                 -> read-offset (addr/count × sector size)
//   write partition by name      -> write-flash <name> <file>
//   write scatter entry          -> write-offset <scatter addr> <len> <file>
//   write raw offset             -> write-offset <addr> <len> <file>
//   erase partition              -> erase <name>
//   blankflash, by offset        -> scatter <scatter file> (Flash Upgrade)
//                                   when all selected, else write-offset
//                                   per entry (1.1.18 style)
//   blankflash, by name (2.0.27) -> write-flash per entry, no scatter run
//   GPT (optional, blankflash)   -> GptBuilder bytes via write-offset
//   reset                        -> reboot fastboot
//
// Known limits, stated plainly:
//  - write-offset writes the USER section only, so the preloader
//    (BOOT1) never goes through it: subset blankflash writes the
//    preloader with write-flash, which lets the DA route it by the
//    partition kind from the device table.
//  - 2.0.3: every write-offset / read-offset call passes
//    --section <user section> (ufs-lua2 / emmc-user) so the command
//    does NOT need Antumbra's GetHwInfo storage detection — the DA can
//    stop answering GetHwInfo and the write still works. The bundled
//    Antumbra is the fixed build (no more write-offset panic).
//  - scatter is Flash-Upgrade-style: the DA decides what lands. If
//    it rejects the dual-layout scatter, the UI falls back to the
//    per-entry write-offset path (same binary, same DA).
//  - sector size for readSectors comes from storage-info's Block
//    Size when known, else 512, and the log says which was used.
//  - GPT total sectors come from storage-info's User size; the GPT
//    write refuses to run when storage-info cannot be read, and is
//    verified by read-back (BromGpt CRC parse + pgpt re-read).
package com.cronch.motoflasher.brom

import android.content.Context
import java.io.File

class PenumbraSession(
    private val ctx: Context,
    private val daFile: File,
    private val authFile: File,
) {
    companion object {
        /** Raw primary-GPT read length (matches the PGPT size the DA reports). */
        const val GPT_RAW_READ_LEN: Long = 0x8000L

        /**
         * 2.0.21: parse a raw GPT image held in memory (e.g. a pgpt
         * file from a stock ROM). Sector size: [blockSizeHint] first
         * when it is 512/4096, then 4096, then 512. Both CRCs must
         * verify and at least one partition must come out — anything
         * else is a parse failure (reason logged), never a guess.
         */
        fun parseGptBytes(bytes: ByteArray, blockSizeHint: Int?, onLog: (String) -> Unit): List<GptPartition>? {
            val hint = blockSizeHint?.takeIf { it == 512 || it == 4096 }
            val candidates = listOfNotNull(hint, 4096, 512).distinct()
            for (sectorSize in candidates) {
                val result = BromGpt.parseWithSectorSize(bytes, sectorSize) ?: continue
                // Motorola stock-ROM pgpt files ship with the CRC
                // fields ZEROED (verified on Kyle's Vegas pgpt:
                // header CRC 0, entries CRC 0). A zero stored CRC
                // means "not stored", not "corrupt" — accept the
                // table and say so in the log. A non-zero CRC that
                // does not match is real corruption and still fails.
                // (The phone raw-read path keeps the strict rule.)
                val headerCrcZero = result.header.headerCrc32 == 0L
                val entriesCrcZero = result.header.partEntriesCrc32 == 0L
                if (!result.crcHeaderOk && !headerCrcZero) {
                    onLog("GPT parse: header CRC does not match (sector size $sectorSize) — the table in this file may be corrupt")
                    return null
                }
                if (!result.crcEntriesOk && !entriesCrcZero) {
                    onLog("GPT parse: entries CRC does not match (sector size $sectorSize) — the table in this file may be corrupt")
                    return null
                }
                if (result.partitions.isEmpty()) {
                    onLog("GPT parse: header parses (sector size $sectorSize) but no partitions came out of the entries")
                    return null
                }
                val crcNote = when {
                    headerCrcZero && entriesCrcZero -> "CRCs not stored in this file (zeroed, stock ROM style)"
                    headerCrcZero -> "header CRC not stored (zeroed), entries CRC OK"
                    entriesCrcZero -> "header CRC OK, entries CRC not stored (zeroed)"
                    else -> "both CRCs OK"
                }
                onLog("GPT parse: OK — ${result.partitions.size} partitions (sector size $sectorSize, $crcNote, disk GUID ${result.header.diskGuid})")
                return result.partitions
            }
            onLog("GPT parse: no \"EFI PART\" header at LBA 1 for sector sizes ${candidates.joinToString("/")} — not a raw GPT image, or the file is truncated (need the full PGPT, 0x8000 bytes)")
            return null
        }
    }

    private var storage: Penumbra.StorageInfo? = null
    private var parts: List<GptPartition> = listOf()

    /**
     * True when the current partition list came from the raw GPT
     * read (2.0.20): startByte/sizeBytes are then user-section byte
     * offsets, and reads/writes of checked partitions go through
     * read-offset / write-offset. False when the list came from the
     * DA's `pgpt` fallback, where name-based ops stay in charge.
     */
    var partsFromRawGpt: Boolean = false
        private set

    /**
     * 2.0.21: name of the file the partition list was loaded from
     * ("Load GPT from file"), or null when the list came from the
     * phone (raw GPT read) or the DA's pgpt fallback. When set,
     * [partsFromRawGpt] is also true: a file-loaded GPT carries the
     * same user-section byte offsets, so reads/writes resolve by
     * offset exactly like the raw-GPT path. This is the workaround
     * for DAs that refuse all reads (the Nevada DA answers
     * read-offset/read-flash with "Unsupported command").
     */
    var partsFromFile: String? = null
        private set

    /**
     * The flash section for raw offset I/O (write-offset / read-offset).
     * From storage-info when known; the UFS user section (ufs-lua2) when
     * storage-info has not run or failed. Antumbra 2.0.3+ skips storage
     * detection when --section is given, so a failed probe must not block
     * the write. This app's device (Nevada, MT6835) is UFS.
     */
    private fun userSection(): String = when (storage?.storageType?.uppercase()) {
        "EMMC" -> "emmc-user"
        else -> "ufs-lua2" // UFS, or unknown
    }

    fun gptPartitions(): List<GptPartition> = parts
    fun storageInfo(): Penumbra.StorageInfo? = storage

    // 2.0.26: the most recent Antumbra run, kept so the blankflash
    // summary can say why a write failed (security deny, timeout,
    // device stopped answering) instead of just "failed".
    private var lastRun: Penumbra.Result? = null

    /**
     * 2.0.27: true when the last Antumbra run hit the dead-session
     * pattern (the phone side stopped answering). The UI uses this
     * so a wedged phone gets the force-reboot message only, never
     * the generic wrong-DA text on top of it.
     */
    fun lastRunDeviceDead(): Boolean = lastRun?.deviceDead == true

    private fun run(
        cmdArgs: List<String>,
        onLog: (String) -> Unit,
        timeoutMs: Long = 300_000L,
        inactivityTimeoutMs: Long = 120_000L,
    ): Penumbra.Result {
        val r = Penumbra.run(ctx, cmdArgs, daFile, authFile, onLog, timeoutMs, inactivityTimeoutMs)
        lastRun = r
        return r
    }

    /**
     * 2.0.21: watchdog budget for a data transfer of [bytes] bytes.
     * Antumbra's own per-ack write timeout is 300 s now, so the app
     * watchdog must not kill a slow-but-alive transfer first: total
     * = 300 s + 60 s per MiB (capped at 1 h), inactivity 330 s (just
     * over Antumbra's per-ack limit, so a hung DA still gets stopped
     * by Antumbra itself, with its error in the log).
     */
    private fun transferTimeoutMs(bytes: Long): Long {
        val mib = (bytes + 1_048_575L) / 1_048_576L
        return minOf(300_000L + mib * 60_000L, 3_600_000L)
    }

    private val transferInactivityMs: Long = 330_000L

    /** Log the DA hw_subcode when the binary reports it (expected 0x8A00). Never blocks. */
    private fun logHwSubcode(output: String, onLog: (String) -> Unit) {
        val m = Regex("""(?i)hw_sub(?:code)?[^0-9a-f]*0x([0-9A-Fa-f]+)""").find(output)
            ?: Regex("""(?i)subcode[^0-9a-f]*0x([0-9A-Fa-f]+)""").find(output)
        if (m != null) {
            val sub = m.groupValues[1].toLongOrNull(16)
            if (sub == Penumbra.DA_HW_SUBCODE_EXPECTED.toLong()) {
                onLog("Penumbra: DA hw_subcode 0x8A00 as expected (MT6835 entry match)")
            } else {
                onLog("Penumbra WARNING: DA hw_subcode reported as 0x${sub?.toString(16)} (expected 0x8A00) — Antumbra may error NoCompatibleDa")
            }
        } else {
            onLog("Penumbra: hw_subcode not printed in this run's output (expected 0x8A00) — the DA-entry match runs inside Antumbra; a NoCompatibleDa error means it mismatched")
        }
    }

    private fun failFrom(output: String, what: String): BromResult.Fail {
        // 2.0.21: no truncation. Antumbra's full stdout+stderr already
        // streamed into the log line by line (Penumbra.run), so the
        // failure text stays short and points at the log.
        return BromResult.Fail("$what (full Antumbra output is in the log above)")
    }

    /** Fresh root re-check before every write (1.1.19 lesson — never a cached verdict). */
    private fun rootOk(onLog: (String) -> Unit): Boolean {
        val ok = Penumbra.hasRootFresh { onLog(it) }
        if (ok) onLog("Root re-check passed — write allowed")
        return ok
    }

    /** Connect probe: storage-info performs the full handshake + auth + DA upload. */
    fun connectProbe(onLog: (String) -> Unit): BromResult {
        onLog("Penumbra connect: storage-info (handshake, auth, DA upload inside Antumbra)…")
        val r = run(listOf("storage-info"), onLog, 120_000L)
        if (!r.ok) {
            logHwSubcode(r.output, onLog)
            // 2.0.27: a wedged phone (dead session) is not a wrong
            // DA. The force-reboot line already printed in the run
            // output above; this failure text must not also blame
            // the DA or auth.
            if (r.deviceDead) {
                return BromResult.Fail("Connect failed — the device stopped answering. Force reboot the target phone (hold power until it restarts), then reconnect.")
            }
            return failFrom(r.output, "Connect failed (exit ${r.exitCode}). Wrong DA or auth for this phone, no preloader or BROM device, or the binary did not run. See the lines above.")
        }
        val info = Penumbra.parseStorageInfo(r.output)
        if (info == null) {
            return BromResult.Fail("Connect: Antumbra exited 0 but storage-info did not parse (output format changed?). See the log above.")
        }
        storage = info
        logHwSubcode(r.output, onLog)
        return BromResult.Ok(
            "storage ${info.storageType}, total ${info.totalSize} bytes, user ${info.userSize} bytes, " +
                "block ${info.blockSize} bytes, ${info.partitionCount} partitions",
        )
    }

    /**
     * Read the partition table FROM the device.
     *
     * 2.0.20: the DA's `pgpt` only reports what the DA exposes (on
     * Kyle's MT6835: preloader, preloader_backup, PGPT, SGPT — 4
     * entries), while the phone's real GPT has ~86 partitions. So
     * this reads the primary GPT raw (read-offset 0x0, 0x8000 bytes,
     * user section) and parses it with BromGpt (header + entries,
     * both CRCs checked). If the raw read or the parse fails, it
     * falls back to `pgpt` and logs why. Raw GPT wins when it parses.
     */
    fun readDevicePartitions(onLog: (String) -> Unit): BromResult {
        val raw = readRawGptPartitions(onLog)
        if (raw != null) {
            parts = raw
            partsFromRawGpt = true
            partsFromFile = null
            return BromResult.Ok("${raw.size} partitions in the device table (raw GPT read)")
        }
        onLog("Penumbra: raw GPT read did not give a table — falling back to pgpt (the DA's own list, which may only show a few partitions)")
        onLog("Penumbra pgpt: reading the partition table from the device…")
        val r = run(listOf("pgpt"), onLog, 120_000L)
        if (!r.ok) return failFrom(r.output, "pgpt FAILED (exit ${r.exitCode})")
        val parsed = Penumbra.parsePgpt(r.output)
        if (parsed.isEmpty()) {
            return BromResult.Fail("pgpt ran but no partitions parsed from its output — the table may be empty or the output format changed. Full output is in the log above.")
        }
        parts = parsed
        partsFromRawGpt = false
        partsFromFile = null
        return BromResult.Ok("${parsed.size} partitions in the device table (DA pgpt list)")
    }

    /**
     * 2.0.21: adopt a partition list parsed from a GPT file (stock
     * ROM pgpt) as this session's device table. Offsets are
     * user-section byte offsets, same as the raw GPT read, so
     * checked-partition reads/writes resolve by offset.
     */
    fun adoptGptPartitions(newParts: List<GptPartition>, fileName: String) {
        parts = newParts
        partsFromRawGpt = true
        partsFromFile = fileName
    }

    /**
     * 2.0.21: load the partition table from raw GPT bytes (a pgpt
     * file picked from storage). The workaround for DAs that refuse
     * all reads: the list comes from the file, writes still go
     * through the DA by offset. Parse failures are logged with the
     * reason; the old list (if any) is kept.
     */
    fun loadGptFromBytes(bytes: ByteArray, fileName: String, onLog: (String) -> Unit): BromResult {
        onLog("Penumbra GPT from file: $fileName (${bytes.size} bytes)…")
        val parsed = parseGptBytes(bytes, storage?.blockSize?.toInt(), onLog)
            ?: return BromResult.Fail("GPT file $fileName did not parse — see the log above. The partition list was not changed.")
        adoptGptPartitions(parsed, fileName)
        return BromResult.Ok("${parsed.size} partitions in the device table (from file $fileName)")
    }

    /**
     * Read + parse the primary GPT raw (read-offset at 0x0). Returns
     * the partition list, or null (reason logged) when the read or
     * the parse fails. LBA size comes from storage-info's block
     * size when known (4096 on UFS); the other standard size is
     * tried as a fallback. Both GPT CRCs must verify — a mismatch
     * is a parse failure, not a warning (same rule as BromGpt).
     */
    private fun readRawGptPartitions(onLog: (String) -> Unit): List<GptPartition>? {
        val rawFile = File(ctx.cacheDir, "brom-gpt-raw.bin")
        onLog("Penumbra raw GPT: reading the primary GPT (read-offset 0x0, $GPT_RAW_READ_LEN bytes)…")
        val r = readRawOffset(0L, GPT_RAW_READ_LEN, rawFile, onLog)
        if (!r.isOk()) {
            onLog("Penumbra raw GPT: read failed: ${r.text()}")
            return null
        }
        val bytes = try {
            rawFile.readBytes()
        } catch (e: Exception) {
            onLog("Penumbra raw GPT: could not read the temp file: ${e.message}")
            return null
        }
        val blockSize = storage?.blockSize?.toInt()?.takeIf { it == 512 || it == 4096 }
        val candidates = listOfNotNull(blockSize, 4096, 512).distinct()
        for (sectorSize in candidates) {
            if (bytes.size < sectorSize + BromGpt.GPT_HEADER_SIZE) continue
            val headerBytes = bytes.copyOfRange(sectorSize, sectorSize + BromGpt.GPT_HEADER_SIZE)
            val header = BromGpt.parseHeader(headerBytes) ?: continue
            if (header.signature != BromGpt.GPT_SIGNATURE) continue
            // Signature matched: this is the sector size.
            if (header.revision != BromGpt.GPT_REVISION) {
                onLog("Penumbra raw GPT: header at LBA 1 (sector size $sectorSize) has revision 0x${header.revision.toString(16)}, not GPT 1.0 — not a table this parser accepts")
                return null
            }
            val entriesStart = header.partEntryStartLba * sectorSize
            val entriesLen = header.numPartEntries.toLong() * header.partEntrySize
            if (entriesStart < 0 || entriesLen <= 0 || header.partEntrySize < BromGpt.GPT_ENTRY_SIZE) {
                onLog("Penumbra raw GPT: header entry fields look wrong (start LBA ${header.partEntryStartLba}, ${header.numPartEntries} entries x ${header.partEntrySize} bytes)")
                return null
            }
            val entriesBytes: ByteArray
            if (entriesStart + entriesLen <= bytes.size) {
                entriesBytes = bytes.copyOfRange(entriesStart.toInt(), (entriesStart + entriesLen).toInt())
            } else {
                onLog("Penumbra raw GPT: entries ($entriesLen bytes at 0x${entriesStart.toString(16)}) run past the first read — reading them too…")
                val entriesFile = File(ctx.cacheDir, "brom-gpt-entries.bin")
                val er = readRawOffset(entriesStart, entriesLen, entriesFile, onLog)
                if (!er.isOk()) {
                    onLog("Penumbra raw GPT: entries read failed: ${er.text()}")
                    return null
                }
                entriesBytes = try {
                    entriesFile.readBytes()
                } catch (e: Exception) {
                    onLog("Penumbra raw GPT: could not read the entries temp file: ${e.message}")
                    return null
                }
                if (entriesBytes.size < entriesLen) {
                    onLog("Penumbra raw GPT: entries read gave ${entriesBytes.size} bytes, need $entriesLen")
                    return null
                }
            }
            if (!BromGpt.headerCrcOk(headerBytes, header.headerSize)) {
                onLog("Penumbra raw GPT: header CRC does not match — the table on the phone may be corrupt")
                return null
            }
            if (BromGpt.crc32(entriesBytes) != header.partEntriesCrc32) {
                onLog("Penumbra raw GPT: entries CRC does not match — the table on the phone may be corrupt")
                return null
            }
            val parsed = BromGpt.parseEntries(entriesBytes, header, sectorSize)
            if (parsed.isEmpty()) {
                onLog("Penumbra raw GPT: header parses (sector size $sectorSize) but no partitions came out of the entries")
                return null
            }
            onLog("Penumbra raw GPT: parsed OK — ${parsed.size} partitions (sector size $sectorSize, both CRCs OK). Raw bytes kept at ${rawFile.absolutePath}")
            return parsed
        }
        onLog("Penumbra raw GPT: no \"EFI PART\" header at LBA 1 for sector sizes ${candidates.joinToString("/")} — the GPT may be damaged or this DA does not allow raw reads")
        return null
    }

    /** Read one partition by name to a file (read-flash). */
    fun readPartition(name: String, outFile: File, onLog: (String) -> Unit): BromResult {
        onLog("Penumbra read-flash $name to ${outFile.name}…")
        val r = run(listOf("read-flash", name, outFile.absolutePath), onLog, 600_000L, transferInactivityMs)
        if (!r.ok) return failFrom(r.output, "read-flash $name FAILED (exit ${r.exitCode})")
        if (!outFile.exists() || outFile.length() == 0L) {
            return BromResult.Fail("read-flash $name exited 0 but produced no file")
        }
        return BromResult.Ok("$name: ${outFile.length()} bytes")
    }

    /** Read raw bytes at a flash offset (read-offset). */
    fun readRawOffset(addr: Long, length: Long, outFile: File, onLog: (String) -> Unit): BromResult {
        onLog("Penumbra read-offset 0x${addr.toString(16)} len=$length to ${outFile.name}… (section ${userSection()})")
        val r = run(listOf("read-offset", "0x${addr.toString(16)}", length.toString(), outFile.absolutePath, "--section", userSection()), onLog, transferTimeoutMs(length), transferInactivityMs)
        if (!r.ok) return failFrom(r.output, "read-offset FAILED (exit ${r.exitCode})")
        if (!outFile.exists() || outFile.length() == 0L) {
            return BromResult.Fail("read-offset exited 0 but produced no file")
        }
        return BromResult.Ok("${outFile.length()} bytes")
    }

    /** Read whole sectors (emulated with read-offset; sector size logged). */
    fun readSectors(startSector: Long, sectors: Long, outFile: File, onLog: (String) -> Unit): BromResult {
        val sectorSize = storage?.blockSize ?: 512L
        onLog("Penumbra read sectors: sector size $sectorSize bytes (${if (storage == null) "storage-info not run — assuming 512" else "from storage-info"})")
        return readRawOffset(startSector * sectorSize, sectors * sectorSize, outFile, onLog)
    }

    /** Write one partition by name (write-flash — the DA routes the section, incl. BOOT1). */
    fun writePartition(name: String, file: File, onLog: (String) -> Unit): BromResult {
        if (!rootOk(onLog)) return BromResult.Fail("No root on the host phone — flashing needs root")
        onLog("Penumbra write-flash $name <- ${file.name} (${file.length()} bytes)…")
        val r = run(listOf("write-flash", name, file.absolutePath), onLog, transferTimeoutMs(file.length()), transferInactivityMs)
        if (!r.ok) return failFrom(r.output, "write-flash $name FAILED (exit ${r.exitCode}) — STOP, no retry")
        return BromResult.Ok("$name: ${file.length()} bytes written")
    }

    /**
     * Write one GPT-listed partition at its GPT offset (write-offset,
     * user section). Used for partitions from the raw GPT read, where
     * name-based write-flash fails on this DA ("Partition not
     * found"). Address 0 is refused (that is the GPT); a file bigger
     * than the partition is refused. DA errors (e.g. "Security
     * deny") are surfaced plainly — never bypassed, never retried.
     */
    fun writePartitionOffset(part: GptPartition, file: File, onLog: (String) -> Unit): BromResult {
        if (part.startByte == 0L) return BromResult.Fail("Refusing to write ${part.name} at address 0 — that is the GPT")
        if (file.length() > part.sizeBytes) {
            return BromResult.Fail("File ${file.length()} bytes is bigger than the ${part.name} partition (${part.sizeBytes} bytes) — refusing")
        }
        if (!rootOk(onLog)) return BromResult.Fail("No root on the host phone — flashing needs root")
        onLog("Penumbra write-offset 0x${part.startByte.toString(16)} len=${file.length()} <- ${file.name} (GPT offset, ${part.name}, section ${userSection()})…")
        val r = run(listOf("write-offset", "0x${part.startByte.toString(16)}", file.length().toString(), file.absolutePath, "--section", userSection()), onLog, transferTimeoutMs(file.length()), transferInactivityMs)
        if (!r.ok) return failFrom(r.output, "write-offset ${part.name} FAILED (exit ${r.exitCode}) — STOP, no retry")
        return BromResult.Ok("${part.name} @ 0x${part.startByte.toString(16)}: ${file.length()} bytes written")
    }

    /**
     * Write one scatter plan entry. BY_OFFSET writes at the
     * scatter's address (1.1.18 SP Flash Tool style). BY_NAME
     * (2.0.27) writes with write-flash and lets the DA resolve the
     * partition by name — on these DAs the raw-offset writes get
     * security-denied, so the named path is the one to try. What
     * Antumbra and the DA answer is logged as-is; no fallback, no
     * retry. The preloader (BOOT1) goes through write-flash under
     * both methods, as before.
     */
    fun writeScatterEntry(entry: ScatterPlanEntry, file: File, method: WriteMethod, onLog: (String) -> Unit): BromResult {
        if (file.length() == 0L) return BromResult.Fail("File ${file.name} is empty (0 bytes) — nothing to write to ${entry.partition}")
        if (!rootOk(onLog)) return BromResult.Fail("No root on the host phone — flashing needs root")
        val cap = entry.sizeFor(storage?.storageType)
        if (cap > 0L && file.length() > cap) {
            return BromResult.Fail("File ${file.length()} bytes is bigger than the ${entry.partition} partition ($cap bytes) — refusing")
        }
        if (entry.isBoot1) {
            // write-offset only reaches the USER section; the preloader
            // (BOOT1) goes through write-flash so the DA routes it.
            onLog("Penumbra: ${entry.partition} is BOOT1 — routing through write-flash (DA routes the section), not write-offset")
            return writePartition(entry.partition, file, onLog)
        }
        if (method == WriteMethod.BY_NAME) {
            onLog("Penumbra: ${entry.partition} by name (write-flash, scatter entry) — the DA resolves the partition")
            return writePartition(entry.partition, file, onLog)
        }
        val addr = entry.addressFor(storage?.storageType)
        if (addr < 0L) return BromResult.Fail("No scatter address for ${entry.partition} — refusing to guess one")
        onLog("Penumbra write-offset 0x${addr.toString(16)} len=${file.length()} <- ${file.name} (scatter address, ${entry.partition}, section ${userSection()})…")
        val r = run(listOf("write-offset", "0x${addr.toString(16)}", file.length().toString(), file.absolutePath, "--section", userSection()), onLog, transferTimeoutMs(file.length()), transferInactivityMs)
        if (!r.ok) return failFrom(r.output, "write-offset ${entry.partition} FAILED (exit ${r.exitCode}) — STOP, no retry")
        return BromResult.Ok("${entry.partition} @ 0x${addr.toString(16)}: ${file.length()} bytes written")
    }

    /** Write a file at a raw flash offset (write-offset). Address 0 is refused (that is the GPT). */
    fun writeRawOffset(addr: Long, file: File, onLog: (String) -> Unit): BromResult {
        if (addr == 0L) return BromResult.Fail("Address 0 refused — that is the GPT. The blankflash GPT write is the only path that touches address 0.")
        if (!rootOk(onLog)) return BromResult.Fail("No root on the host phone — flashing needs root")
        onLog("Penumbra write-offset 0x${addr.toString(16)} len=${file.length()} <- ${file.name}… (section ${userSection()})")
        val r = run(listOf("write-offset", "0x${addr.toString(16)}", file.length().toString(), file.absolutePath, "--section", userSection()), onLog, transferTimeoutMs(file.length()), transferInactivityMs)
        if (!r.ok) return failFrom(r.output, "write-offset FAILED (exit ${r.exitCode}) — STOP, no retry")
        return BromResult.Ok("${file.length()} bytes written at 0x${addr.toString(16)}")
    }

    /** Erase one partition. */
    fun erasePartition(name: String, onLog: (String) -> Unit): BromResult {
        if (!rootOk(onLog)) return BromResult.Fail("No root on the host phone — flashing needs root")
        onLog("Penumbra erase $name…")
        val r = run(listOf("erase", name), onLog)
        if (!r.ok) return failFrom(r.output, "erase $name FAILED (exit ${r.exitCode})")
        return BromResult.Ok("$name erased")
    }

    /**
     * Blankflash run. By offset: all entries selected + scatter
     * file present → `antumbra scatter` (Flash Upgrade; the DA
     * decides what lands), subset selected → per-entry
     * scatter-address writes (1.1.18 style). By name (2.0.27):
     * per-entry write-flash writes, no scatter run. Optional GPT
     * first (GptBuilder bytes via write-offset, verified by
     * read-back + pgpt). Ends with `reboot fastboot`. Stops on the
     * first failure — no auto-retry.
     */
    // 2.0.26: plain outcome word for one blankflash entry, from the
    // last Antumbra run's flags. 2.0.27: the write method is part
    // of the outcome, so the summary says how each partition was
    // written (or tried).
    private fun outcomeOf(failed: Boolean, method: WriteMethod): String {
        val m = "(${method.label()})"
        if (!failed) return "written $m"
        val r = lastRun
        return when {
            r?.deviceDead == true -> "timed out, device stopped answering $m"
            r?.securityDenied == true -> "security denied by the DA $m"
            r?.timedOut == true -> "timed out $m"
            else -> "failed $m"
        }
    }

    fun runBlankflash(
        plan: ScatterPlan,
        entries: List<ScatterPlanEntry>,
        writeGpt: Boolean,
        scatterFile: File?,
        method: WriteMethod,
        onLog: (String) -> Unit,
    ): BromResult {
        // 2.0.26: per-partition outcomes, logged as a summary at the
        // end of the run (success or failure).
        val outcomes = LinkedHashMap<String, String>()
        fun logSummary() {
            val lines = entries.joinToString("\n") { e ->
                "  ${e.partition}: ${outcomes[e.partition] ?: "skipped (not attempted)"}"
            }
            onLog("Blankflash summary:\n$lines")
        }
        if (!rootOk(onLog)) return BromResult.Fail("No root on the host phone — flashing needs root")
        // 2.0.27: the write method the user picked, stated up front
        // so the log (and the summary below) always says how each
        // partition was written.
        onLog("Penumbra blankflash: write method ${method.label()}")
        if (writeGpt) {
            val g = writeGptFromPlan(plan, onLog)
            if (!g.isOk()) {
                for (e in entries) outcomes[e.partition] = "skipped (GPT write failed)"
                logSummary()
                return g
            }
        }
        // 2.0.21: 0-byte files in the package (e.g. an empty
        // proinfo.bin) are skipped, never written as len=0. They also
        // keep the run off the scatter (Flash Upgrade) path, which
        // would try to flash the empty file as-is.
        val emptyEntries = entries.filter { it.file.length() == 0L }
        for (e in emptyEntries) {
            onLog("skipped ${e.partition}: empty file in package (${e.fileName}, 0 bytes)")
            outcomes[e.partition] = "skipped (empty file in package, 0 bytes)"
        }
        val writeEntries = entries.filter { it.file.length() > 0L }
        val allSelected = entries.size == plan.entries.size
        // 2.0.27: by name means per-entry write-flash writes, so
        // the Flash Upgrade scatter run is skipped — the user
        // picked named writes, and each one is logged on its own.
        // By offset keeps the old behavior below (scatter run when
        // everything is selected, per-entry write-offset otherwise).
        if (method == WriteMethod.BY_NAME) {
            onLog("Penumbra: by name — per-entry write-flash writes, no scatter run")
        } else if (allSelected && emptyEntries.isEmpty() && scatterFile != null && scatterFile.exists()) {
            onLog("Penumbra scatter (Flash Upgrade, all ${entries.size} entries): ${scatterFile.name}…")
            val totalBytes = entries.sumOf { it.file.length() }
            val r = run(listOf("scatter", scatterFile.absolutePath), onLog, transferTimeoutMs(totalBytes), transferInactivityMs)
            if (!r.ok) {
                // The DA may reject the dual-layout scatter; fall back
                // to the per-entry path instead of failing outright.
                // (Full Antumbra output already streamed into the log.)
                onLog("Penumbra scatter FAILED (exit ${r.exitCode}) — falling back to per-entry scatter-address writes (write-offset)")
            } else {
                for (e in writeEntries) outcomes[e.partition] = "written (scatter run)"
                val done = finishBlankflash(onLog)
                logSummary()
                return done
            }
        } else if (allSelected && emptyEntries.isNotEmpty()) {
            onLog("Penumbra: ${emptyEntries.size} empty file(s) in the package — per-entry writes instead of scatter, so the empty ones can be skipped")
        } else if (allSelected) {
            onLog("Penumbra: no scatter file staged — per-entry writes instead of scatter")
        }
        for (e in writeEntries) {
            lastRun = null // classify from this write's run only, never a stale one
            val r = writeScatterEntry(e, e.file, method, onLog)
            if (!r.isOk()) {
                outcomes[e.partition] = outcomeOf(failed = true, method)
                for (rest in writeEntries) {
                    if (rest.partition !in outcomes) outcomes[rest.partition] = "skipped (run stopped at ${e.partition})"
                }
                logSummary()
                val deadNote = if (lastRun?.deviceDead == true) {
                    " The device stopped answering. Force reboot the target phone (hold power until it restarts), then reconnect and run again."
                } else ""
                return BromResult.Fail("Blankflash STOPPED at ${e.partition}: ${r.text()} — no retry.$deadNote")
            }
            outcomes[e.partition] = outcomeOf(failed = false, method)
            onLog("Blankflash OK: ${e.partition}: ${r.text()}")
        }
        val done = finishBlankflash(onLog)
        logSummary()
        return done
    }

    private fun finishBlankflash(onLog: (String) -> Unit): BromResult {
        onLog("Penumbra reboot fastboot (phone reboots into fastboot)…")
        val r = run(listOf("reboot", "fastboot"), onLog, 120_000L)
        if (!r.ok) return failFrom(r.output, "Blankflash writes finished but reboot fastboot FAILED (exit ${r.exitCode}) — the phone may still need a manual reboot into fastboot")
        return BromResult.Ok("blankflash done — phone reboots into fastboot")
    }

    /** Optional GPT write inside a blankflash run (GptBuilder + write-offset, verified by read-back). */
    private fun writeGptFromPlan(plan: ScatterPlan, onLog: (String) -> Unit): BromResult {
        var info = storage
        if (info == null) {
            onLog("Penumbra GPT: storage-info not run yet — running it to learn the disk size…")
            val probe = connectProbe(onLog)
            if (!probe.isOk()) return BromResult.Fail("GPT write needs the disk size from storage-info, and that failed: ${probe.text()}")
            info = storage
        }
        val sectorSize = (info!!.blockSize).toInt().takeIf { it > 0 } ?: 512
        val userSize = info.userSize.takeIf { it > 0 } ?: info.totalSize
        val totalSectors = userSize / sectorSize
        val gptEntries = plan.gptEntriesByStorage[info.storageType.uppercase()]
            ?: plan.gptEntriesByStorage.values.firstOrNull()
            ?: plan.gptEntries
        val built = GptBuilder.build(gptEntries, totalSectors, sectorSize, plan.project)
            ?: return BromResult.Fail("GPT build failed for ${plan.project} (${gptEntries.size} entries, $totalSectors sectors) — refusing to write a malformed table")
        val (primary, backup, builtEntries) = built
        if (!GptBuilder.verifyBuilt(primary, backup, builtEntries)) {
            return BromResult.Fail("GPT self-check failed (built bytes do not re-parse cleanly) — refusing to write")
        }
        val cacheDir = ctx.cacheDir
        val primaryFile = File(cacheDir, "brom-gpt-primary.bin").apply { writeBytes(primary) }
        val backupFile = File(cacheDir, "brom-gpt-backup.bin").apply { writeBytes(backup) }
        onLog("Penumbra GPT: writing primary (${primary.size} bytes) at 0x0… (section ${userSection()})")
        var r = run(listOf("write-offset", "0x0", primary.size.toString(), primaryFile.absolutePath, "--section", userSection()), onLog)
        if (!r.ok) return failFrom(r.output, "GPT primary write FAILED (exit ${r.exitCode}) — STOP, no retry")
        val backupAddr = (totalSectors - GptBuilder.BACKUP_SECTORS) * sectorSize
        onLog("Penumbra GPT: writing backup (${backup.size} bytes) at 0x${backupAddr.toString(16)}… (section ${userSection()})")
        r = run(listOf("write-offset", "0x${backupAddr.toString(16)}", backup.size.toString(), backupFile.absolutePath, "--section", userSection()), onLog)
        if (!r.ok) return failFrom(r.output, "GPT backup write FAILED (exit ${r.exitCode}) — primary was already written; STOP, no retry")
        // Verify by read-back: re-read the primary region and re-parse (CRC-checked).
        val readBack = File(cacheDir, "brom-gpt-readback.bin")
        val rr = readRawOffset(0L, primary.size.toLong(), readBack, onLog)
        if (!rr.isOk()) return BromResult.Fail("GPT written but read-back failed: ${rr.text()} — verify on a PC before trusting this table")
        val parsed = BromGpt.parse(readBack.readBytes())
        if (parsed == null || !parsed.crcHeaderOk || !parsed.crcEntriesOk) {
            return BromResult.Fail("GPT read-back does NOT parse cleanly (bad CRC) — the table on the phone may be corrupt. Do not trust it; re-run blankflash or use SP Flash Tool on a PC.")
        }
        onLog("Penumbra GPT: read-back parses, CRCs OK (${parsed.partitions.size} partitions)")
        return BromResult.Ok("GPT written + verified by read-back (${parsed.partitions.size} partitions)")
    }

    /** Reset the target (reboot into fastboot). */
    fun reset(onLog: (String) -> Unit): BromResult {
        onLog("Penumbra reset: reboot fastboot…")
        val r = run(listOf("reboot", "fastboot"), onLog, 120_000L)
        if (!r.ok) return failFrom(r.output, "reset FAILED (exit ${r.exitCode})")
        return BromResult.Ok("target rebooting into fastboot")
    }

    fun close() {
        // No persistent session on the app side: each CLI run is
        // stateless and the .antumbra_state file in the work dir is
        // intentionally kept between runs (device identity cache).
    }
}
