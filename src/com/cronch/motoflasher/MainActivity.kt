package com.cronch.motoflasher

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cronch.motoflasher.brom.BromDownloads
import com.cronch.motoflasher.brom.BromUi
import com.cronch.motoflasher.brom.Penumbra
import com.cronch.motoflasher.valproto.LkStaticAnalyzer
import com.cronch.motoflasher.valproto.PresetArgs
import com.cronch.motoflasher.valproto.PyInt
import com.cronch.motoflasher.valproto.PyStr
import com.cronch.motoflasher.valproto.ValKeygen
import com.cronch.motoflasher.valproto.ValPatcher
import com.cronch.motoflasher.valproto.ValPresets
import com.cronch.motoflasher.valproto.ValRepack
import com.cronch.motoflasher.valproto.ValVerify
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.PrintStream
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Moto Flasher v2.0.1 — flash Motorola phones from this rooted phone over OTG.
 * Fastboot only for writes. Val Protocol built in as: liblk container parsing
 * (Kotlin port), LK picker/extract/flash, the guided unlock flow, the adb
 * puller (pull partitions off a target that has temp root), and the full
 * Val patch flow in-app — Capstone analysis (native), preset patcher,
 * CERT2 repack and keygen (Kotlin ports of lk_static_analyzer.py,
 * lk_patch_partition.py, lk_repack_signed.py, lk_keygen.py). BROM /
 * Penumbra is the section after Val: the bundled Antumbra binary
 * (Penumbra v2.0.0, AGPL-3.0) does handshake + DA + auth + flash over
 * its CLI; DA + auth only, no crasher path, full blankflash incl.
 * optional GPT write (opt-in, verified by read-back). No gates anywhere
 * in the BROM flow. Finished files (Val outputs, BROM reads) publish to
 * Download/MotoFlasher/ via BromDownloads. Crash catcher writes
 * motoflasher-crash-*.txt to Download/MotoFlasher/. BROM opens
 * /dev/bus/usb through root like fastboot and writes BROM logs to
 * Download/MotoFlasher/motoflasher-brom-*.txt (one file per Connect run).
 * New GUI (2.0.1): whole app shell — top bar + bottom tabs (Home /
 * banner, cyan accents, Exo 2 font, rainbow titles.
 */
class MainActivity : Activity() {

    private val REQ_SINGLE_IMG = 1
    private val REQ_BOOT_IMG = 2
    private val REQ_FOLDER = 3
    private val REQ_CUSTOM_KEY = 4
    private val REQ_TWRP_IMG = 5
    private val REQ_LK_FILE = 6
    // 2.0.13: boot image inspector picker (read-only).
    private val REQ_BOOT_INSPECT = 7
    // 2.0.15: Extras Disable verity vbmeta picker.
    private val REQ_VBMETA_IMG = 8
    // 2.0.18: ADB toolbox pickers (install APK / sideload ZIP / push file).
    private val REQ_ADB_INSTALL = 9
    private val REQ_ADB_SIDELOAD = 10
    private val REQ_ADB_PUSH = 11
    // 2.0.19: standalone Val verify picker (verify_mtk_image.py port).
    private val REQ_VAL_VERIFY = 12

    // 2.0.1 tabs: Home / Flash / BROM / Val / More. 2.0.7 adds the ADB tab.
    // 2.0.8 adds the Extras tab (LK commands).
    private val TAB_HOME = 0
    private val TAB_FLASH = 1
    private val TAB_BROM = 2
    private val TAB_VAL = 3
    private val TAB_ADB = 4
    private val TAB_EXTRAS = 5
    private val TAB_MORE = 6

    companion object {
        // 2.0.24: theme switch restores the tab (and scroll) the
        // user was on instead of dumping them back on Home.
        // Statics survive recreate() (same process) but not process
        // death — a cold start still opens on Home, as before.
        var pendingTab = -1
        var pendingScroll = 0
    }

    private lateinit var statusText: TextView
    // 2.0.24: Home tools-ready line (fastboot / adb / antumbra).
    private lateinit var toolsText: TextView
    private lateinit var deviceText: TextView
    private lateinit var deviceCard: LinearLayout
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    // 2.0.13: animation + operation state. opCount tracks running
    // flash/BROM/ADB/Val operations (incremented by opStarted,
    // decremented by opFinished — acquireWake/releaseWake hook in
    // too, which covers the BROM writes). It drives the progress
    // strip, the header bolt glow, the status LED pulse, the result
    // edge flash, and gates the Home device watcher so it never
    // fights an operation for the USB device.
    private lateinit var progressStrip: UiStyle.ProgressStripView
    private lateinit var edgeFlash: UiStyle.EdgeFlashView
    private lateinit var boltView: View
    private var boltPulse: ValueAnimator? = null
    private val opCount = AtomicInteger(0)
    // 2.0.13: live device watcher (Home tab). Polls `fastboot
    // devices` quietly every ~3s; logs only on change.
    private val watcherHandler = Handler(Looper.getMainLooper())
    private var watcherRunning = false
    @Volatile private var lastSerial: String? = null
    // 2.0.22: plain-words cause of the last failed partition pull
    // (set by pullPartitionBlocking, read by its callers).
    @Volatile private var lastPullError: String? = null
    private val deviceInfoCache = mutableMapOf<String, Pair<String, String>>()
    // 2.0.15: last battery voltage read by the Extras Battery
    // button (raw getvar value). Empty until read — the Home
    // readout only shows it when a real value exists.
    @Volatile private var lastBatteryVoltage: String = ""
    private val watcherTick = object : Runnable {
        override fun run() {
            watcherPoll()
            if (watcherRunning) watcherHandler.postDelayed(this, 3000)
        }
    }
    // 2.0.13: boot image inspector readout (Flash tab).
    private lateinit var inspectText: TextView
    // 2.0.13: Val flow step chips (pull/analyze/patch/flash/unlock/verify).
    private val valChips = mutableListOf<TextView>()
    private var valChipPulse: ValueAnimator? = null
    private var valActiveChip = -1
    // 2.0.14: verdict check/X next to the Home status line; the
    // shimmer's active card (last card touched) + its animator;
    // flash-all step counter (text + tick animator + oversize list).
    private lateinit var statusMark: UiStyle.CheckMarkView
    private var activeCard: View? = null
    private var shimmerAnimator: ValueAnimator? = null
    private lateinit var flashAllProgressText: TextView
    private var flashAllTick: ValueAnimator? = null
    private val flashAllOversize = mutableListOf<String>()
    @Volatile private var flashAllRunning = false
    // 2.0.14: log filter (display only; logBuf keeps everything) and
    // the Val tab bootloader-status readout.
    private var logFilter: String = ""
    private lateinit var logFilterInput: EditText
    private lateinit var valStatusText: TextView
    // 2.0.14: back up the target partition before single/quick
    // flashes (Flash tab toggle, persisted, default off).
    private var autoBackup = false
    // 2.0.1 app shell: one ScrollView per tab, only the active one
    // visible. revealLog() switches to the More tab, where the log lives.
    private lateinit var tabScrolls: Array<ScrollView>
    private lateinit var tabBar: UiStyle.TabBar
    private var currentTab = 0
    private lateinit var moreScroll: ScrollView
    private lateinit var logCard: LinearLayout
    private lateinit var partInput: EditText
    private lateinit var rawInput: EditText
    private lateinit var unlockKeyInput: EditText
    private lateinit var flashAllBox: LinearLayout
    private lateinit var flashAllLabel: TextView

    private var singleImgUri: Uri? = null
    private var singleImgName: String? = null
    private var bootImgUri: Uri? = null
    private var bootImgName: String? = null
    private var customKeyUri: Uri? = null
    private var customKeyName: String? = null
    private var folderUri: Uri? = null
    private var twrpImgUri: Uri? = null
    private var twrpImgName: String? = null
    private var twrpTarget = "recovery"
    private var lkFileUri: Uri? = null
    private var lkFileName: String? = null
    private var lkExtracted: File? = null
    private var pendingPartition: String? = null
    // 2.0.12: whether the pending picked-file flash gets the slot
    // picker's suffix. Quick-flash = yes; Extras flash = no (raw
    // command tab, the typed name is exact). Reset to true on use.
    private var pendingApplySlot = true
    private lateinit var pullPartInput: EditText
    private lateinit var lkPartInput: EditText
    private lateinit var lkStatusText: TextView
    private lateinit var bromUi: BromUi
    // 2.0.7: ADB tab widgets.
    private lateinit var adbInput: EditText
    private lateinit var adbStatusText: TextView
    // 2.0.18: ADB toolbox widgets (logcat / screenshot / record /
    // install / sideload / files / device / wireless / remote keys)
    // + the button refs the active-pulse helper animates while
    // their operation runs.
    private lateinit var adbRunBtn: Button
    private lateinit var adbShellBtn: Button
    private lateinit var logcatFilterInput: EditText
    private lateinit var logcatRecDot: View
    private lateinit var logcatStatusText: TextView
    private lateinit var logcatStartBtn: Button
    private lateinit var screenshotBtn: Button
    private lateinit var recordRecDot: View
    private lateinit var recordStatusText: TextView
    private lateinit var recordStartBtn: Button
    private lateinit var installBtn: Button
    private lateinit var sideloadBtn: Button
    private lateinit var pushBtn: Button
    private lateinit var adbPullPathInput: EditText
    private lateinit var pullBtn: Button
    private lateinit var adbInfoText: TextView
    private lateinit var deviceInfoBtn: Button
    private lateinit var appListBtn: Button
    private lateinit var adbPkgInput: EditText
    private lateinit var uninstallBtn: Button
    private lateinit var clearBtn: Button
    private lateinit var adbWirelessInput: EditText
    private lateinit var connectBtn: Button
    private lateinit var disconnectBtn: Button
    private lateinit var adbPairTargetInput: EditText
    private lateinit var adbPairCodeInput: EditText
    private lateinit var pairBtn: Button
    private lateinit var adbSendTextInput: EditText
    private lateinit var sendTextBtn: Button
    private lateinit var homeKeyBtn: Button
    private lateinit var backKeyBtn: Button
    private lateinit var powerKeyBtn: Button
    private lateinit var volUpBtn: Button
    private lateinit var volDownBtn: Button
    // 2.0.18: white shutter-flash overlay for screenshots (sits on
    // top of the content frame, never clickable, alpha 0 at rest).
    private lateinit var flashOverlay: View
    // 2.0.18: logcat stream state. The reader thread (Adb.startStream)
    // queues raw lines; a UI-thread drain moves them into the main
    // log (LOGCAT: prefix, filter applied) every 250ms so a chatty
    // device can never flood the UI thread. The main log's own
    // 2000-line cap bounds what is retained.
    @Volatile private var logcatProc: Process? = null
    private val logcatQueue = ConcurrentLinkedQueue<String>()
    private val logcatHandler = Handler(Looper.getMainLooper())
    private val logcatDrain = object : Runnable {
        override fun run() {
            drainLogcatNow()
            if (logcatProc != null) logcatHandler.postDelayed(this, 250)
        }
    }
    private var logcatPulse: ValueAnimator? = null
    // 2.0.18: screenrecord stream state (same start/stop shape).
    @Volatile private var recordProc: Process? = null
    private var recordPulse: ValueAnimator? = null
    // 2.0.18: per-button active pulses (alpha 0.55..1 while the
    // button's operation runs; gated by the Animations setting).
    private val buttonPulses = mutableMapOf<View, ValueAnimator>()
    // 2.0.8: Extras tab argument box (partition / getvar name / slot),
    // and the Flash-all "add erase step" box.
    private lateinit var extrasArgInput: EditText
    private lateinit var eraseStepInput: EditText

    private data class FlashItem(
        // 2.0.6: label is a var — the slot picker re-labels flash steps
        // (boot -> boot_a) so the checkboxes show the partition that will
        // actually be flashed. Rebuilt from partition/filename, never typed.
        var label: String,
        val partition: String?,
        val filename: String?,
        val uri: Uri?,
        val size: Long,
        val risky: Boolean,
        var checked: Boolean = true,
        val chunks: List<FlashItem> = emptyList(),
    )
    private val flashItems = mutableListOf<FlashItem>()
    private val checkBoxes = mutableListOf<CheckBox>()

    private val logBuf = StringBuilder()
    // 2.0.21: the COMPLETE log, never trimmed. logBuf above is the
    // on-screen window (oldest lines drop past 2000 so the view stays
    // fast); Copy log / Save log use this full buffer, so a saved
    // log always has every line, PC-style.
    private val logBufFull = StringBuilder()
    private var logLines = 0
    private var followLog = true
    private lateinit var followButton: Button
    // 2.0.24: log show/hide toggle (SunFlasher-style).
    private lateinit var logToggleBtn: Button
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var rootOk = false

    private val RISKY_PARTS = setOf("lk", "lk_b", "vbmeta", "vbmeta_system", "boot", "bootloader", "preloader")

    // 2.0.6: flash-all target slot. SLOT_ACTIVE = the slot the phone is
    // on now — no suffix, exactly the old behavior. SLOT_A / SLOT_B append
    // _a / _b to the A/B partition names in the flash commands (boot ->
    // boot_a, vbmeta -> vbmeta_b, ...). Session-only; resets to Active on
    // every launch so a stale pick can never surprise-flash the other slot.
    private val SLOT_ACTIVE = 0
    private val SLOT_A = 1
    private val SLOT_B = 2
    private var flashSlot = SLOT_ACTIVE
    private lateinit var slotRow: LinearLayout
    private var flashAllSource = ""

    /** Base names that exist as _a/_b pairs in the Nevada GPT
     *  (MT6835_Android_scatter_blankflash.xml: boot_a/boot_b, dtbo_a,
     *  init_boot_a, vendor_boot_a, vbmeta_a, vbmeta_system_a, lk_a,
     *  logo_a, md1img_a, ...). Anything NOT in this set is a single
     *  partition (super, modem, dsp, preloader, ...) or a logical
     *  partition inside super (system, vendor, product, odm, oem) —
     *  flashing it with a suffix would fail, so it goes unchanged. */
    private val AB_PARTITIONS = setOf(
        "boot", "dtbo", "init_boot", "vendor_boot", "vbmeta", "vbmeta_system",
        "lk", "logo", "md1img",
        "connsys_bt", "connsys_gnss", "connsys_wifi", "dpm", "gz", "mcf_ota",
        "mcupm", "mot_reserved", "pi_img", "scp", "spmfw", "sspm", "tee",
        "tzapp", "vcp",
    )

    /** Effective partition name for the chosen flash-all slot. */
    private fun slotPartition(partition: String): String {
        val suffix = when (flashSlot) {
            SLOT_A -> "_a"
            SLOT_B -> "_b"
            else -> return partition
        }
        val base = partition.lowercase()
        if (base in AB_PARTITIONS && !base.endsWith("_a") && !base.endsWith("_b")) {
            return partition + suffix
        }
        return partition
    }

    private fun slotLabel(): String = when (flashSlot) {
        SLOT_A -> "Slot A"
        SLOT_B -> "Slot B"
        else -> "Active"
    }

    // 2.0.8: LK command tables for the Extras tab, verified by parsing
    // the command tables (not just strings) in BOTH LKs — the factory LK
    // (blankflash-nevada lk.img) and Kyle's neon v2 LK. The tables are
    // IDENTICAL in both; only the CERT2/signature region differs. Full
    // extraction notes: LK_EXTRACTION_2.0.8.md. Neither LK has a
    // `format` command — erase is the replacement. `super` is a
    // PARTITION name in the LK, not a fastboot command (listed with a
    // note; running it shows the real answer).
    private val LK_FASTBOOT_CMDS = listOf(
        "download", "flash", "getvar", "erase", "boot", "reboot",
        "reboot-bootloader", "oem", "continue", "flashing", "set_active",
        "reboot-recovery", "reboot-fastboot", "partition", "super",
    )
    private val LK_OEM_CMDS = listOf(
        "config", "hw", "gpt_test", "fb_mode_set", "fb_mode_clear", "regex",
        "partition", "logdump", "blankflash", "partitions", "show_screen",
        "backlight", "logo", "ramdump", "off-mode-charge", "led", "display",
        "batt-voltage", "hwid", "ab_reset", "cid_prov_req", "shwi_test",
        "ssm_test", "unlock", "lock", "get_unlock_data", "prod_fuse", "read_sv",
    )
    // OEM names found as strings only — NOT referenced by any pointer in
    // a dispatch table, so they may not run. Tapping one runs it and
    // shows the LK's real answer, never a fake success.
    private val LK_OEM_STRING_ONLY = listOf(
        "cdms", "dump_pllk_log", "get_socid", "mrdump", "mrdump_chkimg",
        "mrdump_fallocate", "mrdump_out_set", "norts_mrdump",
        "printk-ratelimit", "ultraflash", "ultraflash_en", "usb2jtag",
        "hwid_list", "hwid_list_all", "locked", "utags_ext", "keystore",
    )
    // OEM subcommands that ask for confirmation first (same rule as
    // every other write in the app: confirm before running).
    private val LK_OEM_DANGEROUS = setOf(
        "unlock", "lock", "blankflash", "ab_reset", "prod_fuse", "cid_prov_req",
    )
    // Set when the Extras `boot` entry opens the file picker, so the
    // picked image boots right away (same confirm as Boot picked image).
    private var pendingExtrasBoot = false

    // Crash catcher (1.1.1): 1.1.0 died on launch with no trace anywhere.
    // Writes motoflasher-crash-<stamp>.txt to Download/MotoFlasher/ so the
    // next crash names itself instead of showing only the system dialog.
    // MediaStore first (scoped storage allows it on targetSdk 34), the
    // app-private folder as fallback. Installed first in onCreate.
    private fun installCrashCatcher() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
                val trace = StringBuilder().append("Moto Flasher crash $stamp\n")
                trace.append(error.toString()).append("\n")
                error.stackTrace.forEach { trace.append("  at ").append(it.toString()).append("\n") }
                var cause = error.cause
                while (cause != null) {
                    trace.append("Caused by: ").append(cause.toString()).append("\n")
                    cause.stackTrace.forEach { trace.append("  at ").append(it.toString()).append("\n") }
                    cause = cause.cause
                }
                val name = "motoflasher-crash-$stamp.txt"
                val bytes = trace.toString().toByteArray(Charsets.UTF_8)
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/MotoFlasher")
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    }
                } catch (_: Exception) {
                }
                try {
                    File(getExternalFilesDir(null), name).writeBytes(bytes)
                } catch (_: Exception) {
                }
            } catch (_: Exception) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installCrashCatcher()
        super.onCreate(savedInstanceState)
        // 2.0.8: apply the persisted theme BEFORE building any UI, so
        // every card/button reads the picked palette at build time.
        val prefs = getSharedPreferences("motoflasher", Context.MODE_PRIVATE)
        UiStyle.applyTheme(prefs.getString("theme", "neon") ?: "neon")
        // 2.0.14: Settings (More tab) — read before building any UI
        // so every builder and animation helper sees them from the
        // first frame. Defaults = the pre-2.0.14 behavior.
        UiStyle.animationsEnabled = prefs.getBoolean("animations", true)
        // 2.0.21: full-detail logging is the default (Settings toggle).
        Penumbra.verboseLog = prefs.getBoolean("verbose_log", true)
        followLog = prefs.getBoolean("follow_at_launch", true)
        autoBackup = prefs.getBoolean("auto_backup", false)
        if (prefs.getBoolean("keep_screen_on", false)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        // 2.0.1 app shell: top app bar (logo + title + status), one
        // ScrollView per tab (only the active one is visible), bottom
        // tab bar. Every 2.0.0 section still exists, grouped by tab —
        // nothing was cut, only moved.
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 2.0.12: layered page background (vertical gradient,
            // darker at the bottom); panels sit one step lighter.
            background = UiStyle.pageBackground()
        }
        val appBar = UiStyle.appBar(this)
        boltView = appBar.bolt
        shell.addView(appBar.bar)
        // 2.0.13: operation progress strip under the title bar
        // (hidden until an operation runs).
        progressStrip = UiStyle.ProgressStripView(this)
        shell.addView(progressStrip)

        fun tabRoot(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 2.0.15: dp now (was raw 24px, ~9dp on a dense screen
            // and inconsistent with the dp spacing everywhere else).
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val homeRoot = tabRoot()
        val flashRoot = tabRoot()
        val bromRoot = tabRoot()
        val valRoot = tabRoot()
        val adbRoot = tabRoot()
        val extrasRoot = tabRoot()
        val moreRoot = tabRoot()
        moreScroll = ScrollView(this).apply { addView(moreRoot) }
        tabScrolls = arrayOf(
            ScrollView(this).apply { addView(homeRoot) },
            ScrollView(this).apply { addView(flashRoot) },
            ScrollView(this).apply { addView(bromRoot) },
            ScrollView(this).apply { addView(valRoot) },
            ScrollView(this).apply { addView(adbRoot) },
            ScrollView(this).apply { addView(extrasRoot) },
            moreScroll,
        )
        tabScrolls.forEach { scroll ->
            scroll.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        }
        tabScrolls.forEachIndexed { i, scroll ->
            scroll.visibility = if (i == TAB_HOME) View.VISIBLE else View.GONE
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        tabScrolls.forEach { content.addView(it) }
        // 2.0.13: the edge-flash overlay sits on top of the content
        // (never clickable) so an operation result can flash the
        // screen edge green/red without touching any card.
        edgeFlash = UiStyle.EdgeFlashView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            )
            addView(content)
            addView(edgeFlash)
        }
        // 2.0.18: white shutter flash for screenshots — a plain
        // white sheet over the content, alpha 0 at rest, flashed
        // to 1 and faded out on capture. Never clickable.
        flashOverlay = View(this).apply {
            setBackgroundColor(Color.WHITE)
            alpha = 0f
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        contentFrame.addView(flashOverlay)
        shell.addView(contentFrame)

        tabBar = UiStyle.tabBar(
            this,
            listOf("Home", "Flash", "BROM", "Val", "ADB", "Extras", "More"),
        ) { index -> showTab(index) }
        shell.addView(tabBar.view)
        setContentView(shell)

        var card: LinearLayout = UiStyle.card(this)
        fun section(target: LinearLayout, t: String) {
            card = UiStyle.card(this)
            card.addView(UiStyle.sectionTitle(this, t))
            card.addView(UiStyle.divider(this))
            target.addView(card)
        }

        val statusCard = UiStyle.card(this)
        statusCard.addView(UiStyle.sectionTitle(this, "Status"))
        statusCard.addView(UiStyle.divider(this))
        // 2.0.24: Home fill — version line + tools-ready line +
        // in-development note, so the first screen says where
        // things stand instead of one bare root line.
        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) {
            "?"
        }
        statusCard.addView(UiStyle.status(this, "Moto Flasher $versionName"))
        toolsText = UiStyle.ledStatus(this, "Checking tools…")
        statusCard.addView(toolsText)
        // 2.0.14: the status line shares a row with the verdict
        // check/X mark (stroked in when an operation finishes).
        val statusRow = UiStyle.row(this)
        statusText = UiStyle.ledStatus(this, "Starting…")
        statusText.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        statusRow.addView(statusText)
        statusMark = UiStyle.CheckMarkView(this)
        statusRow.addView(statusMark)
        statusCard.addView(statusRow)
        // 2.0.24: plain in-development note (not a dialog).
        statusCard.addView(UiStyle.body(this, "In development. Some features are partial."))
        homeRoot.addView(statusCard)

        section(homeRoot, "Device")
        deviceCard = card
        // 2.0.25: paired row like the rest of the app — two stacked
        // full-width ghost buttons read pasted-on.
        val deviceRow = UiStyle.row(this)
        deviceRow.addView(UiStyle.rowGhostButton(this, "Refresh") { refreshDevices() })
        deviceRow.addView(UiStyle.rowGhostButton(this, "Getvar all") { getvarAll() })
        card.addView(deviceRow)
        deviceText = UiStyle.ledStatus(this, "No device")
        card.addView(deviceText)
        // 2.0.15: tap the readout to copy the serial.
        deviceText.setOnClickListener {
            val s = lastSerial
            if (s.isNullOrEmpty()) {
                toast("No serial to copy")
            } else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("moto-flasher-serial", s))
                toast("Serial copied")
            }
        }

        // 2.0.24: quick links — jump straight to the main sections.
        // 2.0.25: 2x2 grid instead of one cramped 4-across row —
        // bigger targets, cleaner read.
        section(homeRoot, "Quick links")
        val quickRow1 = UiStyle.row(this)
        quickRow1.addView(UiStyle.gridActionButton(this, "Flash") { showTab(TAB_FLASH) })
        quickRow1.addView(UiStyle.gridActionButton(this, "BROM") { showTab(TAB_BROM) })
        card.addView(quickRow1)
        val quickRow2 = UiStyle.row(this)
        quickRow2.addView(UiStyle.gridActionButton(this, "Val") { showTab(TAB_VAL) })
        quickRow2.addView(UiStyle.gridActionButton(this, "ADB") { showTab(TAB_ADB) })
        card.addView(quickRow2)

        section(flashRoot, "Flash one partition")
        partInput = UiStyle.input(this, "partition name")
        card.addView(partInput)
        card.addView(UiStyle.actionButton(this, "Pick image") { pickFile(REQ_SINGLE_IMG) })
        card.addView(UiStyle.actionButton(this, "Flash it") { flashSingle() })
        // 2.0.14: optional pre-flash backup (persisted, default off).
        // When on, single/quick flashes pull the target partition to
        // Download/MotoFlasher/backups/ first; a failed backup asks
        // before flashing — it never blocks silently.
        card.addView(UiStyle.styledCheckBox(this, "Back up partition before flashing", autoBackup) { on ->
            autoBackup = on
            prefs.edit().putBoolean("auto_backup", on).apply()
            logLine("Auto-backup ${if (on) "ON" else "OFF"}")
        })

        section(flashRoot, "Erase")
        card.addView(UiStyle.dangerButton(this, "Erase partition above") { erasePart() })

        section(flashRoot, "Flash all")
        // 2.0.6: target-slot picker — Active (default, no suffix, same as
        // before) / Slot A / Slot B. The picked slot is applied to the
        // A/B partition names in the flash commands; the checkbox labels
        // below update to show the partition that will actually be flashed.
        card.addView(UiStyle.body(this, "Target slot for A/B partitions. Active is the phone's current slot."))
        slotRow = UiStyle.row(this)
        card.addView(slotRow)
        refreshSlotRow()
        card.addView(UiStyle.actionButton(this, "Pick folder") { pickFolder() })
        flashAllLabel = UiStyle.status(this, "No folder picked.")
        card.addView(flashAllLabel)
        flashAllBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(flashAllBox)
        card.addView(UiStyle.actionButton(this, "Flash selected") { flashSelected() })
        // 2.0.14: flash-all step counter — ticks up with the
        // determinate progress strip while a run is going.
        flashAllProgressText = UiStyle.status(this, "")
        card.addView(flashAllProgressText)
        // 2.0.8: add an erase step by hand (erase is a first-class step
        // type alongside flash — the Moto has no format command).
        eraseStepInput = UiStyle.input(this, "partition to erase")
        card.addView(eraseStepInput)
        card.addView(UiStyle.dangerButton(this, "Add erase step") { addEraseStep() })

        section(moreRoot, "Reboot / slot")
        card.addView(UiStyle.ghostButton(this, "Reboot to system") { fbCmd(listOf("reboot"), "reboot") })
        card.addView(UiStyle.ghostButton(this, "Reboot to bootloader") { fbCmd(listOf("reboot", "bootloader"), "reboot bootloader") })
        card.addView(UiStyle.ghostButton(this, "Reboot to recovery") { fbCmd(listOf("reboot", "recovery"), "reboot recovery") })
        card.addView(UiStyle.ghostButton(this, "Set slot A") { fbCmd(listOf("set_active", "a"), "set_active a") })
        card.addView(UiStyle.ghostButton(this, "Set slot B") { fbCmd(listOf("set_active", "b"), "set_active b") })
        card.addView(UiStyle.actionButton(this, "Pick image to boot") { pickFile(REQ_BOOT_IMG) })
        card.addView(UiStyle.actionButton(this, "Boot picked image") { bootImage() })

        section(valRoot, "Bootloader unlock")
        card.addView(UiStyle.ghostButton(this, "Bootloader status") { bootloaderStatus() })
        card.addView(UiStyle.ghostButton(this, "Get unlock data") { fbCmd(listOf("oem", "get_unlock_data"), "get_unlock_data") })
        unlockKeyInput = UiStyle.input(this, "unlock key")
        card.addView(unlockKeyInput)
        card.addView(UiStyle.dangerButton(this, "Unlock with key") { unlockWithKey() })
        card.addView(UiStyle.dangerButton(this, "Relock") { relock() })

        section(valRoot, "Custom AVB key")
        card.addView(UiStyle.actionButton(this, "Pick key file") { pickFile(REQ_CUSTOM_KEY) })
        card.addView(UiStyle.actionButton(this, "Flash key") { flashCustomKey() })
        card.addView(UiStyle.dangerButton(this, "Erase key") { eraseCustomKey() })
        card.addView(UiStyle.body(this, "Use Bootloader status to check the result."))

        section(moreRoot, "More fastboot")
        card.addView(UiStyle.ghostButton(this, "flashing unlock") { fbCmd(listOf("flashing", "unlock"), "flashing unlock") })
        card.addView(UiStyle.dangerButton(this, "flashing lock") { fbCmd(listOf("flashing", "lock"), "flashing lock") })
        card.addView(UiStyle.ghostButton(this, "flashing get_unlock_ability") { fbCmd(listOf("flashing", "get_unlock_ability"), "get_unlock_ability") })
        card.addView(UiStyle.ghostButton(this, "Reboot to fastbootd") { fbCmd(listOf("reboot", "fastboot"), "reboot fastboot") })
        card.addView(UiStyle.ghostButton(this, "Continue boot") { fbCmd(listOf("continue"), "continue") })

        section(flashRoot, "Quick flash")
        card.addView(UiStyle.body(this, "Tap a partition, pick its image, then confirm."))
        val quickParts = listOf(
            "boot", "init_boot", "vendor_boot", "recovery", "dtbo",
            "vbmeta", "vbmeta_system", "super", "logo", "modem", "dsp", "lk",
        )
        for (part in quickParts) {
            card.addView(UiStyle.actionButton(this, "Flash $part…") { flashPartitionQuick(part) })
        }

        section(flashRoot, "TWRP")
        card.addView(UiStyle.body(this, "Pick a TWRP image. Flash it or boot it."))
        val twrpTargetText = UiStyle.status(this, "TWRP target: recovery")
        card.addView(twrpTargetText)
        val twrpTargets = listOf("recovery", "boot", "vendor_boot")
        for (t in twrpTargets) {
            card.addView(UiStyle.ghostButton(this, "TWRP target: $t") {
                twrpTarget = t
                twrpTargetText.text = "TWRP target: $t"
                logLine("TWRP target set to $t")
            })
        }
        card.addView(UiStyle.actionButton(this, "Pick TWRP .img") { pickFile(REQ_TWRP_IMG) })
        card.addView(UiStyle.actionButton(this, "Flash TWRP") { flashTwrp() })
        card.addView(UiStyle.actionButton(this, "Boot TWRP") { bootTwrp() })

        section(flashRoot, "Quick erase")
        card.addView(UiStyle.body(this, "This fastboot has no format command. Erase only."))
        for (part in listOf("userdata", "cache", "boot", "recovery")) {
            card.addView(UiStyle.dangerButton(this, "Erase $part") { erasePartNamed(part) })
        }

        section(flashRoot, "vbmeta disabler")
        card.addView(UiStyle.body(this, "Flashes an empty vbmeta with verification off. Needs an unlocked bootloader. Flash this first."))
        card.addView(UiStyle.dangerButton(this, "Disable verity: vbmeta") { disableVerity("vbmeta") })
        card.addView(UiStyle.dangerButton(this, "Disable verity: vbmeta_system") { disableVerity("vbmeta_system") })
        card.addView(UiStyle.dangerButton(this, "Disable verity: both") { disableVerity("both") })

        // 2.0.13: read-only boot image inspector. Pick an .img and
        // the header facts (format, sizes, page size, cmdline, OS
        // version) are logged and shown. Nothing is flashed here.
        section(flashRoot, "Boot image inspector")
        card.addView(UiStyle.body(this, "Reads a boot or vendor boot image header and shows what is inside. Read-only."))
        card.addView(UiStyle.actionButton(this, "Inspect boot image") { pickFile(REQ_BOOT_INSPECT) })
        inspectText = UiStyle.ledStatus(this, "No image inspected yet.")
        card.addView(inspectText)

        section(valRoot, "Val Protocol")
        // 2.0.10: September warning lives here ONLY (Kyle's order).
        val septVal = UiStyle.ledStatus(this, "Can't unlock bootloader with Val on units with the September patch — it's patched.")
        septVal.setStatus(UiStyle.Status.WAIT)
        card.addView(septVal)
        card.addView(UiStyle.body(this, "Pulls the LK, patches it, and flashes it back. The patched file is verified in the app (CERT1/CERT2 signatures and hashes) before flashing."))
        lkStatusText = UiStyle.ledStatus(this, "No LK file analyzed yet.")
        card.addView(lkStatusText)
        // 2.0.14: one-tap bootloader status (securestate / unlocked /
        // frp-state / current-slot) — read-only, shown here + logged.
        card.addView(UiStyle.ghostButton(this, "Bootloader status") { valBootloaderStatus() })
        valStatusText = UiStyle.ledStatus(this, "Bootloader status not checked yet.")
        card.addView(valStatusText)
        // 2.0.13: the flow readout is a row of step chips now —
        // done steps are solid accent, the active step pulses.
        val flowRow = UiStyle.row(this)
        for (label in listOf("Pull", "Analyze", "Patch", "Flash", "Unlock", "Verify")) {
            val chip = UiStyle.stepChip(this, label)
            valChips.add(chip)
            flowRow.addView(chip)
        }
        card.addView(flowRow)
        card.addView(UiStyle.actionButton(this, "Pull LK + analyze") { pullPartition("lk") })
        // 2.0.15: the pull runs `adb shell su -c dd` on the target,
        // so the target Moto must be temp-rooted.
        card.addView(UiStyle.body(this, "Pulling the LK needs temp root on the Moto you're pulling from."))
        // 2.0.24: group labels so the long Val card scans in blocks
        // (Patch / Unlock key / LK file / Flash patched LK).
        card.addView(UiStyle.subTitle(this, "Patch"))
        valPresetInput = UiStyle.input(this, "preset", "unlock-serial")
        card.addView(valPresetInput)
        // 2.0.10: FRP presets as taps that fill the preset box.
        // frp-skip patches the FRP check out. frp-compare sets what the
        // FRP check compares against (value in the box below, default 1).
        card.addView(UiStyle.body(this, "FRP presets. Tap one to fill the preset box."))
        val frpRow = UiStyle.row(this)
        frpRow.addView(UiStyle.rowButton(this, "frp-skip") {
            valPresetInput.setText("frp-skip")
            logLine("Val preset set to frp-skip (FRP check patched out)")
        })
        frpRow.addView(UiStyle.rowButton(this, "frp-compare") {
            valPresetInput.setText("frp-compare")
            logLine("Val preset set to frp-compare (FRP compare value from the box below)")
        })
        card.addView(frpRow)
        valFrpValueInput = UiStyle.input(this, "FRP compare value", "1")
        card.addView(valFrpValueInput)
        valSecretInput = UiStyle.input(this, "key token secret", "Valeria")
        card.addView(valSecretInput)
        card.addView(UiStyle.actionButton(this, "Analyze + patch") { runValPatch() })
        // 2.0.16: patched outputs publish to Download/MotoFlasher/val/.
        card.addView(UiStyle.body(this, "Patched LK saves to Download/MotoFlasher/val/"))
        card.addView(UiStyle.subTitle(this, "Unlock key"))
        valSerialInput = UiStyle.input(this, "device serial")
        card.addView(valSerialInput)
        card.addView(UiStyle.actionButton(this, "Get serial") { getValSerial() })
        valKeyText = UiStyle.status(this, "No unlock key generated yet.")
        card.addView(valKeyText)
        card.addView(UiStyle.actionButton(this, "Generate key") { runValKeygen() })
        card.addView(UiStyle.body(this, "Flash the patched LK below. The key goes to the unlock box. If unlock fails, type the key from a PC."))
        // 2.0.24: paired rows instead of a stack of full-width
        // buttons — same handlers, tighter card.
        card.addView(UiStyle.subTitle(this, "LK file"))
        val lkFileRow = UiStyle.row(this)
        lkFileRow.addView(UiStyle.rowActionButton(this, "Pick LK file") { pickFile(REQ_LK_FILE) })
        lkFileRow.addView(UiStyle.rowActionButton(this, "Analyze LK file") { analyzeLkFile() })
        card.addView(lkFileRow)
        // 2.0.19: standalone CERT1/CERT2 verifier (verify_mtk_image.py port) —
        // pick any signed .img and get the full check in the log.
        val lkToolRow = UiStyle.row(this)
        lkToolRow.addView(UiStyle.rowActionButton(this, "Verify image") { pickFile(REQ_VAL_VERIFY) })
        lkToolRow.addView(UiStyle.rowActionButton(this, "Extract lk payload") { extractLkPayload() })
        card.addView(lkToolRow)
        lkPartInput = UiStyle.input(this, "partition to extract")
        card.addView(lkPartInput)
        card.addView(UiStyle.actionButton(this, "Extract partition") {
            extractLkPartition(lkPartInput.text.toString().trim())
        })
        card.addView(UiStyle.subTitle(this, "Flash patched LK"))
        val lkFlashRow = UiStyle.row(this)
        lkFlashRow.addView(UiStyle.gridActionButton(this, "Flash LK to lk") { valFlashLk("lk") })
        // 2.0.14: explicit lk_a too — some devices have no bare "lk"
        // partition, only the _a/_b pair.
        lkFlashRow.addView(UiStyle.gridActionButton(this, "Flash LK to lk_a") { valFlashLk("lk_a") })
        lkFlashRow.addView(UiStyle.gridActionButton(this, "Flash LK to lk_b") { valFlashLk("lk_b") })
        card.addView(lkFlashRow)

        // BROM / Penumbra (2.0.0). The whole section lives in
        // BromUi — this activity only hands it the host callbacks it needs
        // (log, toast, confirm, wake lock) and forwards its
        // picker results in onActivityResult below.
        bromUi = BromUi(
            this,
            { s -> logLine(s) },
            { s -> toast(s) },
            { title, message, onYes -> confirm(title, message, onYes) },
            { acquireWake() },
            { releaseWake() },
            { revealLog() },
        )
        bromUi.addTo(bromRoot)

        section(valRoot, "Puller")
        card.addView(UiStyle.body(this, "Reads partitions off the target phone. Needs USB debugging on, adb allowed, and temp root on the target."))
        pullPartInput = UiStyle.input(this, "partition to pull")
        card.addView(pullPartInput)
        card.addView(UiStyle.actionButton(this, "Pull partition") { pullPartition(pullPartInput.text.toString().trim()) })
        card.addView(UiStyle.actionButton(this, "Pull lk") { pullPartition("lk") })
        card.addView(UiStyle.actionButton(this, "Pull lk_b") { pullPartition("lk_b") })
        card.addView(UiStyle.ghostButton(this, "Check target") { adbDevices() })

        // 2.0.7: ADB tab — run adb commands against a device plugged in
        // over OTG. Target is a device booted into normal Android (adbd
        // running, USB debugging on); a custom recovery (TWRP etc.) runs
        // adbd too, so the same commands work there — nothing here checks
        // for a booted OS or any system property first. Output goes to the
        // shared log on the More tab, line by line, exactly as adb prints
        // it (errors included); the tab's status line shows the exit code
        // and a short summary. No device attached = adb says so plainly,
        // never a fake success.
        section(adbRoot, "ADB")
        card.addView(UiStyle.body(this, "adb over OTG. Works in Android and TWRP. Turn on USB debugging and tap Allow on the device. Output goes to the log."))
        adbInput = UiStyle.input(this, "adb args or shell command")
        card.addView(adbInput)
        // 2.0.18: refs kept so the buttons can pulse while their
        // command runs (see pulseButton).
        adbRunBtn = UiStyle.actionButton(this, "Run adb command") { runAdbInput() }
        card.addView(adbRunBtn)
        adbShellBtn = UiStyle.actionButton(this, "Run as shell command") { runAdbShell() }
        card.addView(adbShellBtn)
        val adbPresetRow = UiStyle.row(this)
        adbPresetRow.addView(UiStyle.rowButton(this, "Devices") { adbRun(listOf("devices"), "Devices") })
        // 2.0.18: the reboot menu is confirm-gated (every target
        // asks first) and gains Sideload + EDL.
        adbPresetRow.addView(UiStyle.rowButton(this, "Reboot") { adbRebootConfirm("system", listOf("reboot")) })
        card.addView(adbPresetRow)
        val adbPresetRow2 = UiStyle.row(this)
        adbPresetRow2.addView(UiStyle.rowButton(this, "Reboot bootloader") { adbRebootConfirm("bootloader", listOf("reboot", "bootloader")) })
        adbPresetRow2.addView(UiStyle.rowButton(this, "Reboot recovery") { adbRebootConfirm("recovery", listOf("reboot", "recovery")) })
        card.addView(adbPresetRow2)
        val adbPresetRow3 = UiStyle.row(this)
        adbPresetRow3.addView(UiStyle.rowButton(this, "Reboot sideload") { adbRebootConfirm("sideload", listOf("reboot", "sideload")) })
        adbPresetRow3.addView(UiStyle.rowButton(this, "Reboot EDL") { adbRebootConfirm("EDL", listOf("reboot", "edl")) })
        card.addView(adbPresetRow3)
        adbStatusText = UiStyle.ledStatus(this, "No adb command run yet.")
        card.addView(adbStatusText)
        card.addView(UiStyle.ghostButton(this, "Show log") { revealLog() })
        // 2.0.8: Devices used to show an empty list with exit 0 and no
        // explanation. Diagnose runs version → kill-server → fresh
        // start-server → USB visibility → devices, everything logged.
        card.addView(UiStyle.actionButton(this, "Diagnose ADB") { diagnoseAdb() })
        card.addView(UiStyle.ghostButton(this, "Kill adb server") {
            Thread { Adb.killServer(this) { logLine(it) } }.start()
            adbStatusText.text = "adb server killed."
            adbStatusText.setLed(UiStyle.Status.INFO)
        })

        // 2.0.18: ADB toolbox (Bugjaeger/LADB-style extras). Every
        // control runs through the same Adb engine as the puller,
        // logs verbatim to the shared log, and pulses while its
        // operation runs (Animations setting gates all of it).
        section(adbRoot, "Logcat")
        card.addView(UiStyle.body(this, "Streams the device log into the log (More tab). Buffer is cleared on start."))
        logcatFilterInput = UiStyle.input(this, "Logcat filter (optional)")
        card.addView(logcatFilterInput)
        val logcatRow = UiStyle.row(this)
        logcatStartBtn = UiStyle.rowActionButton(this, "Start logcat") { startLogcat() }
        logcatRow.addView(logcatStartBtn)
        logcatRow.addView(UiStyle.rowDangerButton(this, "Stop") { stopLogcat() })
        card.addView(logcatRow)
        val logcatRecRow = UiStyle.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        logcatRecDot = recDot()
        logcatRecRow.addView(logcatRecDot)
        val logcatRecLabel = UiStyle.body(this, "REC")
        logcatRecLabel.setPadding(0, 0, 0, 0)
        logcatRecRow.addView(logcatRecLabel)
        logcatStatusText = UiStyle.ledStatus(this, "Logcat off.")
        logcatStatusText.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        logcatRecRow.addView(logcatStatusText)
        card.addView(logcatRecRow)

        section(adbRoot, "Screenshot + record")
        screenshotBtn = UiStyle.actionButton(this, "Screenshot") { takeScreenshot() }
        card.addView(screenshotBtn)
        val recordRow = UiStyle.row(this)
        recordStartBtn = UiStyle.rowActionButton(this, "Start record") { startRecord() }
        recordRow.addView(recordStartBtn)
        recordRow.addView(UiStyle.rowDangerButton(this, "Stop") { stopRecord() })
        card.addView(recordRow)
        val recordRecRow = UiStyle.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        recordRecDot = recDot()
        recordRecRow.addView(recordRecDot)
        val recordRecLabel = UiStyle.body(this, "REC")
        recordRecLabel.setPadding(0, 0, 0, 0)
        recordRecRow.addView(recordRecLabel)
        recordStatusText = UiStyle.ledStatus(this, "Not recording.")
        recordStatusText.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        recordRecRow.addView(recordStatusText)
        card.addView(recordRecRow)
        card.addView(UiStyle.body(this, "Screen record stops by itself at 180s. Shots and recordings land in Download/MotoFlasher/."))

        section(adbRoot, "Install + sideload")
        installBtn = UiStyle.actionButton(this, "Install APK") { pickFile(REQ_ADB_INSTALL) }
        card.addView(installBtn)
        sideloadBtn = UiStyle.actionButton(this, "Sideload ZIP") { pickFile(REQ_ADB_SIDELOAD) }
        card.addView(sideloadBtn)

        section(adbRoot, "Files")
        pushBtn = UiStyle.actionButton(this, "Push file") { pickFile(REQ_ADB_PUSH) }
        card.addView(pushBtn)
        card.addView(UiStyle.body(this, "Push sends the picked file to /sdcard/Download/ on the device."))
        adbPullPathInput = UiStyle.input(this, "path on device", "/sdcard/Download/")
        card.addView(adbPullPathInput)
        pullBtn = UiStyle.actionButton(this, "Pull file") { pullFile() }
        card.addView(pullBtn)
        card.addView(UiStyle.body(this, "Pull lands in Download/MotoFlasher/pulls/."))

        section(adbRoot, "Device")
        deviceInfoBtn = UiStyle.actionButton(this, "Device info") { deviceInfo() }
        card.addView(deviceInfoBtn)
        adbInfoText = UiStyle.ledStatus(this, "No device info read yet.")
        card.addView(adbInfoText)
        appListBtn = UiStyle.actionButton(this, "App list") { appList() }
        card.addView(appListBtn)
        adbPkgInput = UiStyle.input(this, "package name, e.g. com.example.app")
        card.addView(adbPkgInput)
        val appActionRow = UiStyle.row(this)
        uninstallBtn = UiStyle.rowDangerButton(this, "Uninstall") { appUninstall() }
        appActionRow.addView(uninstallBtn)
        clearBtn = UiStyle.rowButton(this, "Clear data") { appClear() }
        appActionRow.addView(clearBtn)
        card.addView(appActionRow)

        section(adbRoot, "Wireless")
        adbWirelessInput = UiStyle.input(this, "IP:port, e.g. 192.168.1.50:5555")
        card.addView(adbWirelessInput)
        val wirelessRow = UiStyle.row(this)
        connectBtn = UiStyle.rowActionButton(this, "Connect") { wirelessConnect() }
        wirelessRow.addView(connectBtn)
        disconnectBtn = UiStyle.rowButton(this, "Disconnect") { wirelessDisconnect() }
        wirelessRow.addView(disconnectBtn)
        card.addView(wirelessRow)
        // 2.0.26: Wireless debugging pairing. The target phone shows
        // the pairing IP:port and 6-digit code under Developer
        // options, Wireless debugging, Pair device with pairing
        // code. Pair first, then Connect above works as before.
        adbPairTargetInput = UiStyle.input(this, "Pairing IP:port, e.g. 192.168.1.50:37123")
        card.addView(adbPairTargetInput)
        adbPairCodeInput = UiStyle.input(this, "6-digit pairing code")
        card.addView(adbPairCodeInput)
        val pairRow = UiStyle.row(this)
        pairBtn = UiStyle.rowActionButton(this, "Pair") { wirelessPair() }
        pairRow.addView(pairBtn)
        card.addView(pairRow)

        section(adbRoot, "Remote keys")
        val keyRow1 = UiStyle.row(this)
        homeKeyBtn = UiStyle.gridButton(this, "Home") { remoteKey(3, "Home", homeKeyBtn) }
        keyRow1.addView(homeKeyBtn)
        backKeyBtn = UiStyle.gridButton(this, "Back") { remoteKey(4, "Back", backKeyBtn) }
        keyRow1.addView(backKeyBtn)
        powerKeyBtn = UiStyle.gridButton(this, "Power") { remoteKey(26, "Power", powerKeyBtn) }
        keyRow1.addView(powerKeyBtn)
        card.addView(keyRow1)
        val keyRow2 = UiStyle.row(this)
        volUpBtn = UiStyle.gridButton(this, "Vol+") { remoteKey(24, "Vol+", volUpBtn) }
        keyRow2.addView(volUpBtn)
        volDownBtn = UiStyle.gridButton(this, "Vol-") { remoteKey(25, "Vol-", volDownBtn) }
        keyRow2.addView(volDownBtn)
        card.addView(keyRow2)
        adbSendTextInput = UiStyle.input(this, "text to type on the device")
        card.addView(adbSendTextInput)
        sendTextBtn = UiStyle.actionButton(this, "Send text") { sendText() }
        card.addView(sendTextBtn)

        section(moreRoot, "Raw fastboot")
        rawInput = UiStyle.input(this, "e.g. getvar product")
        card.addView(rawInput)
        card.addView(UiStyle.actionButton(this, "Run command") {
            val parts = rawInput.text.toString().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (parts.isEmpty()) { toast("Type a command first"); return@actionButton }
            fbCmd(parts, parts.joinToString(" "))
        })
        // 2.0.8: LK-derived presets — tap to fill the box, then Run.
        // The full runnable list is on the Extras tab.
        card.addView(UiStyle.body(this, "Tap a preset to fill the box, then Run."))
        val rawRow1 = UiStyle.row(this)
        rawRow1.addView(UiStyle.gridButton(this, "erase …") { rawInput.setText("erase ") })
        rawRow1.addView(UiStyle.gridButton(this, "getvar all") { rawInput.setText("getvar all") })
        rawRow1.addView(UiStyle.gridButton(this, "reboot") { rawInput.setText("reboot") })
        card.addView(rawRow1)
        val rawRow2 = UiStyle.row(this)
        rawRow2.addView(UiStyle.gridButton(this, "reboot bootloader") { rawInput.setText("reboot bootloader") })
        rawRow2.addView(UiStyle.gridButton(this, "reboot recovery") { rawInput.setText("reboot recovery") })
        rawRow2.addView(UiStyle.gridButton(this, "continue") { rawInput.setText("continue") })
        card.addView(rawRow2)
        val rawRow3 = UiStyle.row(this)
        rawRow3.addView(UiStyle.gridButton(this, "set_active a") { rawInput.setText("set_active a") })
        rawRow3.addView(UiStyle.gridButton(this, "set_active b") { rawInput.setText("set_active b") })
        rawRow3.addView(UiStyle.gridButton(this, "oem hwid") { rawInput.setText("oem hwid") })
        card.addView(rawRow3)

        section(moreRoot, "Log")
        // 2.0.14: filter box — typing shows only matching lines
        // (case-insensitive); clearing restores the full log. The
        // buffer behind it always keeps everything (Copy/Save use it).
        logFilterInput = UiStyle.input(this, "Filter log")
        logFilterInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                logFilter = s?.toString()?.trim().orEmpty()
                refreshLogDisplay()
            }
        })
        card.addView(logFilterInput)
        logText = TextView(this).apply {
            text = ""
            setTextIsSelectable(true) // long-press to select + copy, no extra button needed
            setTextColor(UiStyle.LOG_TEXT)
            setBackgroundColor(UiStyle.LOG_BG)
            // 2.0.12: log is monospace (was Exo 2) — PC-style columns line up.
            typeface = android.graphics.Typeface.MONOSPACE
            // 2.0.14: size from Settings (S 11 / M 13 / L 15).
            textSize = logTextSizeSp(prefs.getString("log_text_size", "M") ?: "M")
            // 2.0.15: dp now (was raw 12px).
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        // 2.0.12: the log scrolls on its own. LogScrollView claims the
        // drag gesture on finger-down (see the class below) so the outer
        // tab ScrollView can't steal it — the old touch listener never
        // fired on ACTION_DOWN because the selectable logText consumed
        // the down event first, so dragging on the log scrolled the
        // whole tab instead and the log history was unreachable.
        // Height is dp now (was a raw 600px, ~200dp on a dense screen).
        logScroll = LogScrollView(this).apply {
            addView(logText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(360)
            )
        }
        card.addView(logScroll)
        logScroll.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            // 2.0.12 live tail (tail -f): disengage ONLY when the user
            // scrolls UP away from the bottom. Programmatic follow
            // scrolls move DOWN through positions that are not the
            // bottom yet — the old listener flipped follow OFF
            // mid-scroll, so tapping Follow moved the log once and
            // then stopped following (Kyle's bug). Scrolling back to
            // the bottom re-engages. "Near the bottom" counts (32 px).
            val atBottom = logText.bottom - (scrollY + logScroll.height) <= 32
            when {
                atBottom -> if (!followLog) {
                    followLog = true
                    followButton.text = "Follow log: ON"
                }
                scrollY < oldScrollY -> if (followLog) {
                    followLog = false
                    followButton.text = "Follow log: OFF"
                }
            }
        }
        val logRow = UiStyle.row(this)
        logRow.addView(UiStyle.rowButton(this, "Copy log") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("moto-flasher-log", logBufFull.toString()))
            toast("Log copied")
        })
        logRow.addView(UiStyle.rowButton(this, "Clear log") {
            logBuf.setLength(0)
            logBufFull.setLength(0)
            logLines = 0
            logText.text = ""
        })
        // 2.0.14: initial label follows the "Follow log at launch"
        // setting read at startup (followLog field).
        followButton = UiStyle.rowButton(this, if (followLog) "Follow log: ON" else "Follow log: OFF") {
            followLog = !followLog
            followButton.text = if (followLog) "Follow log: ON" else "Follow log: OFF"
            if (followLog) scrollLogToBottom()
        }
        logRow.addView(followButton)
        card.addView(logRow)
        // 2.0.13: save the full log to Download/MotoFlasher/logs/
        // (same publish path as the Val outputs).
        // 2.0.24: show/hide toggle for the log box (SunFlasher has
        // one; Kyle asked for it here). Copy/Clear stay in the row
        // above. Hiding only collapses the view — the buffer keeps
        // every line, and revealLog() unhides it.
        val logRow2 = UiStyle.row(this)
        logRow2.addView(UiStyle.rowButton(this, "Save log") { saveLog() })
        logToggleBtn = UiStyle.rowButton(this, "Hide log") {
            val hide = logScroll.visibility == View.VISIBLE
            logScroll.visibility = if (hide) View.GONE else View.VISIBLE
            logToggleBtn.text = if (hide) "Show log" else "Hide log"
            if (!hide && followLog) scrollLogToBottom()
        }
        logRow2.addView(logToggleBtn)
        card.addView(logRow2)
        logCard = card

        // 2.0.15: Info card (Kyle, 2026-11-27) — read-only note on
        // Magisk init_boot patching and vbmeta disabling.
        section(extrasRoot, "Info")
        card.addView(UiStyle.body(this, "Patching init_boot with Magisk? Use Magisk 26.2. Newer Magisk versions make an init_boot the bootloader rejects — you get code validation failure. Disabling vbmeta can also throw an offset error on Windows and in this app. It doesn't happen on Linux."))

        // 2.0.8: Extras tab — every command the Nevada LK answers,
        // pulled from the factory LK + the neon LK (identical tables).
        // Tap a command to run it against the Moto; output goes to the
        // log verbatim. Dangerous ones ask first.
        section(extrasRoot, "Extras")
        card.addView(UiStyle.body(this, "Experimental commands."))
        extrasArgInput = UiStyle.input(this, "argument")
        card.addView(extrasArgInput)
        // 2.0.10: gridButton — smaller text, equal-height cells, labels
        // wrap at spaces only. Long OEM names (MRDUMP_FALLOCATE etc.)
        // fit on one line now instead of breaking mid-word and clipping.
        fun extrasRow(first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>?) {
            val row = UiStyle.row(this)
            row.addView(UiStyle.gridButton(this, first.first, first.second))
            if (second != null) row.addView(UiStyle.gridButton(this, second.first, second.second))
            card.addView(row)
        }
        fun extrasRows(entries: List<Pair<String, () -> Unit>>) {
            var i = 0
            while (i < entries.size) {
                extrasRow(entries[i], entries.getOrNull(i + 1))
                i += 2
            }
        }
        // 2.0.15: quick actions — friendly versions of common raw
        // commands (same fastboot path; confirms on writes).
        card.addView(UiStyle.sectionTitle(this, "Quick actions"))
        extrasRows(listOf(
            "Disable verity" to { extrasDisableVerity() },
            "Battery" to { extrasBattery() },
            "Set active A" to { extrasSetActive("a") },
            "Set active B" to { extrasSetActive("b") },
            "Unlock ability" to { fbCmd(listOf("flashing", "get_unlock_ability"), "flashing get_unlock_ability") },
        ))
        // 2.0.15: reboot menu (the 2.0.12 false-failure fix in
        // Fastboot.run covers all of these).
        card.addView(UiStyle.sectionTitle(this, "Reboot"))
        extrasRows(listOf(
            "Reboot" to { fbCmd(listOf("reboot"), "reboot") },
            "Reboot bootloader" to { fbCmd(listOf("reboot", "bootloader"), "reboot bootloader") },
            "Reboot recovery" to { fbCmd(listOf("reboot", "recovery"), "reboot recovery") },
            "Reboot fastbootd" to { fbCmd(listOf("reboot", "fastboot"), "reboot fastboot") },
        ))
        card.addView(UiStyle.sectionTitle(this, "Fastboot"))
        val fbEntries = mutableListOf<Pair<String, () -> Unit>>()
        for (cmd in LK_FASTBOOT_CMDS) {
            when (cmd) {
                "flash" -> fbEntries.add("flash" to { extrasFlash() })
                "boot" -> fbEntries.add("boot" to { extrasBoot() })
                "getvar" -> fbEntries.add("getvar" to { extrasArgCmd(listOf("getvar"), "all") })
                "erase" -> fbEntries.add("erase" to { extrasArgCmd(listOf("erase"), null, dangerous = true) })
                "set_active" -> fbEntries.add("set_active" to { extrasArgCmd(listOf("set_active"), null) })
                "flashing" -> {
                    fbEntries.add("flashing unlock" to { extrasConfirmRun(listOf("flashing", "unlock"), "flashing unlock") })
                    fbEntries.add("flashing lock" to { extrasConfirmRun(listOf("flashing", "lock"), "flashing lock") })
                    fbEntries.add("flashing get_unlock_ability" to { fbCmd(listOf("flashing", "get_unlock_ability"), "flashing get_unlock_ability") })
                }
                else -> fbEntries.add(cmd to { fbCmd(listOf(cmd), cmd) })
            }
        }
        extrasRows(fbEntries)
        card.addView(UiStyle.sectionTitle(this, "OEM"))
        card.addView(UiStyle.body(this, "The argument box value is added to the command when needed."))
        extrasRows(LK_OEM_CMDS.map { sub -> "oem $sub" to { extrasOem(sub) } })
        card.addView(UiStyle.sectionTitle(this, "OEM (unproven)"))
        card.addView(UiStyle.body(this, "Found as strings only. They may not run."))
        extrasRows(LK_OEM_STRING_ONLY.map { sub -> "oem $sub" to { extrasOem(sub) } })
        card.addView(UiStyle.body(this, "download, partition, and super are not commands. super is a partition name."))

        // 2.0.8: theme picker — persisted, applied on next launch.
        section(moreRoot, "Theme")
        card.addView(UiStyle.body(this, "Pick a look."))
        val curTheme = prefs.getString("theme", "neon") ?: "neon"
        // 2.0.15: eight themes now — two rows of four so the labels
        // keep full width instead of squeezing into one row.
        // 2.0.17: themeButton (10sp, single-line) — the old 15sp row
        // buttons wrapped the labels mid-word ("BLOO DLIN E").
        for (chunk in UiStyle.THEMES.chunked(4)) {
            val themeRow = UiStyle.row(this)
            for (name in chunk) {
                val label = name.replaceFirstChar { it.uppercase() }
                val btn = UiStyle.themeButton(this, label, name == curTheme) { setTheme(name) }
                themeRow.addView(btn)
            }
            card.addView(themeRow)
        }

        // 2.0.14: Settings — persisted in SharedPreferences, applied
        // immediately where possible. Toggle state shows as a
        // solid (on) / dim (off) block, same language as the chips.
        section(moreRoot, "Settings")
        fun toggleRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
            val row = UiStyle.row(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val tv = UiStyle.body(this, label)
            tv.setPadding(0, 0, 0, 0)
            tv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            row.addView(tv)
            var state = initial
            val block = UiStyle.toggleBlock(this, state)
            row.addView(block)
            row.setOnClickListener {
                state = !state
                UiStyle.setToggleBlock(block, state)
                onChange(state)
            }
            return row
        }
        card.addView(toggleRow("Animations", UiStyle.animationsEnabled) { on ->
            UiStyle.animationsEnabled = on
            prefs.edit().putBoolean("animations", on).apply()
            applyAnimationsSetting()
            logLine("Animations ${if (on) "ON" else "OFF"}")
        })
        // 2.0.21: full-detail log (every tool line, Antumbra debug
        // output via RUST_LOG=debug). Default ON.
        card.addView(toggleRow("Verbose log", Penumbra.verboseLog) { on ->
            Penumbra.verboseLog = on
            prefs.edit().putBoolean("verbose_log", on).apply()
            logLine("Verbose log ${if (on) "ON" else "OFF"}")
        })
        // Log text size: S / M / L, applied live to the log view.
        val sizeRow = UiStyle.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val sizeLabel = UiStyle.body(this, "Log text size")
        sizeLabel.setPadding(0, 0, 0, 0)
        sizeLabel.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        sizeRow.addView(sizeLabel)
        var curSize = prefs.getString("log_text_size", "M") ?: "M"
        val sizeBlocks = mutableMapOf<String, TextView>()
        for (opt in listOf("S", "M", "L")) {
            val b = UiStyle.choiceBlock(this, opt, opt == curSize)
            b.setOnClickListener {
                curSize = opt
                prefs.edit().putString("log_text_size", opt).apply()
                logText.textSize = logTextSizeSp(opt)
                sizeBlocks.forEach { (k, v) -> UiStyle.setChoiceBlock(v, k == opt) }
                logLine("Log text size $opt")
            }
            sizeBlocks[opt] = b
            sizeRow.addView(b)
        }
        card.addView(sizeRow)
        card.addView(toggleRow("Follow log at launch", followLog) { on ->
            prefs.edit().putBoolean("follow_at_launch", on).apply()
            followLog = on
            followButton.text = if (on) "Follow log: ON" else "Follow log: OFF"
            if (on) scrollLogToBottom()
            logLine("Follow log at launch ${if (on) "ON" else "OFF"}")
        })
        card.addView(toggleRow("Keep screen on", prefs.getBoolean("keep_screen_on", false)) { on ->
            prefs.edit().putBoolean("keep_screen_on", on).apply()
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            logLine("Keep screen on ${if (on) "ON" else "OFF"}")
        })

        // About / Credits: short AGPL note — the app bundles the
        // Antumbra binary, so the app itself is AGPL-3.0.
        val aboutCard = UiStyle.card(this)
        aboutCard.addView(UiStyle.sectionTitle(this, "About / Credits"))
        aboutCard.addView(UiStyle.divider(this))
        aboutCard.addView(UiStyle.body(this, "Made with love by crabcakes97"))
        aboutCard.addView(TextView(this).apply {
            text = "github.com/crabcakes97"
            textSize = 14f
            setTextColor(UiStyle.MAGENTA)
            UiStyle.applyFont(this@MainActivity, this)
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            setPadding(0, 0, 0, dp(8))
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/crabcakes97")))
            }
        })
        aboutCard.addView(UiStyle.body(this, "BROM engine: Antumbra v2.0.0, Penumbra by Shomy (github.com/shomykohai/penumbra). AGPL-3.0."))
        aboutCard.addView(UiStyle.body(this, "liblk by R0rt1z2. Val Protocol by Maikyxd."))
        moreRoot.addView(aboutCard)

        // 2.0.24: theme-switch restore — land back on the tab (and
        // scroll spot) the user was on before recreate().
        if (pendingTab >= 0) {
            val restoreTab = pendingTab
            val restoreScroll = pendingScroll
            pendingTab = -1
            pendingScroll = 0
            if (restoreTab != TAB_HOME) {
                showTab(restoreTab)
                if (restoreScroll > 0) {
                    tabScrolls[restoreTab].post { tabScrolls[restoreTab].scrollTo(0, restoreScroll) }
                }
            }
        }

        // Startup checks on a background thread. 2.0.13: the STATUS
        // card shows the root line only (Kyle's order) — binary
        // install failures still go to the log so nothing is hidden.
        Thread {
            val installErr = if (!Fastboot.isInstalled(this)) Fastboot.install(this) else null
            val adbErr = if (!Adb.isInstalled(this)) Adb.install(this) else null
            val antumbraErr = if (!Penumbra.isInstalled(this)) Penumbra.install(this) else null
            if (installErr != null) logLine("fastboot install failed: $installErr")
            if (adbErr != null) logLine("adb install failed: $adbErr")
            if (antumbraErr != null) logLine("antumbra ${Penumbra.VERSION} install failed: $antumbraErr")
            rootOk = Fastboot.hasRoot { logLine(it) }
            runOnUiThread {
                statusText.text = "Root: ${if (rootOk) "YES" else "NO"}"
                statusText.setLed(if (rootOk) UiStyle.Status.OK else UiStyle.Status.FAIL)
                // 2.0.24: tools-ready line on Home.
                val toolsOk = installErr == null && adbErr == null && antumbraErr == null
                toolsText.text = "fastboot ${if (installErr == null) "ready" else "FAILED"} · " +
                    "adb ${if (adbErr == null) "ready" else "FAILED"} · " +
                    "antumbra ${if (antumbraErr == null) "ready" else "FAILED"}"
                toolsText.setLed(if (toolsOk) UiStyle.Status.OK else UiStyle.Status.FAIL)
                if (!rootOk) toast("No root. Flashing needs root.")
            }
        }.start()
        // 2.0.13: start the live device watcher (Home tab polls).
        startWatcher()
    }

    // ---------- helpers ----------

    // 2.0.8: the ONE way the log scrolls to the bottom. Double-posted:
    // the first post runs after layout, the second after any re-measure
    // the first one triggered — so the scroll lands on the true bottom
    // even when lines arrive in a burst. The old code posted once, which
    // could run before the TextView re-measured (one line short), and
    // when the More tab was hidden logText.bottom was 0, so the scroll
    // went nowhere and nothing re-scrolled on return. logLine, the
    // Follow button and showTab all funnel through here.
    private fun scrollLogToBottom() {
        // 2.0.12: re-check followLog inside the post — if the user
        // scrolled up after this was queued, the pending scroll must
        // not yank them back down. All callers already guard on
        // followLog (logLine, Follow button, showTab).
        logText.post {
            logText.post { if (followLog) logScroll.scrollTo(0, logText.bottom) }
        }
    }

    /** 2.0.13: write the full log to Download/MotoFlasher/logs/
     *  log-<yyyyMMdd-HHmmss>.txt via BromDownloads (MediaStore, root
     *  cp fallback) and log the path. The snapshot is taken on the
     *  UI thread, where logBuf is mutated. */
    private fun saveLog() {
        // 2.0.21: save the COMPLETE log (logBufFull), not the trimmed
        // on-screen window.
        val text = logBufFull.toString()
        if (text.isBlank()) { toast("Log is empty"); return }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val name = "log-$stamp.txt"
        Thread {
            val tmp = File(cacheDir, name)
            tmp.writeText(text)
            val published = BromDownloads.publish(this, tmp, "logs", name) { logLine(it) }
            if (published != null) {
                logLine("Log saved: ${published.absolutePath} (${published.length()} bytes)")
                runOnUiThread { toast("Log saved to Download/MotoFlasher/logs/") }
            } else {
                logLine("Log save failed: could not publish $name to Download/MotoFlasher/logs/")
                runOnUiThread { toast("Log save failed — see log") }
            }
        }.start()
    }

    /** 2.0.14: the log as displayed — full buffer, or only the
     *  lines matching the filter (case-insensitive). The buffer
     *  itself always keeps everything (Copy/Save use it raw). */
    private fun filteredLog(): String {
        val all = logBuf.toString()
        if (logFilter.isEmpty()) return all
        val kept = all.split('\n').filter { it.contains(logFilter, ignoreCase = true) }
        return if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n"
    }

    /** 2.0.14: rebuild the log view from the buffer (filter changed). */
    private fun refreshLogDisplay() {
        logText.text = filteredLog()
        if (followLog) scrollLogToBottom()
    }

    /** 2.0.14: log text size picks (Settings): S 11 / M 13 / L 15. */
    private fun logTextSizeSp(pick: String): Float = when (pick) {
        "S" -> 11f
        "L" -> 15f
        else -> 13f
    }

    private fun logLine(s: String) {
        runOnUiThread {
            val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            val line = "[$ts] $s\n"
            logBuf.append(line)
            logBufFull.append(line)
            logLines++
            if (logLines > 2000) {
                // Long run (super = hundreds of lines): drop the oldest 500
                // lines so the log view doesn't grow forever. Rare rebuild;
                // normal lines only append, so the screen never re-lays out.
                var cut = 0
                repeat(500) { cut = logBuf.indexOf('\n', cut) + 1 }
                logBuf.delete(0, cut)
                logLines -= 500
                // 2.0.14: rebuild honors the filter.
                logText.text = filteredLog()
            } else if (logFilter.isEmpty() || line.contains(logFilter, ignoreCase = true)) {
                // 2.0.14: with a filter active, only matching new
                // lines appear; the buffer above keeps them all.
                logText.append(line)
            }
            // scrollTo moves ONLY the log's own scroll position. The old code
            // used fullScroll(FOCUS_DOWN), which requests focus on the bottom
            // view — that focus request bubbled up and yanked the whole screen
            // around on every line. And only follow when the user is already
            // at the bottom: if they scrolled up to read, the log stays put.
            // 2.0.8: scrollLogToBottom() (double-post) — see above.
            if (followLog) scrollLogToBottom()
        }
    }

    /** The log's own ScrollView, nested inside the More tab's
     *  ScrollView. On finger-down it tells every parent to keep hands
     *  off the gesture, so a drag that starts on the log scrolls the
     *  log itself; the flag resets on the next gesture, so the tab
     *  scrolls normally again everywhere else. Follow-log auto-scroll
     *  (scrollLogToBottom) is programmatic and unaffected. */
    private class LogScrollView(ctx: Context) : ScrollView(ctx) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            return super.onInterceptTouchEvent(ev)
        }
    }

    /** Line-buffered sink: accumulates bytes, emits one complete line
     *  per '\n'. Streams valproto's println output into the app log
     *  live, the way the PC tool prints to a terminal. */
    private class ValLineSink(private val emit: (String) -> Unit) : OutputStream() {
        private val buf = ByteArrayOutputStream()
        @Synchronized override fun write(b: Int) {
            when (b) {
                '\n'.code -> flushLine()
                '\r'.code -> Unit
                else -> buf.write(b)
            }
        }
        @Synchronized override fun write(b: ByteArray, off: Int, len: Int) {
            for (i in off until off + len) write(b[i].toInt())
        }
        @Synchronized fun flushLine() {
            if (buf.size() > 0) {
                emit(String(buf.toByteArray(), Charsets.UTF_8))
                buf.reset()
            }
        }
        @Synchronized override fun close() = flushLine()
    }

    /** Run [block] with System.out/System.err redirected into the app
     *  log, line by line, prefixed VAL: / VAL ERR:. Restores the real
     *  streams in finally. logLine only posts to the UI (never prints),
     *  so there is no feedback loop. Keep the window tight: the redirect
     *  is process-global. */
    private fun <T> captureValOutput(block: () -> T): T {
        val origOut = System.out
        val origErr = System.err
        val outSink = ValLineSink { line -> logLine("VAL: $line") }
        val errSink = ValLineSink { line -> logLine("VAL ERR: $line") }
        val outPs = PrintStream(outSink, true, "UTF-8")
        val errPs = PrintStream(errSink, true, "UTF-8")
        System.setOut(outPs)
        System.setErr(errPs)
        try {
            return block()
        } finally {
            // Flush the PrintStreams first: anything printed without a
            // newline sits in their internal buffer, not the sink —
            // without this it would vanish when the streams restore.
            outPs.flush()
            errPs.flush()
            outSink.flushLine()
            errSink.flushLine()
            System.setOut(origOut)
            System.setErr(origErr)
        }
    }

    // 1.1.15: bring the log box on screen (called when a long BROM run
    // starts, so the log scrolls live in front of the user instead of
    // sitting below the fold). 2.0.1: the log lives on the More tab, so
    // switch there first, then scroll the More tab to the log card.
    // The inner log follow logic above is untouched, so a user who
    // scrolled the log up to read is not yanked — revealLog runs once
    // at run start, not per line.
    private fun revealLog() {
        runOnUiThread {
            // 2.0.24: unhide the log box if the show/hide toggle
            // collapsed it — a run starting means the log matters.
            if (::logScroll.isInitialized && logScroll.visibility != View.VISIBLE) {
                logScroll.visibility = View.VISIBLE
                if (::logToggleBtn.isInitialized) logToggleBtn.text = "Hide log"
            }
            showTab(TAB_MORE)
            moreScroll.post { moreScroll.scrollTo(0, logCard.top) }
        }
    }

    /** 2.0.1: switch the visible tab (only one tab ScrollView shows).
     *  2.0.13: the incoming tab fades/slides in (~150ms) and the
     *  tab-bound pulses are refreshed (hidden tabs stop pulsing).
     *  2.0.14: the incoming tab's cards fade/slide in with a short
     *  stagger (~40ms apart, ~200ms each); all of it gated on the
     *  Animations setting. */
    private fun showTab(index: Int) {
        currentTab = index
        tabScrolls.forEachIndexed { i, scroll ->
            scroll.visibility = if (i == index) View.VISIBLE else View.GONE
            if (i != index) settleCards(scroll)
        }
        tabBar.select(index)
        val incoming = tabScrolls[index]
        incoming.animate().cancel()
        if (UiStyle.animationsEnabled) {
            incoming.alpha = 0f
            incoming.translationY = dp(12).toFloat()
            incoming.animate().alpha(1f).translationY(0f).setDuration(150).start()
            animateCardEntrance(incoming)
        } else {
            incoming.alpha = 1f
            incoming.translationY = 0f
            settleCards(incoming)
        }
        refreshPulses()
        // 2.0.18: REC pulses run only while the ADB tab is visible
        // (the streams themselves keep going either way).
        updateRecUi()
        // 2.0.8: switching back to the log tab re-scrolls to the bottom
        // when follow is on — lines logged while the tab was hidden
        // never scrolled (the view was GONE, bottom was 0).
        if (index == TAB_MORE && followLog) scrollLogToBottom()
    }

    /** 2.0.14: cancel card animations in a tab and settle every
     *  card to full opacity / no offset (hidden tabs, animations off). */
    private fun settleCards(scroll: ScrollView) {
        val root = scroll.getChildAt(0) as? LinearLayout ?: return
        for (i in 0 until root.childCount) {
            val c = root.getChildAt(i)
            c.animate().cancel()
            c.alpha = 1f
            c.translationY = 0f
        }
    }

    /** 2.0.14: card entrance — each card fades/slides in, staggered
     *  ~40ms apart, ~200ms each. UI thread only; purely visual. */
    private fun animateCardEntrance(scroll: ScrollView) {
        val root = scroll.getChildAt(0) as? LinearLayout ?: return
        for (i in 0 until root.childCount) {
            val c = root.getChildAt(i)
            c.animate().cancel()
            c.alpha = 0f
            c.translationY = dp(16).toFloat()
            c.animate().alpha(1f).translationY(0f)
                .setStartDelay(i * 40L).setDuration(200).start()
        }
    }

    private fun toast(s: String) {
        runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
    }

    /** Gate for anything that writes to the target. Returns true if allowed. */
    private fun writeGate(): Boolean {
        if (!Fastboot.isInstalled(this)) {
            toast("fastboot binary not installed")
            return false
        }
        // 1.1.19: rootOk is only checked once at startup and cached. If that
        // check ran before root was ready/granted, it stays false all session
        // even though the user has root NOW. Re-check fresh here when the
        // cached value says no root, so a stale startup check can't block
        // flashing. (su -c id is fast once root is granted.)
        if (!rootOk) {
            rootOk = Fastboot.hasRoot { logLine(it) }
            if (rootOk) {
                statusText.text = "Root: YES"
                statusText.setLed(UiStyle.Status.OK)
                logLine("Root re-check passed — flashing allowed")
            }
        }
        if (!rootOk) {
            toast("No root. Get temp root first.")
            logLine("BLOCKED: no root on the host phone (flashing needs root)")
            return false
        }
        // 2.0.2: the 30% host-battery gate is REMOVED (Kyle's order). The
        // BROM half already had no battery check (1.1.11); now the
        // fastboot half doesn't either — flashing is never blocked on
        // host battery level. The battery % is no longer read at all.
        return true
    }

    private fun acquireWake() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MotoFlasher:flash").apply {
            acquire(30 * 60 * 1000L)
        }
        // 2.0.13: every wake-locked run is an operation (flash-all,
        // single flash, disable-verity, BROM writes) — count it so
        // the progress strip and pulses cover them all.
        opStarted()
    }

    private fun releaseWake() {
        try { wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        opFinished(null)
    }

    // ---------- 2.0.13: operation tracking + animations ----------

    /** An operation started. First one in shows the progress strip
     *  (indeterminate; flash-all switches it to determinate), starts
     *  the header bolt glow and the status LED pulse. UI work is
     *  posted — callers run on background threads. */
    private fun opStarted() {
        if (opCount.incrementAndGet() == 1) {
            runOnUiThread {
                progressStrip.showIndeterminate()
                startBoltPulse()
                // 2.0.14: clear the old verdict mark; start the
                // active-card shimmer for this operation.
                statusMark.clear()
                startShimmer()
                refreshPulses()
            }
        }
    }

    /** An operation finished. Last one out hides the strip, stops
     *  the pulses, and (when the caller knows the verdict) flashes
     *  the screen edge green or red. [success] null = no flash. */
    private fun opFinished(success: Boolean?) {
        if (opCount.decrementAndGet() <= 0) {
            opCount.set(0)
            runOnUiThread {
                progressStrip.hide()
                stopBoltPulse()
                // 2.0.14: shimmer stops with the operation; the
                // verdict mark strokes in next to the status line
                // (only when a verdict actually reached us — BROM
                // writes pass null and get no mark, never a fake one).
                stopShimmer()
                refreshPulses()
                if (success != null) {
                    edgeFlash.flash(if (success) UiStyle.GREEN else UiStyle.RED)
                    statusMark.show(success)
                }
            }
        }
    }

    /** 2.0.14: apply the Animations setting to everything already
     *  running. OFF: stop every pulse/shimmer/glow and settle views
     *  to their static state (the progress strip re-shows static).
     *  ON: resume the tab-bound pulses for the current state. */
    private fun applyAnimationsSetting() {
        runOnUiThread {
            if (!UiStyle.animationsEnabled) {
                stopBoltPulse()
                stopShimmer()
                UiStyle.stopLedPulse(statusText)
                UiStyle.stopLedPulse(deviceText)
                valChipPulse?.cancel()
                valChipPulse = null
                for (chip in valChips) chip.alpha = 1f
                UiStyle.cancelChipFades()
                flashAllTick?.cancel()
                flashAllTick = null
                for (scroll in tabScrolls) settleCards(scroll)
                // 2.0.18: button pulses + REC pulses settle too;
                // the shutter overlay never lingers.
                for ((v, a) in buttonPulses) { a.cancel(); v.alpha = 1f }
                buttonPulses.clear()
                logcatPulse?.cancel()
                logcatPulse = null
                recordPulse?.cancel()
                recordPulse = null
                if (::logcatRecDot.isInitialized) logcatRecDot.alpha = 1f
                if (::recordRecDot.isInitialized) recordRecDot.alpha = 1f
                if (::flashOverlay.isInitialized) {
                    flashOverlay.animate().cancel()
                    flashOverlay.alpha = 0f
                }
                // Strip stays visible, static — unless flash-all's
                // determinate fill is the one showing.
                if (opCount.get() > 0 && !flashAllRunning) progressStrip.showIndeterminate()
            } else {
                if (opCount.get() > 0) {
                    if (!flashAllRunning) progressStrip.showIndeterminate()
                    startBoltPulse()
                    startShimmer()
                }
                refreshPulses()
                // 2.0.18: REC pulses resume for live streams.
                updateRecUi()
            }
        }
    }

    // ---------- 2.0.14: active-card shimmer ----------

    /** While an operation runs, a subtle accent sweep travels along
     *  the active card's top border (the last card the user touched).
     *  UI thread only; stops with the operation. */
    private fun startShimmer() {
        stopShimmer()
        if (!UiStyle.animationsEnabled) return
        shimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val panel = activeCard?.background as? UiStyle.PanelDrawable
                panel?.shimmerPhase = it.animatedValue as Float
            }
            start()
        }
    }

    private fun stopShimmer() {
        shimmerAnimator?.cancel()
        shimmerAnimator = null
        (activeCard?.background as? UiStyle.PanelDrawable)?.shimmerPhase = -1f
    }

    /** Track the last card touched so the shimmer knows where to
     *  sweep. Cards are the direct children of the visible tab root. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            findCardAt(ev.x, ev.y)?.let { card ->
                if (card !== activeCard) {
                    (activeCard?.background as? UiStyle.PanelDrawable)?.shimmerPhase = -1f
                    activeCard = card
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun findCardAt(x: Float, y: Float): View? {
        val root = tabScrolls.getOrNull(currentTab)?.getChildAt(0) as? LinearLayout ?: return null
        val loc = IntArray(2)
        for (i in 0 until root.childCount) {
            val c = root.getChildAt(i)
            if (c.background !is UiStyle.PanelDrawable) continue
            c.getLocationInWindow(loc)
            if (x >= loc[0] && x <= loc[0] + c.width && y >= loc[1] && y <= loc[1] + c.height) {
                return c
            }
        }
        return null
    }

    /** Subtle glow pulse on the header bolt while an operation runs
     *  (alpha 0.55..1.0, ~900ms each way). Never runs idle. */
    private fun startBoltPulse() {
        stopBoltPulse()
        // 2.0.14: animations OFF — bolt stays solid.
        if (!UiStyle.animationsEnabled) return
        boltPulse = ValueAnimator.ofFloat(0.55f, 1f).apply {
            duration = 900
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { boltView.alpha = it.animatedValue as Float }
            start()
        }
    }

    private fun stopBoltPulse() {
        boltPulse?.cancel()
        boltPulse = null
        if (::boltView.isInitialized) boltView.alpha = 1f
    }

    /** Start/stop the tab-bound pulses for the current state:
     *  status LED pulses while an operation runs on Home; the Val
     *  active-step chip pulses while the Val tab is visible.
     *  Everything else stays solid. Called on tab switch and on
     *  operation start/finish. */
    private fun refreshPulses() {
        if (opCount.get() > 0 && currentTab == TAB_HOME) {
            UiStyle.startLedPulse(statusText)
        } else {
            UiStyle.stopLedPulse(statusText)
        }
        refreshValChipPulse()
    }

    /** Pulse the Val flow's active step chip (alpha 0.6..1.0) while
     *  the Val tab is visible; solid otherwise. */
    private fun refreshValChipPulse() {
        valChipPulse?.cancel()
        valChipPulse = null
        for (chip in valChips) chip.alpha = 1f
        // 2.0.14: animations OFF — chips stay solid.
        if (!UiStyle.animationsEnabled) return
        if (currentTab != TAB_VAL) return
        val chip = valChips.getOrNull(valActiveChip) ?: return
        valChipPulse = ValueAnimator.ofFloat(0.6f, 1f).apply {
            duration = 800
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { chip.alpha = it.animatedValue as Float }
            start()
        }
    }

    /** Run a fastboot command on a background thread, logging output. */
    private fun fbCmd(args: List<String>, label: String) {
        if (!Fastboot.isInstalled(this)) { toast("fastboot binary not installed"); return }
        logLine("$ fastboot ${args.joinToString(" ")}")
        opStarted()
        Thread {
            val r = Fastboot.run(this, args) { logLine(it) }
            runOnUiThread {
                logLine(if (r.ok) "OK: $label" else "FAILED: $label (exit ${r.exitCode})")
                toast(if (r.ok) "$label: OK" else "$label: FAILED")
            }
            opFinished(r.ok)
        }.start()
    }

    // ---------- device ----------

    private fun refreshDevices() {
        if (!Fastboot.isInstalled(this)) { toast("fastboot binary not installed"); return }
        logLine("$ fastboot devices")
        opStarted()
        Thread {
            val r = Fastboot.run(this, listOf("devices")) { logLine(it) }
            runOnUiThread {
                deviceText.text = if (r.output.isBlank()) "No fastboot device.\nPlug in over OTG and put the phone in fastboot mode."
                    else "fastboot devices:\n${r.output}"
                deviceText.setLed(if (r.output.isBlank()) UiStyle.Status.FAIL else UiStyle.Status.OK)
            }
            opFinished(null)
        }.start()
    }

    private fun getvarAll() {
        if (!Fastboot.isInstalled(this)) { toast("fastboot binary not installed"); return }
        logLine("$ fastboot getvar all")
        opStarted()
        Thread {
            val r = Fastboot.run(this, listOf("getvar", "all")) { logLine(it) }
            runOnUiThread { deviceText.text = r.output.ifBlank { "(no output)" }; deviceText.setLed(UiStyle.Status.INFO) }
            opFinished(null)
        }.start()
    }

    // ---------- 2.0.13: live device watcher (Home) ----------

    private fun startWatcher() {
        if (watcherRunning) return
        watcherRunning = true
        watcherHandler.post(watcherTick)
    }

    private fun stopWatcher() {
        watcherRunning = false
        watcherHandler.removeCallbacks(watcherTick)
    }

    /** One quiet poll. Skips unless Home is showing, no operation
     *  is running, and no BROM session is active — the watcher must
     *  never fight an operation for the USB device. Logs only on
     *  connect/disconnect; the DEVICE card updates only on change,
     *  so a manual Getvar all readout is not clobbered. */
    private fun watcherPoll() {
        if (currentTab != TAB_HOME) return
        if (opCount.get() > 0) return
        if (::bromUi.isInitialized && bromUi.isBusy()) return
        if (!Fastboot.isInstalled(this)) return
        Thread {
            val r = Fastboot.run(this, listOf("devices")) {}
            val serial = r.output.lines().firstNotNullOfOrNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2 && parts[1] == "fastboot") parts[0] else null
            }
            if (serial == lastSerial) return@Thread
            lastSerial = serial
            if (serial == null) {
                logLine("Device disconnected")
                runOnUiThread {
                    deviceText.text = "No device"
                    deviceText.setLed(UiStyle.Status.INFO)
                }
                return@Thread
            }
            logLine("Device connected: $serial (fastboot)")
            // Slot + lock state, fetched once per serial and cached.
            val info = deviceInfoCache[serial] ?: run {
                val slot = getvarQuiet("current-slot")
                val unlocked = getvarQuiet("unlocked")
                Pair(slot, unlocked).also { deviceInfoCache[serial] = it }
            }
            runOnUiThread {
                val detail = buildString {
                    if (info.first.isNotEmpty()) append("Slot: ${info.first}")
                    if (info.second.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append("Unlocked: ${info.second}")
                    }
                    // 2.0.15: battery voltage from the Extras Battery
                    // button, shown only once a real value was read.
                    if (lastBatteryVoltage.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append("Battery: $lastBatteryVoltage")
                    }
                }
                deviceText.text = if (detail.isEmpty()) "$serial — fastboot" else "$serial — fastboot\n$detail"
                deviceText.setLed(UiStyle.Status.OK)
                UiStyle.pulseLedOnce(deviceText)
                UiStyle.glowCardBorder(deviceCard)
            }
        }.start()
    }

    /** Quiet single getvar read for the watcher (no log output). */
    private fun getvarQuiet(name: String): String {
        val r = Fastboot.run(this, listOf("getvar", name)) {}
        return Regex("$name:\\s*(\\S+)", RegexOption.IGNORE_CASE)
            .find(r.output)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    // ---------- file picking ----------

    private fun pickFile(req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, req)
    }

    private fun pickFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(i, REQ_FOLDER)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (::bromUi.isInitialized && bromUi.onActivityResult(requestCode, resultCode, data)) return
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            REQ_SINGLE_IMG -> {
                singleImgUri = uri
                singleImgName = displayName(uri)
                toast("Picked: $singleImgName")
                logLine("Picked single image: $singleImgName")
                logPickedFileDetail("single image", uri)
                val pending = pendingPartition
                if (pending != null) {
                    pendingPartition = null
                    val applySlot = pendingApplySlot
                    pendingApplySlot = true
                    partInput.setText(pending)
                    val effPending = if (applySlot) slotPartition(pending) else pending
                    logLine("Quick flash: $singleImgName to $effPending")
                    flashSingle(applySlot)
                }
            }
            REQ_TWRP_IMG -> {
                twrpImgUri = uri
                twrpImgName = displayName(uri)
                toast("Picked TWRP: $twrpImgName (target: $twrpTarget)")
                logLine("Picked TWRP image: $twrpImgName (target: $twrpTarget)")
                logPickedFileDetail("TWRP image", uri)
            }
            REQ_LK_FILE -> {
                lkFileUri = uri
                lkFileName = displayName(uri)
                lkExtracted = null
                toast("Picked LK file: $lkFileName")
                logLine("Picked LK file: $lkFileName")
                logPickedFileDetail("LK file", uri)
                analyzeLkFile()
            }
            REQ_BOOT_IMG -> {
                bootImgUri = uri
                bootImgName = displayName(uri)
                toast("Picked boot image: $bootImgName")
                logLine("Picked boot image: $bootImgName")
                logPickedFileDetail("boot image", uri)
                // 2.0.8: Extras `boot` boots the picked image right away.
                if (pendingExtrasBoot) {
                    pendingExtrasBoot = false
                    bootImage()
                }
            }
            REQ_CUSTOM_KEY -> {
                customKeyUri = uri
                customKeyName = displayName(uri)
                toast("Picked custom key: $customKeyName")
                logLine("Picked custom key: $customKeyName")
                logPickedFileDetail("custom key", uri)
            }
            REQ_BOOT_INSPECT -> inspectBootImage(uri)
            REQ_VAL_VERIFY -> verifyPickedImage(uri)
            REQ_VBMETA_IMG -> {
                logLine("Picked vbmeta image: ${displayName(uri)}")
                logPickedFileDetail("vbmeta image", uri)
                disableVerityFlash(uri)
            }
            // 2.0.18: ADB toolbox pickers — confirm (name + size)
            // first, then the operation runs.
            REQ_ADB_INSTALL -> {
                val name = displayName(uri)
                val size = fileSize(uri)
                logLine("Picked APK to install: $name")
                logPickedFileDetail("APK to install", uri)
                confirm("Install $name?",
                    "File: $name\nSize: ${size?.let { "$it bytes" } ?: "unknown"}\n\nCommand: adb install -r") {
                    installApk(uri)
                }
            }
            REQ_ADB_SIDELOAD -> {
                val name = displayName(uri)
                val size = fileSize(uri)
                logLine("Picked ZIP to sideload: $name")
                logPickedFileDetail("ZIP to sideload", uri)
                confirm("Sideload ZIP?",
                    "Sideload this ZIP? The phone must be in recovery sideload mode.\n\nFile: $name\nSize: ${size?.let { "$it bytes" } ?: "unknown"}") {
                    sideloadZip(uri)
                }
            }
            REQ_ADB_PUSH -> {
                val name = displayName(uri)
                val size = fileSize(uri)
                logLine("Picked file to push: $name")
                logPickedFileDetail("file to push", uri)
                confirm("Push $name?",
                    "File: $name\nSize: ${size?.let { "$it bytes" } ?: "unknown"}\n\nCommand: adb push to /sdcard/Download/") {
                    pushFile(uri)
                }
            }
            REQ_FOLDER -> {
                folderUri = uri
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {}
                loadFolder(uri)
            }
        }
    }

    private fun displayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf("_display_name"), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else uri.lastPathSegment ?: "file"
            } ?: (uri.lastPathSegment ?: "file")
        } catch (_: Exception) {
            uri.lastPathSegment ?: "file"
        }
    }

    /** 2.0.13: inspect a picked boot image. Reads only the first
     *  64 KB (every header fits well inside that) plus the file
     *  size, parses with BootImage, logs and displays the facts.
     *  Read-only — nothing is copied for flashing or written. */
    private fun inspectBootImage(uri: Uri) {
        val name = displayName(uri)
        logLine("Inspect boot image: $name")
        Thread {
            val head = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(65536)
                    var total = 0
                    while (total < buf.size) {
                        val n = input.read(buf, total, buf.size - total)
                        if (n < 0) break
                        total += n
                    }
                    buf.copyOf(total)
                }
            } catch (e: Exception) {
                logLine("ERROR reading $name: ${e.message}")
                runOnUiThread {
                    inspectText.text = "Could not read $name: ${e.message}"
                    inspectText.setLed(UiStyle.Status.FAIL)
                }
                return@Thread
            }
            if (head == null) {
                logLine("ERROR reading $name: could not open the file")
                runOnUiThread {
                    inspectText.text = "Could not open $name."
                    inspectText.setLed(UiStyle.Status.FAIL)
                }
                return@Thread
            }
            val size = fileSize(uri) ?: head.size.toLong()
            val info = BootImage.inspect(head, size)
            logLine("Boot image inspection ($name):")
            for (line in info.lines) logLine("  $line")
            runOnUiThread {
                inspectText.text = info.lines.joinToString("\n")
                inspectText.setLed(if (info.isBoot) UiStyle.Status.OK else UiStyle.Status.FAIL)
            }
        }.start()
    }

    /** 2.0.19: standalone Val verify — run the verify_mtk_image.py port
     *  (ValVerify) over every signed subimage in the picked file and log
     *  the full result, same lines as a PC run. Read-only. */
    private fun verifyPickedImage(uri: Uri) {
        val name = displayName(uri)
        logLine("Verify image: $name")
        Thread {
            val bytes = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                logLine("ERROR reading $name: ${e.message}")
                runOnUiThread { toast("Could not read $name — see log") }
                return@Thread
            }
            if (bytes == null) {
                logLine("ERROR reading $name: could not open the file")
                runOnUiThread { toast("Could not open $name") }
                return@Thread
            }
            if (bytes.size > 64 * 1024 * 1024) {
                logLine("ERROR: $name is ${bytes.size} bytes — too big to verify in-app")
                runOnUiThread { toast("File too big to verify in-app") }
                return@Thread
            }
            logLine("+ verify_mtk_image $name")
            // 2.0.25: wrapped — a verifier throw on a malformed
            // image used to force-close the app from this thread.
            val result = try {
                ValVerify.verify(bytes, all = true)
            } catch (e: Exception) {
                logLine("ERROR verifying $name: ${e.message}")
                runOnUiThread { toast("Verify failed — see log") }
                return@Thread
            }
            for (line in result.lines) logLine("VERIFY: $line")
            runOnUiThread {
                toast(if (result.valid) "Verify: $name VALID" else "Verify: $name INVALID — see log")
            }
        }.start()
    }

    /** File size behind a SAF Uri, or null when the provider does
     *  not report one. */
    private fun fileSize(uri: Uri): Long? {
        return try {
            contentResolver.query(uri, arrayOf("_size"), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 2.0.21: log a picked file in full — name, size, SHA-256 — on a
     * background thread (the hash reads the whole file). The pick
     * branches already log the name right away; this adds the detail
     * line after, PC-style.
     */
    private fun logPickedFileDetail(kind: String, uri: Uri) {
        val name = displayName(uri)
        Thread {
            try {
                var size = 0L
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(65536)
                    var n: Int
                    while (input.read(buf).also { n = it } > 0) {
                        digest.update(buf, 0, n)
                        size += n
                    }
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                logLine("Picked $kind: $name ($size bytes, sha256=$sha)")
            } catch (e: Exception) {
                logLine("Picked $kind: $name (size/SHA read failed: ${e.message})")
            }
        }.start()
    }

    /** Copy a SAF Uri into our cache dir so the fastboot binary gets a real path. Returns the file + sha256. */
    private fun stageFile(uri: Uri, name: String): Pair<File, String>? {
        return try {
            val out = File(cacheDir, "stage-$name")
            contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            Pair(out, Fastboot.sha256(out))
        } catch (e: Exception) {
            logLine("ERROR staging $name: ${e.message}")
            null
        }
    }

    // ---------- single flash / boot / erase ----------

    // 2.0.1: every confirm is the themed dialog — dark violet card,
    // rainbow title, Exo 2, magenta Yes / ghost Cancel.
    private fun confirm(title: String, message: String, onYes: () -> Unit) {
        UiStyle.styledDialog(this, title, message, "Confirm", "Cancel", onYes)
    }

    /** 2.0.14: confirm from a background thread — shows the dialog
     *  on the UI thread and blocks until the user answers (any
     *  dismissal counts as "no"). Used by the size check and the
     *  auto-backup failure path inside the flash thread. */
    private fun confirmBlocking(title: String, message: String): Boolean {
        val latch = CountDownLatch(1)
        val answer = java.util.concurrent.atomic.AtomicBoolean(false)
        runOnUiThread {
            UiStyle.styledDialog(this, title, message, "Flash anyway", "Cancel",
                onYes = { answer.set(true); latch.countDown() },
                onNo = { answer.set(false); latch.countDown() })
        }
        latch.await()
        return answer.get()
    }

    /** 2.0.14: partition size from the bootloader
     *  (`getvar partition-size:<part>`, hex). Null when the getvar
     *  fails or returns nothing parseable — callers then proceed
     *  without any dialog (a failed check never blocks a flash). */
    private fun partitionSize(part: String): Long? {
        val r = Fastboot.run(this, listOf("getvar", "partition-size:$part")) { logLine(it) }
        val m = Regex(
            "partition-size:[^:\\s]+:\\s*(0x[0-9a-fA-F]+|\\d+)",
            RegexOption.IGNORE_CASE,
        ).find(r.output) ?: return null
        val raw = m.groupValues[1]
        return try {
            if (raw.startsWith("0x", ignoreCase = true)) raw.substring(2).toLong(16) else raw.toLong()
        } catch (_: Exception) {
            null
        }
    }

    private fun flashSingle(applySlot: Boolean = true) {
        val uri = singleImgUri ?: run { toast("Pick an image file first"); return }
        val part = partInput.text.toString().trim()
        if (part.isEmpty()) { toast("Type the partition name first"); return }
        if (part == "preloader") {
            toast("fastboot cannot flash the preloader. Use BROM.")
            return
        }
        if (!writeGate()) return
        // 2.0.12: the confirm shows the EFFECTIVE partition (slot
        // suffix applied) so the target is visible before confirming.
        val effPart = if (applySlot) slotPartition(part) else part
        Thread {
            val staged = stageFile(uri, singleImgName ?: "image.img") ?: run {
                runOnUiThread { toast("Could not copy the image file") }
                return@Thread
            }
            val (file, sha) = staged
            runOnUiThread {
                confirm(
                    "Flash $effPart?",
                    "Command: fastboot flash $effPart ${file.name}\n" +
                        "Size: ${file.length()} bytes\nSHA-256: $sha\n\n" +
                        "There is no backup. This overwrites the partition. Make sure the image is for this phone.",
                ) { runFlashSteps(listOf(Triple("flash", part, file)), applySlot) }
            }
        }.start()
    }

    private fun bootImage() {
        val uri = bootImgUri ?: run { toast("Pick an image to boot first"); return }
        if (!writeGate()) return
        Thread {
            val staged = stageFile(uri, bootImgName ?: "boot.img") ?: run {
                runOnUiThread { toast("Could not copy the image file") }
                return@Thread
            }
            val (file, _) = staged
            runOnUiThread {
                confirm("Boot ${file.name} without flashing?",
                    "Command: fastboot boot ${file.name}\nSize: ${file.length()} bytes\n\nWrites nothing.") {
                    fbCmd(listOf("boot", file.absolutePath), "boot ${file.name}")
                }
            }
        }.start()
    }

    private fun erasePart() {
        val part = partInput.text.toString().trim()
        if (part.isEmpty()) { toast("Type the partition name first"); return }
        if (!writeGate()) return
        // 2.0.13: erase honors the slot picker like flash does — the
        // confirm and the command use the effective name.
        val effPart = slotPartition(part)
        if (effPart != part) logLine("slot ${slotLabel()}: $part becomes $effPart")
        confirm("Erase $effPart?",
            "Command: fastboot erase $effPart\n\nThis wipes the partition. There is no undo.") {
            fbCmd(listOf("erase", effPart), "erase $effPart")
        }
    }

    // ---------- bootloader unlock + custom key ----------

    private fun bootloaderStatus() {
        if (!Fastboot.isInstalled(this)) { toast("fastboot binary not installed"); return }
        logLine("$ fastboot oem device-info")
        opStarted()
        Thread {
            val r = Fastboot.run(this, listOf("oem", "device-info")) { logLine(it) }
            runOnUiThread {
                deviceText.text = ("Bootloader status:\n" + r.output)
                deviceText.setLed(UiStyle.Status.INFO)
            }
            opFinished(null)
        }.start()
    }

    private fun unlockWithKey() {
        val key = unlockKeyInput.text.toString().trim()
        if (key.isEmpty()) { toast("Paste the Motorola unlock key first"); return }
        if (!writeGate()) return
        confirm("Unlock the bootloader?",
            "Command: fastboot oem unlock $key\n\n" +
                "Unlocking wipes the phone. All user data is erased. Make sure the key is for this phone.") {
            fbCmd(listOf("oem", "unlock", key), "oem unlock")
        }
    }

    private fun relock() {
        if (!writeGate()) return
        confirm("Relock the bootloader?",
            "Command: fastboot oem lock\n\n" +
                "Relocking with custom images can brick the phone. Use stock images only.") {
            fbCmd(listOf("oem", "lock"), "oem lock")
        }
    }

    private fun flashCustomKey() {
        val uri = customKeyUri ?: run { toast("Pick a custom key file first"); return }
        if (!writeGate()) return
        Thread {
            val staged = stageFile(uri, customKeyName ?: "custom_key") ?: run {
                runOnUiThread { toast("Could not copy the key file") }
                return@Thread
            }
            val (file, sha) = staged
            runOnUiThread {
                confirm(
                    "Flash custom AVB key?",
                    "Command: fastboot flash avb_custom_key ${file.name}\n" +
                        "Size: ${file.length()} bytes\nSHA-256: $sha\n\n" +
                        "Installs your key as a trusted AVB key.",
                ) { runFlashSteps(listOf(Triple("flash", "avb_custom_key", file))) }
            }
        }.start()
    }

    private fun eraseCustomKey() {
        if (!writeGate()) return
        // 2.0.13: routed through slotPartition for consistency —
        // avb_custom_key is not an A/B partition, so it is unchanged.
        val effPart = slotPartition("avb_custom_key")
        confirm("Erase custom AVB key?",
            "Command: fastboot erase $effPart\n\nThis removes the custom key.") {
            fbCmd(listOf("erase", effPart), "erase $effPart")
        }
    }

    private var lkImage: LibLk.LkImage? = null
    /** The container the Val flow is working on (pulled or picked), and the
     *  flow's step readout. liblk is the container layer: the patcher and
     *  the repack both consume the LkImage it produces — analyze is not a
     *  standalone viewer, it is step 2 of the flow. */
    private var valFlowFile: File? = null
    /** Original container bytes the flow's LkImage was parsed from — the
     *  repack splices untouched regions from these, so the patched
     *  container is a rebuild, not a re-serialization. */
    private var valContainerBytes: ByteArray? = null
    private var valPatched: Boolean = false
    private var valUnlockKey: String? = null
    private lateinit var valPresetInput: EditText
    private lateinit var valFrpValueInput: EditText
    private lateinit var valSecretInput: EditText
    private lateinit var valSerialInput: EditText
    private lateinit var valKeyText: TextView

    // ---------- partitions / TWRP / erase / vbmeta disabler ----------

    /** One-tap partition flash: pick the file, then it flashes straight to [part]. */
    private fun flashPartitionQuick(part: String) {
        pendingPartition = part
        pendingApplySlot = true
        logLine("Quick flash $part: pick the image")
        pickFile(REQ_SINGLE_IMG)
    }

    private fun flashTwrp() {
        val uri = twrpImgUri ?: run { toast("Pick a TWRP image first"); return }
        if (!writeGate()) return
        Thread {
            val staged = stageFile(uri, twrpImgName ?: "twrp.img") ?: run {
                runOnUiThread { toast("Could not copy the TWRP image") }
                return@Thread
            }
            val (file, sha) = staged
            // 2.0.12: confirm shows the effective (slotted) target.
            val effTarget = slotPartition(twrpTarget)
            runOnUiThread {
                confirm(
                    "Flash TWRP to $effTarget?",
                    "Command: fastboot flash $effTarget ${file.name}\n" +
                        "Size: ${file.length()} bytes\nSHA-256: $sha\n\n" +
                        "This overwrites $effTarget. There is no backup.",
                ) { runFlashSteps(listOf(Triple("flash", twrpTarget, file))) }
            }
        }.start()
    }

    private fun bootTwrp() {
        val uri = twrpImgUri ?: run { toast("Pick a TWRP image first"); return }
        if (!writeGate()) return
        Thread {
            val staged = stageFile(uri, twrpImgName ?: "twrp.img") ?: run {
                runOnUiThread { toast("Could not copy the TWRP image") }
                return@Thread
            }
            val (file, _) = staged
            runOnUiThread {
                confirm("Boot TWRP without flashing?",
                    "Command: fastboot boot ${file.name}\nSize: ${file.length()} bytes\n\nWrites nothing.") {
                    fbCmd(listOf("boot", file.absolutePath), "boot TWRP")
                }
            }
        }.start()
    }

    /**
     * 2.0.8: one-tap erase for a named partition. Replaces formatPart —
     * the Moto's fastboot has NO format command (verified: no `format`
     * in the factory LK's command table or the neon LK's), so
     * `fastboot format` always failed. Erase is what the phone supports.
     */
    private fun erasePartNamed(part: String) {
        if (!writeGate()) return
        // 2.0.13: slot picker applies here too (boot is an A/B
        // partition; userdata/cache/recovery pass through unchanged).
        val effPart = slotPartition(part)
        if (effPart != part) logLine("slot ${slotLabel()}: $part becomes $effPart")
        confirm("Erase $effPart?",
            "Command: fastboot erase $effPart\n\n" +
                "This wipes the partition. Erasing userdata removes all user data. There is no undo.") {
            fbCmd(listOf("erase", effPart), "erase $effPart")
        }
    }

    /** 2.0.8: save the picked theme and rebuild the UI with it.
     *  2.0.24: remember the current tab + scroll first, so the
     *  rebuild lands back where the user was (Kyle: picking a
     *  theme used to kick him back to Home). */
    private fun setTheme(name: String) {
        pendingTab = currentTab
        pendingScroll = tabScrolls.getOrNull(currentTab)?.scrollY ?: 0
        getSharedPreferences("motoflasher", Context.MODE_PRIVATE).edit().putString("theme", name).apply()
        UiStyle.applyTheme(name)
        recreate()
    }

    /** 2.0.8: append a hand-typed erase step to the loaded flash-all list. */
    private fun addEraseStep() {
        val part = eraseStepInput.text.toString().trim()
        if (part.isEmpty()) { toast("Type a partition name first"); return }
        flashItems.add(FlashItem("erase $part", part, null, null, 0, true))
        showFlashItems(flashItems.toList(), flashAllSource.ifBlank { "manual steps" })
        logLine("Added erase step: $part")
    }

    // ---------- 2.0.8: Extras tab runners ----------

    /** Run a command that takes its argument from the Extras box. */
    private fun extrasArgCmd(base: List<String>, default: String? = null, dangerous: Boolean = false) {
        val arg = extrasArgInput.text.toString().trim().ifEmpty { default }
        if (arg.isNullOrEmpty()) { toast("Type an argument first"); return }
        val args = base + arg
        val label = args.joinToString(" ")
        if (dangerous) {
            confirm("Run $label?",
                "Command: fastboot $label\n\nThis wipes the partition. There is no undo.") {
                fbCmd(args, label)
            }
        } else {
            fbCmd(args, label)
        }
    }

    /** Run a command behind a confirm dialog (dangerous Extras entries). */
    private fun extrasConfirmRun(args: List<String>, label: String) {
        confirm("Run $label?",
            "Command: fastboot ${args.joinToString(" ")}\n\nThis can change or wipe the phone. There is no undo.") {
            fbCmd(args, label)
        }
    }

    /** Extras `flash`: partition from the argument box, then pick the image. */
    private fun extrasFlash() {
        val part = extrasArgInput.text.toString().trim()
        if (part.isEmpty()) { toast("Type the partition name first"); return }
        if (part == "preloader") {
            toast("fastboot cannot flash the preloader. Use BROM.")
            return
        }
        pendingPartition = part
        // 2.0.12: Extras is the raw command tab — the typed name is
        // exact, the slot picker does not touch it.
        pendingApplySlot = false
        partInput.setText(part)
        logLine("Extras flash $part: pick the image")
        pickFile(REQ_SINGLE_IMG)
    }

    /** Extras `boot`: pick the image, then boot it right away. */
    private fun extrasBoot() {
        pendingExtrasBoot = true
        logLine("Extras boot: pick the image to boot (no flash)")
        pickFile(REQ_BOOT_IMG)
    }

    /** Extras `oem <sub>`: argument box appended when the subcommand needs one. */
    private fun extrasOem(sub: String) {
        val arg = extrasArgInput.text.toString().trim()
        val args = if (arg.isEmpty()) listOf("oem", sub) else listOf("oem", sub, arg)
        val label = args.joinToString(" ")
        if (sub in LK_OEM_DANGEROUS) {
            confirm("Run $label?",
                "Command: fastboot $label\n\nThis can change or wipe the phone. There is no undo.") {
                fbCmd(args, label)
            }
        } else {
            fbCmd(args, label)
        }
    }

    /** 2.0.15: Extras `Disable verity` — pick a vbmeta image, then
     *  flash it with verity + verification disabled. */
    private fun extrasDisableVerity() {
        logLine("Disable verity: pick the vbmeta image")
        pickFile(REQ_VBMETA_IMG)
    }

    private fun disableVerityFlash(uri: Uri) {
        val name = displayName(uri)
        Thread {
            val staged = stageFile(uri, name) ?: run {
                runOnUiThread { toast("Could not copy the vbmeta image") }
                return@Thread
            }
            val (file, sha) = staged
            runOnUiThread {
                confirm(
                    "Flash vbmeta with verity and verification disabled?",
                    "Command: fastboot --disable-verity --disable-verification flash vbmeta ${file.name}\n" +
                        "Size: ${file.length()} bytes\nSHA-256: $sha\n\n" +
                        "This turns off verified boot checks for vbmeta. The bootloader must be unlocked.",
                ) {
                    fbCmd(
                        listOf("--disable-verity", "--disable-verification", "flash", "vbmeta", file.absolutePath),
                        "disable verity",
                    )
                }
            }
        }.start()
    }

    /** 2.0.15: Extras set_active with a confirm naming the slot. */
    private fun extrasSetActive(slot: String) {
        confirm(
            "Set active slot ${slot.uppercase()}?",
            "Command: fastboot set_active $slot\n\nThe phone boots from slot ${slot.uppercase()} next.",
        ) { fbCmd(listOf("set_active", slot), "set_active $slot") }
    }

    /** 2.0.15: Extras Battery — battery voltage + soc-ok getvars,
     *  logged verbatim and shown in the Home device readout. The
     *  voltage is cached so the watcher readout can show it too. */
    private fun extrasBattery() {
        if (!Fastboot.isInstalled(this)) { toast("fastboot binary not installed"); return }
        opStarted()
        Thread {
            logLine("$ fastboot getvar battery-voltage")
            val v = Fastboot.run(this, listOf("getvar", "battery-voltage")) { logLine(it) }
            logLine("$ fastboot getvar battery-soc-ok")
            val s = Fastboot.run(this, listOf("getvar", "battery-soc-ok")) { logLine(it) }
            val voltage = Regex("battery-voltage:\\s*(\\S+)", RegexOption.IGNORE_CASE)
                .find(v.output)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val socOk = Regex("battery-soc-ok:\\s*(\\S+)", RegexOption.IGNORE_CASE)
                .find(s.output)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (voltage.isNotEmpty()) lastBatteryVoltage = voltage
            runOnUiThread {
                val lines = mutableListOf<String>()
                if (voltage.isNotEmpty()) lines.add("Battery voltage: $voltage")
                if (socOk.isNotEmpty()) lines.add("Battery OK: $socOk")
                deviceText.text = if (lines.isEmpty()) "Battery: no answer from the bootloader" else lines.joinToString("\n")
                deviceText.setLed(if (lines.isEmpty()) UiStyle.Status.FAIL else UiStyle.Status.OK)
                toast(if (lines.isEmpty()) "Battery: no answer" else "Battery read")
            }
            opFinished(v.ok || s.ok)
        }.start()
    }

    /** 2.0.8: full ADB diagnosis — version, fresh server, USB visibility, devices. */
    private fun diagnoseAdb() {
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); adbStatusText.text = err; adbStatusText.setLed(UiStyle.Status.FAIL); return }
        }
        adbStatusText.text = "Running ADB diagnose…"
        adbStatusText.setLed(UiStyle.Status.WAIT)
        opStarted()
        Thread {
            val summary = Adb.diagnose(this) { logLine(it) }
            runOnUiThread { adbStatusText.text = summary; adbStatusText.setLed(if (summary.contains("device found")) UiStyle.Status.OK else UiStyle.Status.FAIL) }
            opFinished(null)
        }.start()
    }

    /** Flash the empty vbmeta with verity + verification disabled. */
    private fun disableVerity(part: String) {
        if (!writeGate()) return
        val targets = when (part) {
            "both" -> listOf("vbmeta", "vbmeta_system")
            else -> listOf(part)
        }
        // 2.0.12: vbmeta/vbmeta_system are A/B partitions — the picked
        // slot applies here too; confirm + logs show effective names.
        val effTargets = targets.map { slotPartition(it) }
        confirm("Disable verification on ${effTargets.joinToString(" + ")}?",
            "Command: fastboot --disable-verity --disable-verification flash <part> empty-vbmeta.img\n\n" +
                "Flashes an empty vbmeta with verification off.\n\nNeeds an unlocked bootloader. Flash this first.") {
            Thread {
                acquireWake()
                try {
                    val empty = Vbmeta.makeEmptyVbmeta(cacheDir)
                    logLine("empty vbmeta built: ${empty.length()} bytes sha256=${Fastboot.sha256(empty)}")
                    for ((raw, target) in targets.zip(effTargets)) {
                        if (target != raw) logLine("slot ${slotLabel()}: $raw becomes $target")
                        logLine("== disable-verity $target")
                        val r = Fastboot.run(
                            this,
                            listOf("--disable-verity", "--disable-verification", "flash", target, empty.absolutePath),
                        ) { logLine(it) }
                        if (!r.ok) {
                            logLine("FAILED: disable-verity $target (exit ${r.exitCode})")
                            runOnUiThread { toast("Disabler failed on $target — see log") }
                            return@Thread
                        }
                        logLine("OK: disable-verity $target")
                    }
                    runOnUiThread { toast("Verification disabled on ${effTargets.joinToString(", ")}") }
                } finally {
                    releaseWake()
                }
            }.start()
        }
    }

    // ---------- Val Protocol: liblk, LK picker, puller ----------

    /** Render the Val flow's step state from the shared container.
     *  2.0.13: chips — done steps solid accent, the first unfinished
     *  step is active (and pulses while the Val tab shows). Flash
     *  and verify have no completion flag in the flow state, so
     *  flash is "active" once patched, and verify stays pending. */
    private fun updateValFlow() {
        val done = listOf(
            valFlowFile != null,   // pull
            lkImage != null,       // analyze
            valPatched,            // patch
            false,                 // flash (no completion flag)
            valUnlockKey != null,  // unlock
            false,                 // verify (verifier held)
        )
        valActiveChip = done.indexOfFirst { !it }
        runOnUiThread {
            valChips.forEachIndexed { i, chip ->
                UiStyle.setChipState(
                    chip,
                    when {
                        done[i] -> UiStyle.ChipState.DONE
                        i == valActiveChip -> UiStyle.ChipState.ACTIVE
                        else -> UiStyle.ChipState.PENDING
                    },
                )
            }
            refreshValChipPulse()
        }
    }

    private fun analyzeLkFile() {
        val uri = lkFileUri ?: run { toast("Pick an LK file first"); return }
        Thread {
            // 2.0.25: same crash class as the flash buttons — an
            // unreadable picked file (permission lost, file moved)
            // threw out of this thread and force-closed the app.
            val bytes = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                logLine("ERROR reading ${lkFileName}: ${e.message}")
                runOnUiThread { toast("Could not read the LK file — see log") }
                return@Thread
            } ?: run { logLine("ERROR: could not read ${lkFileName}"); return@Thread }
            analyzeLkBytes(bytes, lkFileName ?: "lk.img")
        }.start()
    }

    /** Parse a container's bytes with liblk and make it the flow's container. */
    private fun analyzeLkBytes(bytes: ByteArray, name: String) {
        if (bytes.size > 64 * 1024 * 1024) {
            logLine("ERROR: $name is ${bytes.size} bytes — too big to analyze in-app")
            return
        }
        try {
            val image = LibLk.parse(bytes)
            lkImage = image
            valContainerBytes = bytes
            val desc = LibLk.describe(image)
            logLine("LK analysis ($name):\n$desc")
            runOnUiThread {
                lkStatusText.text = desc
                lkStatusText.setLed(UiStyle.Status.OK)
                updateValFlow()
            }
        } catch (e: Exception) {
            logLine("ERROR analyzing $name: ${e.message}")
            runOnUiThread {
                lkStatusText.text = "Not an LK/LKS container: ${e.message}"
                lkStatusText.setLed(UiStyle.Status.FAIL)
                updateValFlow()
            }
        }
    }

    // Zip a directory (the Val analysis dir) into one file so it can be
    // published to Downloads as a single finished file.
    private fun zipDir(dir: File, out: File) {
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            dir.walkTopDown().filter { it.isFile }.forEach { file ->
                zip.putNextEntry(ZipEntry(file.relativeTo(dir).path))
                file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** Step 3 of the Val flow: Capstone analysis, preset patch, CERT2 repack.
     *  The patched container is re-parsed with liblk before it becomes the
     *  flow file — if it does not parse, it is refused and nothing is set
     *  up for flashing. 2.0.19: the temp signed image and the final
     *  container are verified in-app (ValVerify, the verify_mtk_image.py
     *  port) in PC-pipeline order; a failed verify is logged loudly and
     *  the files are kept for Kyle to decide. */
    private fun runValPatch() {
        val image = lkImage ?: run { toast("Pull or pick an LK file first"); return }
        val container = valContainerBytes ?: run { toast("Analyze an LK file first"); return }
        val preset = valPresetInput.text.toString().trim().ifEmpty { "unlock-serial" }
        val secret = valSecretInput.text.toString().trim().ifEmpty { "Valeria" }
        val frpValue = valFrpValueInput.text.toString().trim().toIntOrNull() ?: 1
        val flowFile = valFlowFile
        // Private working dir only — finished files publish to
        // Download/MotoFlasher/val/ below (BromDownloads), never here:
        // Android/data is not accessible natively on Android.
        val valDir = File(filesDir, "val").apply { mkdirs() }
        val analysisDir = File(valDir, "analysis")
        val patchedBin = File(valDir, "lk.patched.bin")
        val outName = "lk.$preset.img"
        logLine("Val patch: preset=$preset secret=$secret frpCompareValue=$frpValue (Capstone analyze first — this takes a while on a phone)")
        opStarted()
        var patchOk = false
        Thread {
            try {
                val loadErr = CapstoneNative.ensureLoaded(this)
                if (loadErr != null) {
                    logLine("ERROR: $loadErr")
                    runOnUiThread { toast("Capstone failed to load — see log") }
                    return@Thread
                }
                logLine("Capstone ${CapstoneNative.version()} loaded, analyzing ${flowFile?.name ?: "lk.img"}...")
                // 2.0.12: step headers mirroring lk_auto_patch.py's
                // "+ command" echoes, so the log reads like a PC run.
                logLine("+ lk_static_analyzer ${flowFile?.name ?: "lk.img"}")
                // 2.0.11: valproto prints PC-style verbose output via
                // println — capture it into the app log live (VAL: lines).
                val analysis = captureValOutput {
                    LkStaticAnalyzer.analyze(image, analysisDir, flowFile?.name ?: "lk.img")
                }
                logLine("Analysis: arch=${analysis.architecture} insns=${analysis.instructionCount} " +
                    "flows=${analysis.flowCount} key-validators=${analysis.keyValidatorCount} " +
                    "frp-checkers=${analysis.frpCheckerCount}")
                // Headlines from the analyzer's main report (summary.txt):
                // counts, arch, best-flow / gate candidates. Full reports
                // ride along in the analysis zip published below.
                val summaryFile = File(analysisDir, "summary.txt")
                if (summaryFile.isFile) {
                    for (line in summaryFile.readLines()) {
                        if (line.startsWith("Address mapping")) break
                        if (line.isNotBlank()) logLine("VAL: $line")
                    }
                }
                // 2.0.12: the two PC analyzer lines summary.txt does not
                // carry — serialno runtime (values from the analysis
                // result) and the output dir.
                val snRuntime = analysis.serialnoRuntime
                if (snRuntime != null) {
                    val conf = (snRuntime.map["confidence"] as? PyInt)?.n
                    val fn = (snRuntime.map["hw_get_serialno_string"] as? PyStr)?.s
                    logLine("VAL: Serialno runtime: $fn (confidence $conf)")
                } else {
                    logLine("VAL: Serialno runtime: none detected")
                }
                logLine("VAL: Output dir : ${analysisDir.absolutePath}")
                val opts = captureValOutput {
                    ValPresets.buildPatchOptions(
                        PresetArgs(
                            image = flowFile ?: File(valDir, "lk.img"), preset = preset,
                            keyTokenSecret = secret, frpCompareValue = frpValue,
                        ),
                        analysisDir, patchedBin,
                    )
                }
                logLine("+ lk_patch_partition (preset $preset)")
                val run = captureValOutput { ValPatcher.runPatch(image, opts) }
                if (run.exitCode != 0 || run.patchedPayload == null) {
                    logLine("ERROR: patch failed (exit ${run.exitCode}) — the preset refused this LK or a gate was not found. See the analysis dir: ${analysisDir.absolutePath}")
                    runOnUiThread { toast("Patch failed — see log") }
                    return@Thread
                }
                logLine("Patched payload: ${run.patchedPayload.size} bytes")
                logLine("+ lk_repack_signed + sign_mtk_cert")
                logLine("VAL: Original image : ${flowFile?.absolutePath ?: "lk.img"}")
                logLine("VAL: Patched payload: ${patchedBin.absolutePath}")
                logLine("VAL: Output image : ${File(valDir, outName).absolutePath}")
                val repack = captureValOutput { ValRepack.repack(image, container, run.patchedPayload) }
                val outFile = File(valDir, outName)
                outFile.writeBytes(repack.output)
                for (line in repack.certLog) logLine("CERT2: $line")
                // 2.0.19: verify the temp signed image (verify_mtk_image.py
                // port) — same order as the PC pipeline: sign, verify temp,
                // rebuild container, verify final.
                logLine("+ verify_mtk_image (temp signed image)")
                val tempVerify = ValVerify.verify(repack.signedBlock)
                for (line in tempVerify.lines) logLine("VERIFY: $line")
                // 2.0.12: build-part-img block — one line per container
                // image, the replaced region marked, then the write.
                logLine("+ build-part-img (rebuild container)")
                image.partitions.forEachIndexed { i, p ->
                    logLine("VAL: processing image $i: ${p.name}")
                    if (p.name == "lk") logLine("VAL: replacing region 0x${repack.regionStart.toString(16)}..0x${repack.regionEnd.toString(16)} with patched payload")
                }
                logLine("VAL: wrote rebuilt image to ${outFile.absolutePath}")
                logLine("VAL: Write complete: ${outFile.absolutePath}")
                // 2.0.19: verify the final container's lk subimage.
                logLine("+ verify_mtk_image (final image)")
                val finalVerify = ValVerify.verify(repack.output, "lk")
                for (line in finalVerify.lines) logLine("VERIFY: $line")
                // Refuse to hand over a container liblk itself cannot parse.
                val rechecked = try {
                    LibLk.parse(repack.output)
                } catch (e: Exception) {
                    logLine("ERROR: patched container does not re-parse with liblk (${e.message}) — refused, not set as the flow file")
                    runOnUiThread { toast("Patched file failed its re-parse check") }
                    return@Thread
                }
                val sha = Fastboot.sha256(outFile)
                logLine("Patched container: ${outFile.absolutePath} (${outFile.length()} bytes, sha256=$sha)")
                logLine("Partitions after patch: ${rechecked.partitions.map { it.name }.sorted()}")
                // 2.0.19: verify outcome replaces the old "not verified"
                // note. A failure is loud, but the files are kept either
                // way — Kyle decides whether to flash.
                if (tempVerify.valid && finalVerify.valid) {
                    logLine("Verify: temp signed image VALID, final $outName VALID — CERT1/CERT2 signatures and hashes checked in-app.")
                } else {
                    logLine("ERROR: verify FAILED — temp signed image ${if (tempVerify.valid) "VALID" else "INVALID"}, " +
                        "final $outName ${if (finalVerify.valid) "VALID" else "INVALID"}. Files are kept; check them on a PC before flashing.")
                    runOnUiThread { toast("Verify FAILED — see log") }
                }
                // Publish the finished files to Downloads so Kyle can find
                // them in the Files app. 2.0.29: the flow file for
                // flashing is ALWAYS the app-private copy in filesDir/val
                // — never the published Download copy. When publishing
                // fell back to root cp, that copy is root-owned and the
                // app cannot read it back (EACCES on the flash buttons,
                // on-device 2026-12-06).
                val publishedPatched = BromDownloads.publish(this, outFile, "val", outName) { logLine(it) }
                val publishedBin = BromDownloads.publish(this, patchedBin, "val", "lk.patched.bin") { logLine(it) }
                if (publishedBin == null) {
                    logLine("DOWNLOADS WARNING: lk.patched.bin could not be published to Download/MotoFlasher/val/ — private copy is at ${patchedBin.absolutePath}")
                }
                val analysisZip = File(valDir, "analysis-$preset.zip")
                if (analysisDir.exists()) {
                    zipDir(analysisDir, analysisZip)
                    val publishedZip = BromDownloads.publish(this, analysisZip, "val", "analysis-$preset.zip") { logLine(it) }
                    if (publishedZip == null) {
                        logLine("DOWNLOADS WARNING: analysis-$preset.zip could not be published to Download/MotoFlasher/val/ — private copy is at ${analysisZip.absolutePath}")
                    }
                } else {
                    logLine("DOWNLOADS WARNING: no analysis dir at ${analysisDir.absolutePath} — no analysis zip published")
                }
                // 2.0.29: flash buttons read the private copy (see above).
                valFlowFile = outFile
                if (publishedPatched != null) {
                    logLine("Val finished files published to Download/MotoFlasher/val/: $outName, lk.patched.bin, analysis-$preset.zip (flash buttons use the private copy at ${outFile.absolutePath})")
                } else {
                    logLine("DOWNLOADS WARNING: $outName could not be published to Download/MotoFlasher/val/ — private copy is at ${outFile.absolutePath}")
                }
                valPatched = true
                // 2.0.12: PC final block.
                logLine("VAL: Final image : ${valFlowFile?.absolutePath ?: outFile.absolutePath}")
                logLine("VAL: Workdir : ${valDir.absolutePath}")
                logLine("VAL: Done")
                logLine("VAL: Analysis dir : ${analysisDir.absolutePath}")
                logLine("VAL: Patched bin : ${patchedBin.absolutePath}")
                logLine("VAL: Patched image: ${outFile.absolutePath}")
                patchOk = true
                runOnUiThread {
                    toast("Patched: $outName — flash it from the buttons below")
                    updateValFlow()
                }
            } catch (e: Exception) {
                logLine("ERROR patching: ${e.message}")
                runOnUiThread { toast("Patch error — see log") }
            } finally {
                opFinished(patchOk)
            }
        }.start()
    }

    /** Step 5a: read the target's serial number over fastboot. */
    /** 2.0.14: Val tab bootloader status — securestate, unlocked,
     *  frp-state, current-slot in one tap. Read-only; every getvar
     *  line is logged verbatim and the summary lands in the Val
     *  status area. */
    private fun valBootloaderStatus() {
        if (!Fastboot.isInstalled(this)) { toast("fastboot binary not installed"); return }
        opStarted()
        Thread {
            val vars = listOf("securestate", "unlocked", "frp-state", "current-slot")
            val values = mutableMapOf<String, String>()
            for (name in vars) {
                logLine("$ fastboot getvar $name")
                val r = Fastboot.run(this, listOf("getvar", name)) { logLine(it) }
                val v = Regex("$name:\\s*(\\S+)", RegexOption.IGNORE_CASE)
                    .find(r.output)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                values[name] = v.ifEmpty { "(no answer)" }
            }
            val summary = vars.joinToString("\n") { "$it: ${values[it]}" }
            logLine("Bootloader status:\n$summary")
            runOnUiThread {
                valStatusText.text = summary
                val unlocked = values["unlocked"]?.lowercase() in listOf("yes", "true", "1") ||
                    values["securestate"]?.contains("unlocked", ignoreCase = true) == true
                valStatusText.setLed(if (unlocked) UiStyle.Status.OK else UiStyle.Status.WAIT)
            }
            opFinished(null)
        }.start()
    }

    private fun getValSerial() {
        logLine("$ fastboot getvar serialno")
        opStarted()
        Thread {
            val r = Fastboot.run(this, listOf("getvar", "serialno")) { logLine(it) }
            val serial = Regex("serialno:\\s*(\\S+)", RegexOption.IGNORE_CASE)
                .find(r.output)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (serial.isEmpty()) {
                logLine("ERROR: no serialno in getvar output (is the phone in fastboot?)")
                runOnUiThread { toast("No serial found — see log") }
                opFinished(false)
                return@Thread
            }
            logLine("serialno: $serial")
            runOnUiThread { valSerialInput.setText(serial) }
            opFinished(true)
        }.start()
    }

    /** Step 5b: generate the unlock key from the serial + secret. */
    private fun runValKeygen() {
        val serial = valSerialInput.text.toString().trim()
        if (serial.isEmpty()) { toast("Get the serial first (fastboot getvar serialno)"); return }
        val secret = valSecretInput.text.toString().trim().ifEmpty { "Valeria" }
        Thread {
            try {
                val result = ValKeygen.generate(
                    ValKeygen.KeygenRequest(secret = secret, serialno = serial, count = 1),
                )
                val key = result.keys.firstOrNull()
                    ?: run { logLine("ERROR: keygen produced no key"); return@Thread }
                valUnlockKey = key
                logLine("Unlock key (secret=$secret, serial=$serial): $key")
                runOnUiThread {
                    valKeyText.text = "Unlock key: $key"
                    unlockKeyInput.setText(key)
                    updateValFlow()
                    toast("Key copied into the Unlock box above")
                }
            } catch (e: Exception) {
                logLine("ERROR keygen: ${e.message}")
                runOnUiThread { toast("Keygen error — see log") }
            }
        }.start()
    }

    /** Save the raw `lk` payload from the analyzed container to a file Kyle can find. */
    /** Save one partition's raw bytes out of the analyzed container.
     *  2.0.23: stages in cache, then publishes to
     *  Download/MotoFlasher/lk/ — the old getExternalFilesDir(null)/lk
     *  home was Android/data, unreachable from file managers. */
    private fun extractLkPartition(name: String, outName: String = "$name.bin") {
        if (name.isEmpty()) { toast("Type the partition name first"); return }
        val image = lkImage ?: run { toast("Analyze an LK file first"); return }
        val part = image.partitions.firstOrNull { it.name == name }
            ?: run { toast("No '$name' partition in this container"); return }
        Thread {
            // 2.0.25: wrapped — a write/hash failure here used to
            // force-close the app from the background thread.
            try {
                val outDir = File(cacheDir, "lk-extract")
                outDir.mkdirs()
                val out = File(outDir, outName)
                out.writeBytes(part.data)
                val sha = Fastboot.sha256(out)
                val published = BromDownloads.publish(this, out, "lk", outName) { logLine(it) }
                if (published != null) {
                    logLine("$name extracted: ${published.absolutePath} (${published.length()} bytes, sha256=$sha)")
                    runOnUiThread { toast("$name saved: ${published.name}") }
                } else {
                    logLine("$name extracted but could not publish to Download/MotoFlasher/lk/ — private copy at ${out.absolutePath} (${out.length()} bytes, sha256=$sha)")
                    runOnUiThread { toast("$name extracted, but saving to Downloads failed — see log") }
                }
            } catch (e: Exception) {
                logLine("ERROR extracting $name: ${e.message}")
                runOnUiThread { toast("Extract failed — see log") }
            }
        }.start()
    }

    private fun extractLkPayload() {
        extractLkPartition("lk", "lk-payload.bin")
    }

    /** Flash the flow's container (the analyzed LK) to lk, lk_a, or
     *  lk_b. Falls back to the picked file when nothing was
     *  pulled/analyzed.
     *  2.0.25: crash-proofed. The flow-file branch used to hash the
     *  file on the UI thread with no try/catch — an unreadable flow
     *  file (moved, cleaned cache, lost permission) threw straight
     *  out of the click handler and force-closed the app. Hashing
     *  now runs on the background thread inside a catch, and every
     *  failure lands in the log + a plain toast, never a crash.
     *  2.0.29: the flow file is the app-private copy (filesDir/val
     *  for patched images), never the published Download copy —
     *  a root-cp-published copy is root-owned and unreadable to
     *  the app (EACCES, on-device 2026-12-06). The actual source
     *  path is logged before hashing. */
    private fun valFlashLk(target: String) {
        if (target !in listOf("lk", "lk_a", "lk_b")) return
        if (!writeGate()) return
        val flowFile = valFlowFile
        if (flowFile != null && flowFile.exists()) {
            // 2.0.29: flash from the app-private copy when one exists
            // with the same name (filesDir/val — where runValPatch
            // builds it). A published Download copy can be root-owned
            // after a root-cp publish and unreadable to the app
            // (EACCES, on-device 2026-12-06).
            val privateCopy = File(File(filesDir, "val"), flowFile.name)
            val source = if (privateCopy.exists() && privateCopy.absolutePath != flowFile.absolutePath) {
                privateCopy
            } else {
                flowFile
            }
            Thread {
                logLine("Val flash source: ${source.absolutePath} (${source.length()} bytes)")
                val sha = try {
                    Fastboot.sha256(source)
                } catch (e: Exception) {
                    logLine("ERROR reading ${source.name} at ${source.absolutePath}: ${e.message}")
                    runOnUiThread { toast("Could not read the LK file — see log") }
                    return@Thread
                }
                runOnUiThread {
                    confirm(
                        "Flash LK to $target?",
                        "Command: fastboot flash $target ${source.name}\n" +
                            "Source: ${source.absolutePath} (${lkImage?.partitions?.size ?: 0} partitions)\n" +
                            "Size: ${source.length()} bytes\nSHA-256: $sha\n\n" +
                            "The LK is the bootloader. A bad flash bricks the phone until BROM recovery. Only flash an LK built for this phone.",
                    // 2.0.12: the buttons encode the slot explicitly
                    // (lk / lk_a / lk_b) — the picker must not second-guess them.
                    ) { runFlashSteps(listOf(Triple("flash", target, source)), applySlot = false) }
                }
            }.start()
            return
        }
        val uri = lkFileUri ?: run { toast("Pick or pull an LK file first"); return }
        Thread {
            try {
                val staged = stageFile(uri, lkFileName ?: "lk.img") ?: run {
                    runOnUiThread { toast("Could not copy the LK file") }
                    return@Thread
                }
                val (file, sha) = staged
                runOnUiThread {
                    confirm(
                        "Flash LK to $target?",
                        "Command: fastboot flash $target ${file.name}\n" +
                            "Size: ${file.length()} bytes\nSHA-256: $sha\n\n" +
                            "The LK is the bootloader. A bad flash bricks the phone until BROM recovery. Only flash an LK built for this phone.",
                    // 2.0.12: explicit lk / lk_a / lk_b buttons — picker bypassed.
                    ) { runFlashSteps(listOf(Triple("flash", target, file)), applySlot = false) }
                }
            } catch (e: Exception) {
                logLine("ERROR preparing LK flash: ${e.message}")
                runOnUiThread { toast("Could not prepare the LK file — see log") }
            }
        }.start()
    }

    private fun adbDevices() {
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); return }
        }
        logLine("$ adb devices (fresh server)")
        opStarted()
        Thread {
            // 2.0.8: fresh server — a stale daemon never sees the device.
            val r = Adb.devicesFresh(this) { logLine(it) }
            runOnUiThread {
                deviceText.text = if (Adb.hasDevice(r.output)) "adb devices:\n${r.output}"
                    else "adb devices: none found. Run Diagnose ADB."
                deviceText.setLed(if (Adb.hasDevice(r.output)) UiStyle.Status.OK else UiStyle.Status.FAIL)
            }
            opFinished(null)
        }.start()
    }

    /**
     * 2.0.7: run an adb command from the ADB tab, on a background thread.
     * Same engine as the puller (Adb.run: bundled aarch64 adb via the
     * root shell, HOME pointed at the app dir, stdout + stderr captured
     * line by line). No booted-Android-only assumptions — adb talks to
     * whatever adbd answers, normal Android or a custom recovery (TWRP).
     * Every line adb prints goes to the shared log verbatim, including
     * errors; the tab's status line shows the exit code and a short
     * summary. No device attached = adb's own "no devices" output, never
     * a fake success or an empty log passed off as working.
     */
    private fun adbRun(args: List<String>, label: String, btn: View? = null) {
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); adbStatusText.text = err; adbStatusText.setLed(UiStyle.Status.FAIL); return }
        }
        logLine("$ adb ${args.joinToString(" ")}")
        adbStatusText.text = "Running: adb ${args.joinToString(" ")} …"
        adbStatusText.setLed(UiStyle.Status.WAIT)
        opStarted()
        // 2.0.18: the tapped button pulses while its command runs.
        pulseButton(btn)
        Thread {
            // 2.0.8: `devices` always runs against a FRESH server — a
            // stale daemon owns port 5037 and never sees the device.
            // Anything else runs as-is.
            val r = if (args == listOf("devices") || args == listOf("devices", "-l")) {
                Adb.devicesFresh(this) { logLine(it) }
            } else {
                Adb.run(this, args) { logLine(it) }
            }
            opFinished(r.exitCode == 0)
            runOnUiThread {
                stopPulseButton(btn)
                val out = r.output.trim()
                adbStatusText.text = when {
                    out.contains("no devices/emulators found", ignoreCase = true) ->
                        "$label: no device found.\nPlug in over OTG, turn on USB debugging, and tap Allow."
                    (args == listOf("devices") || args == listOf("devices", "-l")) && !Adb.hasDevice(out) ->
                        // 2.0.8: exit 0 with an empty list is NOT success —
                        // the server is up but blind. Say so plainly.
                        "Devices: none found. The server is up but sees nothing.\nRun Diagnose ADB."
                    else -> "$label: exit ${r.exitCode}\n${out.ifBlank { "(no output)" }.take(400)}"
                }
                adbStatusText.setLed(
                    when {
                        out.contains("no devices/emulators found", ignoreCase = true) -> UiStyle.Status.FAIL
                        (args == listOf("devices") || args == listOf("devices", "-l")) && !Adb.hasDevice(out) -> UiStyle.Status.FAIL
                        r.exitCode == 0 -> UiStyle.Status.OK
                        else -> UiStyle.Status.FAIL
                    },
                )
                logLine("$label: exit ${r.exitCode}")
            }
        }.start()
    }

    /** Run the ADB tab input box as raw adb args (e.g. `devices`, `shell getprop …`). */
    private fun runAdbInput() {
        val parts = adbInput.text.toString().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) { toast("Type adb args first, e.g. devices"); return }
        adbRun(parts, parts.joinToString(" "), adbRunBtn)
    }

    /**
     * Run the ADB tab input box as one shell command on the device
     * (`adb shell <input>`). Passed as a single argument so the device's
     * own shell handles pipes, quotes and redirects.
     */
    private fun runAdbShell() {
        val cmd = adbInput.text.toString().trim()
        if (cmd.isEmpty()) { toast("Type a shell command first, e.g. getprop ro.build.version.release"); return }
        adbRun(listOf("shell", cmd), "adb shell $cmd", adbShellBtn)
    }

    // ---------- 2.0.18: ADB toolbox ----------

    /** Pulse a button's alpha while its operation runs (0.55..1,
     *  ~800ms each way). Gated by the Animations setting; safe to
     *  call from any thread. */
    private fun pulseButton(v: View?) {
        if (v == null) return
        runOnUiThread {
            stopPulseButton(v)
            if (!UiStyle.animationsEnabled) return@runOnUiThread
            buttonPulses[v] = ValueAnimator.ofFloat(0.55f, 1f).apply {
                duration = 800
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { v.alpha = it.animatedValue as Float }
                start()
            }
        }
    }

    private fun stopPulseButton(v: View?) {
        if (v == null) return
        runOnUiThread {
            buttonPulses.remove(v)?.cancel()
            v.alpha = 1f
        }
    }

    /** Small red REC dot for the logcat / record cards. */
    private fun recDot(): View = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(UiStyle.RED)
        }
        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(8) }
        visibility = View.INVISIBLE
    }

    /** Sync both REC dots + status lines with the live stream
     *  state. Pulses run only while the ADB tab is visible and
     *  animations are on; the streams themselves keep running
     *  either way. UI thread only (callers post). */
    private fun updateRecUi() {
        logcatPulse?.cancel()
        logcatPulse = null
        if (::logcatRecDot.isInitialized) {
            val on = logcatProc != null
            logcatRecDot.visibility = if (on) View.VISIBLE else View.INVISIBLE
            logcatRecDot.alpha = 1f
            if (on && UiStyle.animationsEnabled && currentTab == TAB_ADB) {
                logcatPulse = ValueAnimator.ofFloat(0.25f, 1f).apply {
                    duration = 700
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { logcatRecDot.alpha = it.animatedValue as Float }
                    start()
                }
            }
            logcatStatusText.text = if (on) "Logcat streaming…" else "Logcat off."
            logcatStatusText.setLed(if (on) UiStyle.Status.WAIT else UiStyle.Status.INFO)
        }
        recordPulse?.cancel()
        recordPulse = null
        if (::recordRecDot.isInitialized) {
            val on = recordProc != null
            recordRecDot.visibility = if (on) View.VISIBLE else View.INVISIBLE
            recordRecDot.alpha = 1f
            if (on && UiStyle.animationsEnabled && currentTab == TAB_ADB) {
                recordPulse = ValueAnimator.ofFloat(0.25f, 1f).apply {
                    duration = 700
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { recordRecDot.alpha = it.animatedValue as Float }
                    start()
                }
            }
            recordStatusText.text = if (on) "Recording… (180s max)" else "Not recording."
            recordStatusText.setLed(if (on) UiStyle.Status.WAIT else UiStyle.Status.INFO)
        }
    }

    /** Camera-shutter white flash on screenshot capture. */
    private fun shutterFlash() {
        if (!UiStyle.animationsEnabled) return
        runOnUiThread {
            flashOverlay.animate().cancel()
            flashOverlay.alpha = 1f
            flashOverlay.animate().alpha(0f).setDuration(300).start()
        }
    }

    /** Log callback for transfers: log verbatim, and when adb
     *  reports a percent, drive the progress strip determinate. */
    private fun percentLine(): (String) -> Unit = { line ->
        logLine(line)
        val m = Regex("""(\d{1,3})%""").find(line)
        val pct = m?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (pct != null) runOnUiThread { progressStrip.showDeterminate(pct / 100f) }
    }

    /** 2.0.18: confirm-gated adb reboot (the ADB tab reboot menu). */
    private fun adbRebootConfirm(target: String, args: List<String>) {
        confirm("Reboot the phone to $target?", "Command: adb ${args.joinToString(" ")}") {
            adbRun(args, "Reboot $target")
        }
    }

    /** Start the logcat stream: clear the device buffer first,
     *  then stream into the shared log (LOGCAT: prefix). Lines are
     *  queued by the reader thread and drained on the UI thread
     *  every 250ms (filter applied there), so a chatty device can
     *  never flood the UI; the main log caps retained lines. */
    private fun startLogcat() {
        if (logcatProc != null) { toast("Logcat already running"); return }
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); return }
        }
        logLine("$ adb logcat (buffer cleared, then streaming)")
        logcatStatusText.text = "Starting logcat…"
        logcatStatusText.setLed(UiStyle.Status.WAIT)
        pulseButton(logcatStartBtn)
        Thread {
            Adb.run(this, listOf("logcat", "-c")) { logLine(it) }
            val proc = Adb.startStream(this, listOf("logcat"), { line ->
                logcatQueue.add(line)
            }, { code ->
                runOnUiThread {
                    if (logcatProc != null) {
                        logcatProc = null
                        logcatHandler.removeCallbacks(logcatDrain)
                        drainLogcatNow()
                        stopPulseButton(logcatStartBtn)
                        updateRecUi()
                        logLine("Logcat stream ended (exit $code)")
                    }
                }
            })
            runOnUiThread {
                if (proc == null) {
                    stopPulseButton(logcatStartBtn)
                    logcatStatusText.text = "Logcat failed to start — see log."
                    logcatStatusText.setLed(UiStyle.Status.FAIL)
                } else {
                    logcatProc = proc
                    updateRecUi()
                    logcatHandler.post(logcatDrain)
                }
            }
        }.start()
    }

    private fun stopLogcat() {
        val proc = logcatProc ?: run { toast("Logcat is not running"); return }
        logcatProc = null
        logcatHandler.removeCallbacks(logcatDrain)
        proc.destroyForcibly()
        drainLogcatNow()
        stopPulseButton(logcatStartBtn)
        updateRecUi()
        logLine("Logcat stopped")
    }

    /** Move queued logcat lines into the main log (UI thread).
     *  Filter is the logcat card's box, read live; the pending
     *  queue is capped so a burst can't grow without bound. */
    private fun drainLogcatNow() {
        while (logcatQueue.size > 2000) logcatQueue.poll()
        val filter = if (::logcatFilterInput.isInitialized) {
            logcatFilterInput.text.toString().trim()
        } else {
            ""
        }
        var added = 0
        var n = 0
        while (n < 200) {
            val line = logcatQueue.poll() ?: break
            if (filter.isEmpty() || line.contains(filter, ignoreCase = true)) {
                logLine("LOGCAT: $line")
                added++
            }
            n++
        }
        // Subtle "new lines" shimmer on the log view while it is
        // on screen (the shared log is one append-only TextView,
        // so per-line fades aren't a thing — this is the honest
        // approximation, gated like everything else).
        if (added > 0 && UiStyle.animationsEnabled && currentTab == TAB_MORE) {
            logText.animate().cancel()
            logText.alpha = 0.92f
            logText.animate().alpha(1f).setDuration(150).start()
        }
    }

    /** Screenshot: screencap on the device, pull, publish to
     *  Download/MotoFlasher/screenshots/, clean up on-device. */
    private fun takeScreenshot() {
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); return }
        }
        shutterFlash()
        logLine("$ adb shell screencap -p /sdcard/motoflasher-shot.png")
        opStarted()
        pulseButton(screenshotBtn)
        Thread {
            val remote = "/sdcard/motoflasher-shot.png"
            val cap = Adb.run(this, listOf("shell", "screencap", "-p", remote)) { logLine(it) }
            var ok = cap.ok
            if (ok) {
                val local = File(cacheDir, "motoflasher-shot.png")
                val pull = Adb.run(this, listOf("pull", remote, local.absolutePath)) { logLine(it) }
                ok = pull.ok && local.exists() && local.length() > 0
                if (ok) {
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                        .format(java.util.Date())
                    val published = BromDownloads.publish(this, local, "screenshots", "shot-$stamp.png") { logLine(it) }
                    ok = published != null
                    if (published != null) {
                        logLine("Screenshot saved: ${published.absolutePath} (${published.length()} bytes)")
                    }
                } else {
                    logLine("FAILED: could not pull the screenshot off the device")
                }
            } else {
                logLine("FAILED: screencap did not run (is a device connected?)")
            }
            Adb.run(this, listOf("shell", "rm", "-f", remote)) { logLine(it) }
            runOnUiThread {
                stopPulseButton(screenshotBtn)
                toast(if (ok) "Screenshot saved" else "Screenshot failed — see log")
            }
            opFinished(ok)
        }.start()
    }

    /** Start screenrecord on the device (180s cap, noted in the
     *  UI). The stream process is kept so Stop can kill it; when
     *  it ends on its own (cap reached / device gone) the file is
     *  pulled automatically. */
    private fun startRecord() {
        if (recordProc != null) { toast("Already recording"); return }
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); return }
        }
        logLine("$ adb shell screenrecord /sdcard/motoflasher-rec.mp4 (180s max)")
        recordStatusText.text = "Starting record…"
        recordStatusText.setLed(UiStyle.Status.WAIT)
        pulseButton(recordStartBtn)
        Thread {
            val proc = Adb.startStream(this, listOf("shell", "screenrecord", "/sdcard/motoflasher-rec.mp4"), { logLine(it) }, { code ->
                runOnUiThread {
                    if (recordProc != null) {
                        recordProc = null
                        stopPulseButton(recordStartBtn)
                        updateRecUi()
                        logLine("Screen record ended (exit $code) — pulling the file")
                        finishRecordPull()
                    }
                }
            })
            runOnUiThread {
                if (proc == null) {
                    stopPulseButton(recordStartBtn)
                    recordStatusText.text = "Record failed to start — see log."
                    recordStatusText.setLed(UiStyle.Status.FAIL)
                } else {
                    recordProc = proc
                    updateRecUi()
                }
            }
        }.start()
    }

    private fun stopRecord() {
        val proc = recordProc ?: run { toast("Not recording"); return }
        recordProc = null
        proc.destroyForcibly()
        stopPulseButton(recordStartBtn)
        updateRecUi()
        logLine("Screen record stopped — pulling the file")
        finishRecordPull()
    }

    /** Pull the finished recording home and publish it. Waits a
     *  beat first so screenrecord can finalize the mp4. */
    private fun finishRecordPull() {
        opStarted()
        pulseButton(recordStartBtn)
        Thread {
            Thread.sleep(1000)
            val remote = "/sdcard/motoflasher-rec.mp4"
            val local = File(cacheDir, "motoflasher-rec.mp4")
            val pull = Adb.run(this, listOf("pull", remote, local.absolutePath)) { logLine(it) }
            var ok = pull.ok && local.exists() && local.length() > 0
            if (ok) {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                val published = BromDownloads.publish(this, local, "recordings", "rec-$stamp.mp4") { logLine(it) }
                ok = published != null
                if (published != null) {
                    logLine("Recording saved: ${published.absolutePath} (${published.length()} bytes)")
                }
            } else {
                logLine("FAILED: could not pull the recording off the device")
            }
            Adb.run(this, listOf("shell", "rm", "-f", remote)) { logLine(it) }
            runOnUiThread {
                stopPulseButton(recordStartBtn)
                toast(if (ok) "Recording saved" else "Recording pull failed — see log")
            }
            opFinished(ok)
        }.start()
    }

    /** Install a picked APK (`adb install -r`, confirm already shown). */
    private fun installApk(uri: Uri) {
        val name = displayName(uri)
        opStarted()
        pulseButton(installBtn)
        Thread {
            val staged = stageFile(uri, name) ?: run {
                runOnUiThread { stopPulseButton(installBtn); toast("Could not copy the APK file") }
                opFinished(false)
                return@Thread
            }
            val (file, sha) = staged
            logLine("Install $name (${file.length()} bytes sha256=$sha)")
            val r = Adb.run(this, listOf("install", "-r", file.absolutePath), percentLine())
            val ok = r.ok && r.output.contains("Success", ignoreCase = true)
            logLine("Install ${if (ok) "OK" else "FAILED"}: $name (exit ${r.exitCode})")
            runOnUiThread {
                stopPulseButton(installBtn)
                adbStatusText.text = if (ok) "Installed $name." else "Install failed: $name — see log."
                adbStatusText.setLed(if (ok) UiStyle.Status.OK else UiStyle.Status.FAIL)
                toast(if (ok) "Installed $name" else "Install failed — see log")
            }
            opFinished(ok)
        }.start()
    }

    /** Sideload a picked ZIP (`adb sideload`, confirm already shown). */
    private fun sideloadZip(uri: Uri) {
        val name = displayName(uri)
        opStarted()
        pulseButton(sideloadBtn)
        Thread {
            val staged = stageFile(uri, name) ?: run {
                runOnUiThread { stopPulseButton(sideloadBtn); toast("Could not copy the ZIP file") }
                opFinished(false)
                return@Thread
            }
            val (file, sha) = staged
            logLine("Sideload $name (${file.length()} bytes sha256=$sha)")
            val r = Adb.run(this, listOf("sideload", file.absolutePath), percentLine())
            val ok = r.ok
            logLine("Sideload ${if (ok) "OK" else "FAILED"}: $name (exit ${r.exitCode})")
            runOnUiThread {
                stopPulseButton(sideloadBtn)
                adbStatusText.text = if (ok) "Sideloaded $name." else "Sideload failed: $name — see log."
                adbStatusText.setLed(if (ok) UiStyle.Status.OK else UiStyle.Status.FAIL)
                toast(if (ok) "Sideloaded $name" else "Sideload failed — see log")
            }
            opFinished(ok)
        }.start()
    }

    /** Push a picked file to /sdcard/Download/ on the device. */
    private fun pushFile(uri: Uri) {
        val name = displayName(uri)
        opStarted()
        pulseButton(pushBtn)
        Thread {
            val staged = stageFile(uri, name) ?: run {
                runOnUiThread { stopPulseButton(pushBtn); toast("Could not copy the file") }
                opFinished(false)
                return@Thread
            }
            val (file, sha) = staged
            logLine("Push $name (${file.length()} bytes sha256=$sha) to /sdcard/Download/")
            val r = Adb.run(this, listOf("push", file.absolutePath, "/sdcard/Download/"), percentLine())
            val ok = r.ok
            logLine("Push ${if (ok) "OK" else "FAILED"}: $name (exit ${r.exitCode})")
            runOnUiThread {
                stopPulseButton(pushBtn)
                toast(if (ok) "Pushed $name" else "Push failed — see log")
            }
            opFinished(ok)
        }.start()
    }

    /** Pull a device path home and publish it to
     *  Download/MotoFlasher/pulls/ (a pulled folder is zipped). */
    private fun pullFile() {
        val path = adbPullPathInput.text.toString().trim().ifEmpty { "/sdcard/Download/" }
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); return }
        }
        logLine("$ adb pull $path")
        opStarted()
        pulseButton(pullBtn)
        Thread {
            val tmpDir = File(cacheDir, "adb-pull").apply { deleteRecursively(); mkdirs() }
            val r = Adb.run(this, listOf("pull", path, tmpDir.absolutePath)) { logLine(it) }
            val kids = tmpDir.listFiles()?.toList().orEmpty()
            var ok = r.ok && kids.isNotEmpty()
            if (ok) {
                for (k in kids) {
                    if (k.isFile) {
                        if (BromDownloads.publish(this, k, "pulls", k.name) { logLine(it) } == null) ok = false
                    } else {
                        val zip = File(cacheDir, "${k.name}.zip")
                        zipDir(k, zip)
                        if (BromDownloads.publish(this, zip, "pulls", zip.name) { logLine(it) } == null) ok = false
                    }
                }
            }
            if (ok) logLine("Pulled $path to Download/MotoFlasher/pulls/ (${kids.size} item(s))")
            else logLine("FAILED: pull of $path produced nothing (exit ${r.exitCode})")
            runOnUiThread {
                stopPulseButton(pullBtn)
                toast(if (ok) "Pulled to Download/MotoFlasher/pulls/" else "Pull failed — see log")
            }
            opFinished(ok)
        }.start()
    }

    /** Device info: the five props + battery, read verbatim and
     *  shown in the readout. Missing values say "(not reported)" —
     *  never a made-up value. */
    private fun deviceInfo() {
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); return }
        }
        opStarted()
        pulseButton(deviceInfoBtn)
        Thread {
            val props = Adb.run(this, listOf("shell", "getprop")) { logLine(it) }
            val batt = Adb.run(this, listOf("shell", "dumpsys", "battery")) { logLine(it) }
            fun prop(name: String): String =
                Regex("""\[${Regex.escape(name)}\]: \[(.*)\]""").find(props.output)
                    ?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val level = Regex("""level: (\d+)""").find(batt.output)?.groupValues?.getOrNull(1).orEmpty()
            val statusCode = Regex("""status: (\d+)""").find(batt.output)?.groupValues?.getOrNull(1).orEmpty()
            val status = when (statusCode) {
                "2" -> "charging"
                "3" -> "discharging"
                "4" -> "not charging"
                "5" -> "full"
                else -> statusCode
            }
            fun shown(v: String): String = v.ifEmpty { "(not reported)" }
            val lines = listOf(
                "Model: ${shown(prop("ro.product.model"))}",
                "Maker: ${shown(prop("ro.product.manufacturer"))}",
                "Android: ${shown(prop("ro.build.version.release"))}",
                "Fingerprint: ${shown(prop("ro.build.fingerprint"))}",
                "Serial: ${shown(prop("ro.serialno"))}",
                "Battery: ${if (level.isEmpty()) "(not reported)" else "$level% ($status)"}",
            )
            runOnUiThread {
                stopPulseButton(deviceInfoBtn)
                adbInfoText.text = lines.joinToString("\n")
                adbInfoText.setLed(if (props.ok) UiStyle.Status.OK else UiStyle.Status.FAIL)
                // Values fade in when they land (real data only).
                if (UiStyle.animationsEnabled) {
                    adbInfoText.alpha = 0f
                    adbInfoText.animate().alpha(1f).setDuration(350).start()
                }
            }
            opFinished(props.ok)
        }.start()
    }

    /** App list: every package to the log, count in the status line. */
    private fun appList() {
        opStarted()
        pulseButton(appListBtn)
        Thread {
            val r = Adb.run(this, listOf("shell", "pm", "list", "packages")) { logLine(it) }
            val count = r.output.lines().count { it.trim().startsWith("package:") }
            logLine("App list: $count packages")
            runOnUiThread {
                stopPulseButton(appListBtn)
                adbStatusText.text = "App list: $count packages (full list in the log)."
                adbStatusText.setLed(if (r.ok) UiStyle.Status.OK else UiStyle.Status.FAIL)
            }
            opFinished(r.ok)
        }.start()
    }

    private fun appUninstall() {
        val pkg = adbPkgInput.text.toString().trim()
        if (pkg.isEmpty()) { toast("Type a package name first"); return }
        confirm("Uninstall $pkg?", "Command: adb shell pm uninstall $pkg\n\nRemoves the app from the phone.") {
            adbRun(listOf("shell", "pm", "uninstall", pkg), "pm uninstall $pkg", uninstallBtn)
        }
    }

    private fun appClear() {
        val pkg = adbPkgInput.text.toString().trim()
        if (pkg.isEmpty()) { toast("Type a package name first"); return }
        confirm("Clear data for $pkg?", "Command: adb shell pm clear $pkg\n\nWipes the app's data on the phone.") {
            adbRun(listOf("shell", "pm", "clear", pkg), "pm clear $pkg", clearBtn)
        }
    }

    private fun wirelessConnect() {
        val target = adbWirelessInput.text.toString().trim()
        val m = Regex("""^([A-Za-z0-9.\-]+):(\d{1,5})$""").find(target)
        val port = m?.groupValues?.getOrNull(2)?.toIntOrNull()
        if (m == null || port == null || port !in 1..65535) {
            toast("Type an IP:port first, e.g. 192.168.1.50:5555")
            logLine("Wireless connect: bad target '$target' (want host:port)")
            return
        }
        adbRun(listOf("connect", target), "connect $target", connectBtn)
    }

    private fun wirelessDisconnect() {
        adbRun(listOf("disconnect"), "disconnect", disconnectBtn)
    }

    // 2.0.26: `adb pair <ip:port> <code>` for Wireless debugging.
    // adbRun logs the command, every output line, and the exit code,
    // so a paired / failed result reads plainly in the log. After a
    // good pair, Connect above works as before.
    private fun wirelessPair() {
        val target = adbPairTargetInput.text.toString().trim()
        val m = Regex("""^([A-Za-z0-9.\-]+):(\d{1,5})$""").find(target)
        val port = m?.groupValues?.getOrNull(2)?.toIntOrNull()
        if (m == null || port == null || port !in 1..65535) {
            toast("Type the pairing IP:port first, e.g. 192.168.1.50:37123")
            logLine("Wireless pair: bad target '$target' (want host:port)")
            return
        }
        val code = adbPairCodeInput.text.toString().trim()
        if (!Regex("""^\d{6}$""").matches(code)) {
            toast("Type the 6-digit pairing code")
            logLine("Wireless pair: bad code (want 6 digits)")
            return
        }
        adbRun(listOf("pair", target, code), "pair $target", pairBtn)
    }

    private fun remoteKey(code: Int, label: String, btn: View) {
        adbRun(listOf("shell", "input", "keyevent", code.toString()), "key $label", btn)
    }

    private fun sendText() {
        val raw = adbSendTextInput.text.toString()
        if (raw.isBlank()) { toast("Type text to send first"); return }
        // `input text` wants spaces as %s.
        val escaped = raw.replace(" ", "%s")
        adbRun(listOf("shell", "input", "text", escaped), "send text", sendTextBtn)
    }

    /**
     * Pull a partition off the TARGET phone. Needs USB debugging on, adb
     * authorized, and temp root on the target: `dd` reads the block device
     * as root on the target, then `adb pull` brings the file home.
     */
    private fun pullPartition(part: String) {
        if (part.isEmpty()) { toast("Type the partition name first"); return }
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) { toast(err); logLine(err); return }
        }
        if (!rootOk) {
            toast("No root on the host phone — the puller needs root to run adb")
            logLine("BLOCKED: no root on the host phone (puller needs root)")
            return
        }
        logLine("Pull $part")
        opStarted()
        Thread {
            // 2.0.25: wrapped — a hash/read failure here used to
            // force-close the app and leave the op counter stuck.
            try {
                val localFile = pullPartitionBlocking(part)
                if (localFile == null) {
                    // 2.0.22: name the real cause (no su / partition
                    // missing / dd denied) instead of the old generic line.
                    logLine("FAILED: could not pull $part off the target — ${lastPullError ?: "see the full output in the log above"}")
                    runOnUiThread { toast("Pull failed — see log") }
                    opFinished(false)
                    return@Thread
                }
                val sha = Fastboot.sha256(localFile)
                logLine("Pulled $part: ${localFile.length()} bytes sha256=$sha")
                runOnUiThread { toast("Pulled $part (${localFile.length()} bytes)") }
                // A pulled LK feeds straight into the flow: liblk parses it and
                // the parsed container becomes the shared object the patch and
                // repack steps consume — no separate "pick file" needed.
                if (part == "lk" || part == "lk_a" || part == "lk_b") {
                    valFlowFile = localFile
                    analyzeLkBytes(localFile.readBytes(), localFile.name)
                }
                opFinished(true)
            } catch (e: Exception) {
                logLine("ERROR pulling $part: ${e.message}")
                runOnUiThread { toast("Pull failed — see log") }
                opFinished(false)
            }
        }.start()
    }

    /** 2.0.22: name the real cause of a failed target-shell step from
     *  its own output, in plain words. Null when the output does not
     *  match a known cause. */
    private fun pullFailCause(output: String, part: String, tried: List<String>): String? {
        val o = output.lowercase()
        return when {
            o.contains("su: inaccessible") || o.contains("su: not found") ||
                o.contains("su: permission denied") && o.contains("inaccessible") ->
                "target shell has no su — grant root to Shell in the target's root manager"
            o.contains("no such file") ->
                "partition $part not found on target (tried: ${tried.joinToString(", ")})"
            o.contains("permission denied") ->
                "su ran but dd was denied — check the root grant on the target"
            else -> null
        }
    }

    /** 2.0.14: blocking pull core shared by the Puller and the
     *  auto-backup path — dd on the target (by-name, then
     *  bootdevice), adb pull home. Returns the local file, or null
     *  on any failure (every step logs verbatim). No toasts or op
     *  counters here; the caller owns those.
     *  2.0.22: the target's by-name listing is read first and the
     *  partition name is resolved against it — A/B phones have no
     *  bare "lk", only lk_a/lk_b, so a blind dd of "lk" always
     *  failed there. Resolution order for an LK pull: the exact
     *  name asked for (the Val tab's flash-target buttons pass
     *  lk / lk_a / lk_b explicitly) if it exists, else lk_a, then
     *  lk_b, then lk. Any failure sets [lastPullError] to the
     *  plain-words cause for the caller to log.
     *  2.0.23: the pull lands in cache first, then publishes to
     *  Download/MotoFlasher/<publishSubDir>/ via BromDownloads —
     *  the old getExternalFilesDir(null)/pulls home was Android/data,
     *  which file managers cannot reach. [publishSubDir] null skips
     *  the publish (the auto-backup publishes to backups/ itself).
     *  The returned file is the cache copy, for the Val flow and the
     *  backup re-publish. */
    private fun pullPartitionBlocking(part: String, publishSubDir: String? = "pulls"): File? {
        lastPullError = null
        val remoteDir = "/sdcard/MotoFlasher"
        val remoteFile = "$remoteDir/$part.img"
        val outDir = File(cacheDir, "adb-pull-part")
        outDir.mkdirs()
        val localFile = File(outDir, "$part.img")
        Adb.run(this, listOf("shell", "mkdir", "-p", remoteDir)) { logLine(it) }

        // 2.0.22: list the target's by-name dir (su) so the partition
        // name is resolved against what actually exists.
        var byNameDir = "/dev/block/by-name"
        var listing = Adb.run(this, listOf("shell", "su", "-c", "ls $byNameDir")) { logLine(it) }
        var names = listing.output.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (names.isEmpty() || listing.output.contains("No such file", ignoreCase = true)) {
            logLine("by-name listing empty, trying bootdevice path")
            byNameDir = "/dev/block/bootdevice/by-name"
            listing = Adb.run(this, listOf("shell", "su", "-c", "ls $byNameDir")) { logLine(it) }
            names = listing.output.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
        logLine("target by-name ($byNameDir): ${names.size} partitions")
        pullFailCause(listing.output, part, listOf(byNameDir))?.let { cause ->
            // The listing step itself hit the cause (e.g. no su) —
            // dd would fail the same way, so stop here with it named.
            if (cause.startsWith("target shell has no su") || cause.startsWith("su ran")) {
                lastPullError = cause
                return null
            }
        }
        val candidates = if (part in listOf("lk", "lk_a", "lk_b")) {
            (listOf(part) + listOf("lk_a", "lk_b", "lk")).distinct()
        } else {
            listOf(part)
        }
        val resolved = candidates.firstOrNull { it in names }
        if (resolved == null) {
            logLine("partition $part not in the target listing (looked for: ${candidates.joinToString(", ")})")
            logLine("target listing: ${names.sorted().joinToString(", ")}")
            lastPullError = "partition $part not found on target (tried: ${candidates.joinToString(", ")})"
            return null
        }
        if (resolved != part) logLine("resolved $part -> $resolved on target (A/B naming)")

        val dd = { blockDev: String ->
            Adb.run(
                this,
                listOf("shell", "su", "-c", "dd if=$blockDev of=$remoteFile bs=1M"),
            ) { logLine(it) }
        }
        val tried = mutableListOf("$byNameDir/$resolved")
        var r = dd(tried[0])
        if (!r.ok || r.output.contains("No such file", ignoreCase = true)) {
            val otherDir = if (byNameDir == "/dev/block/by-name") {
                "/dev/block/bootdevice/by-name"
            } else {
                "/dev/block/by-name"
            }
            logLine("dd failed on $byNameDir, trying $otherDir")
            tried.add("$otherDir/$resolved")
            r = dd(tried[1])
        }
        if (!r.ok) {
            lastPullError = pullFailCause(r.output, resolved, tried)
                ?: "dd failed on the target (exit ${r.exitCode}) — full output in the log above"
            return null
        }
        val pull = Adb.run(this, listOf("pull", remoteFile, localFile.absolutePath)) { logLine(it) }
        if (!pull.ok || !localFile.exists() || localFile.length() == 0L) {
            lastPullError = "adb pull of $remoteFile failed (exit ${pull.exitCode}) — full output in the log above"
            return null
        }
        // 2.0.23: publish the finished file to public Downloads so a
        // file manager can reach it (publish logs the final path +
        // size; the caller logs size + SHA-256). A failed publish is
        // logged loudly with the private copy's path, same as the
        // BROM reads — the cache copy still feeds the Val flow.
        if (publishSubDir != null) {
            val published = BromDownloads.publish(this, localFile, publishSubDir, "$part.img") { logLine(it) }
            if (published == null) {
                logLine("Pull OK but could not publish $part.img to Download/MotoFlasher/$publishSubDir/ — private copy at ${localFile.absolutePath}")
            }
        }
        return localFile
    }

    // ---------- flash-all ----------

    private fun loadFolder(treeUri: Uri) {
        Thread {
            try {
                val treeId = DocumentsContract.getTreeDocumentId(treeUri)
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
                val kids = mutableListOf<Triple<String, Uri, Long>>()
                contentResolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_SIZE,
                    ),
                    null, null, null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val name = c.getString(1)
                        val size = if (c.isNull(2)) 0L else c.getLong(2)
                        kids.add(Triple(name, DocumentsContract.buildDocumentUriUsingTree(treeUri, id), size))
                    }
                }
                val byName = kids.associateBy { it.first }
                val xml = byName["flashfile.xml"]?.let { (_, uri, _) ->
                    contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                }
                val items = mutableListOf<FlashItem>()
                if (xml != null) {
                    val steps = Flashfile.parse(xml)
                    for (s in steps) {
                        when (s.operation) {
                            "flash" -> {
                                val kid = s.filename?.let { byName[it] }
                                if (kid == null) {
                                    items.add(FlashItem("MISSING FILE: ${s.raw}", s.partition, s.filename, null, 0, true, false))
                                } else {
                                    val risky = s.partition?.lowercase() in RISKY_PARTS
                                    items.add(FlashItem("flash ${s.partition}: ${s.filename}", s.partition, s.filename, kid.second, kid.third, risky))
                                }
                            }
                            "erase" -> items.add(FlashItem("erase ${s.partition}", s.partition, null, null, 0, true))
                            // 2.0.8: flashfile.xml `format` steps are mapped
                            // to erase — this fastboot has no format command
                            // (no `format` in either LK's command table).
                            "format" -> {
                                logLine("flashfile.xml: 'format ${s.partition}' is not supported by this fastboot — mapped to erase")
                                items.add(FlashItem("erase ${s.partition}", s.partition, null, null, 0, true))
                            }
                            "oem" -> items.add(FlashItem("oem ${s.varName}", null, null, null, 0, false))
                            "unlock" -> items.add(FlashItem("unlock ${s.varName ?: "(no key in xml)"}", null, null, null, 0, true))
                            "lock" -> items.add(FlashItem("lock bootloader", null, null, null, 0, true))
                            "reboot", "reboot-bootloader" -> items.add(FlashItem("${s.operation}", null, null, null, 0, false))
                            "getvar" -> items.add(FlashItem("getvar ${s.varName}", null, null, null, 0, false))
                            else -> items.add(FlashItem("UNSUPPORTED STEP (will stop run): ${s.raw}", null, null, null, 0, true, false))
                        }
                    }
                } else {
                    val imgs = kids.filter { it.first.lowercase().endsWith(".img") || it.first.lowercase().endsWith(".bin") }
                    for (name in Flashfile.sortFilenames(imgs.map { it.first })) {
                        val kid = byName[name]!!
                        val part = name.substringBeforeLast('.')
                        val risky = part.lowercase() in RISKY_PARTS
                        items.add(FlashItem("flash $part: $name", part, name, kid.second, kid.third, risky))
                    }
                }
                groupSparseChunks(items)
                runOnUiThread { showFlashItems(items, if (xml != null) "flashfile.xml found" else "no flashfile.xml — folder order") }
            } catch (e: Exception) {
                runOnUiThread {
                    flashAllLabel.text = "Could not read folder: ${e.message}"
                    logLine("ERROR reading folder: ${e.message}")
                }
            }
        }.start()
    }

    /** Merge consecutive `flash <part>: <base>.img_sparsechunk.N` steps into
     * one checkbox row per partition ("super — 24 chunks, 6.4 GB"). The chunks
     * still flash one by one in order; only the list gets shorter. */
    private fun groupSparseChunks(items: MutableList<FlashItem>) {
        val chunkRe = Regex("""flash (\S+): (.+)\.img_sparsechunk\.\d+""")
        val grouped = mutableListOf<FlashItem>()
        var i = 0
        while (i < items.size) {
            val m = chunkRe.find(items[i].label)
            if (m == null) {
                grouped.add(items[i]); i++
                continue
            }
            val part = m.groupValues[1]
            val base = m.groupValues[2]
            val run = mutableListOf<FlashItem>()
            var j = i
            while (j < items.size) {
                val mm = chunkRe.find(items[j].label)
                if (mm == null || mm.groupValues[1] != part || mm.groupValues[2] != base) break
                run.add(items[j]); j++
            }
            if (run.size > 1) {
                val total = run.sumOf { it.size }
                grouped.add(
                    FlashItem(
                        "flash $part: $base.img (${run.size} chunks, $total bytes)",
                        part, null, null, total, run.any { it.risky },
                        run.all { it.checked }, run,
                    )
                )
                i = j
            } else {
                grouped.add(items[i]); i++
            }
        }
        items.clear()
        items.addAll(grouped)
    }

    /** Rebuild the slot-picker row: the picked slot is the magenta
     *  action button, the other two are dark ghost buttons. */
    private fun refreshSlotRow() {
        slotRow.removeAllViews()
        val choices = listOf("Active" to SLOT_ACTIVE, "Slot A" to SLOT_A, "Slot B" to SLOT_B)
        for ((label, slot) in choices) {
            val btn = if (slot == flashSlot) {
                UiStyle.rowActionButton(this, label) { setFlashSlot(slot) }
            } else {
                UiStyle.rowGhostButton(this, label) { setFlashSlot(slot) }
            }
            slotRow.addView(btn)
        }
    }

    private fun setFlashSlot(slot: Int) {
        if (slot == flashSlot) return
        flashSlot = slot
        refreshSlotRow()
        refreshFlashItemLabels()
        logLine(
            "Flash-all target slot: ${slotLabel()}" +
                if (slot == SLOT_ACTIVE) " (no suffix — same as before)"
                else " (A/B partitions flash as *${if (slot == SLOT_A) "_a" else "_b"})",
        )
    }

    /** Display label for a flash-all item under the current slot. Flash
     *  steps show the partition that will actually be flashed (boot_a
     *  when Slot A is picked); every other step type is unchanged.
     *  Derived from the item's fields, so calling it twice gives the
     *  same result. */
    private fun displayLabel(item: FlashItem): String {
        val part = item.partition ?: return item.label
        if (!item.label.startsWith("flash ")) return item.label
        val target = slotPartition(part)
        return if (item.chunks.isNotEmpty()) {
            val base = item.chunks.firstOrNull()?.filename?.substringBefore(".img_sparsechunk") ?: part
            "flash $target: $base.img (${item.chunks.size} chunks, ${item.size} bytes)"
        } else {
            "flash $target: ${item.filename}"
        }
    }

    /** Re-label every loaded flash-all item for the current slot, so the
     *  checkboxes show the partition that will actually be flashed.
     *  Checked state is kept (showFlashItems reads item.checked).
     *  No-op when nothing is loaded yet. */
    private fun refreshFlashItemLabels() {
        if (flashItems.isEmpty()) return
        showFlashItems(flashItems.toList(), flashAllSource)
    }

    private fun showFlashItems(items: List<FlashItem>, source: String) {
        flashAllSource = source
        flashItems.clear()
        flashItems.addAll(items)
        checkBoxes.clear()
        flashAllBox.removeAllViews()
        flashAllLabel.text = "$source — ${items.size} steps."
        if (items.isEmpty()) {
            flashAllLabel.text = "$source — no files found."
            return
        }
        for (item in items) {
            // The folder may have been picked after a slot was chosen —
            // label the steps for the current slot at load time too.
            if (item.label.startsWith("flash ")) item.label = displayLabel(item)
            val cb = UiStyle.styledCheckBox(
                this,
                (if (item.risky) "! " else "") + item.label +
                    if (item.size > 0) "  (${item.size} bytes)" else "",
                item.checked,
            ) { checked -> item.checked = checked }
            checkBoxes.add(cb)
            flashAllBox.addView(cb)
        }
        logLine("Folder loaded: ${items.size} steps ($source)")
    }

    private fun flashSelected() {
        val selected = flashItems.filter { it.checked }
        if (selected.isEmpty()) { toast("Select at least one step first"); return }
        if (!writeGate()) return
        val summary = selected.joinToString("\n") { "• ${it.label}" }
        confirm(
            "Flash ${selected.size} step(s)?",
            "$summary\n\n" +
                "Steps run in order. The run stops on the first failure. There is no backup.",
        ) {
            Thread {
                acquireWake()
                flashAllRunning = true
                flashAllOversize.clear()
                try {
                    for ((i, item) in selected.withIndex()) {
                        // 2.0.13: determinate progress — step i of N.
                        // 2.0.14: the counter text ticks up with it.
                        animateFlashAllProgress(i, selected.size)
                        val ok = runFlashItem(item)
                        if (!ok) {
                            logLine("STOPPED after failure: ${item.label}")
                            runOnUiThread { toast("Stopped — a step failed. See log.") }
                            return@Thread
                        }
                    }
                    animateFlashAllProgress(selected.size, selected.size)
                    logLine("Flash-all done: ${selected.size} step(s) OK")
                    runOnUiThread { toast("Flash-all done") }
                } finally {
                    // 2.0.14: one summary line when any file was
                    // bigger than its partition (flashed anyway).
                    if (flashAllOversize.isNotEmpty()) {
                        logLine(
                            "Size check: ${flashAllOversize.size} file(s) bigger than their partition " +
                                "(${flashAllOversize.joinToString(", ")}) — flashed anyway",
                        )
                    }
                    flashAllRunning = false
                    releaseWake()
                }
            }.start()
        }
    }

    /** 2.0.14: flash-all progress — the determinate strip fills to
     *  done/total and the counter text ticks up to match (~250ms).
     *  Animations off: both set instantly. UI work is posted. */
    private fun animateFlashAllProgress(done: Int, total: Int) {
        runOnUiThread {
            val targetFrac = if (total > 0) done.toFloat() / total else 1f
            flashAllTick?.cancel()
            if (!UiStyle.animationsEnabled) {
                progressStrip.showDeterminate(targetFrac)
                flashAllProgressText.text = "Step $done of $total"
                return@runOnUiThread
            }
            val fromStep = flashAllProgressText.tag as? Int ?: 0
            val fromFrac = if (total > 0) fromStep.toFloat() / total else 0f
            flashAllTick = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250
                addUpdateListener {
                    val f = it.animatedValue as Float
                    progressStrip.showDeterminate(fromFrac + (targetFrac - fromFrac) * f)
                    val shown = (fromStep + (done - fromStep) * f).toInt().coerceIn(0, total)
                    flashAllProgressText.text = "Step $shown of $total"
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(anim: android.animation.Animator) {
                        flashAllProgressText.text = "Step $done of $total"
                    }
                })
                start()
            }
            flashAllProgressText.tag = done
        }
    }

    /** Run one flash-all step. Returns false on failure (caller stops the run). */
    private fun runFlashItem(item: FlashItem): Boolean {
        val label = item.label
        logLine("== $label")
        // Unsupported steps stop the run rather than being skipped silently.
        if (label.startsWith("UNSUPPORTED STEP") || label.startsWith("MISSING FILE")) {
            logLine("FAILED: $label")
            return false
        }
        // Grouped sparsechunk item: flash each chunk in order, stop on failure.
        if (item.chunks.isNotEmpty()) {
            for (chunk in item.chunks) {
                if (!runFlashItem(chunk)) return false
            }
            logLine("OK: $label")
            return true
        }
        val args: List<String> = when {
            label.startsWith("flash ") -> {
                val uri = item.uri ?: return false.also { logLine("FAILED: no file for $label") }
                val staged = stageFile(uri, item.filename ?: "image.img")
                    ?: return false.also { logLine("FAILED: could not stage ${item.filename}") }
                val (file, sha) = staged
                logLine("staged ${item.filename} sha256=$sha")
                // 2.0.6: the picked slot, applied here — this is the line
                // that decides the real fastboot partition. A/B names get
                // the suffix (boot -> boot_a); anything else goes unchanged.
                val target = slotPartition(item.partition!!)
                if (target != item.partition) logLine("slot ${slotLabel()}: ${item.partition} becomes $target")
                // 2.0.14: size check per step — sizes are logged;
                // oversize steps are collected for one summary line
                // at the end of the run. No dialog (too noisy here)
                // and the flash proceeds either way.
                val partSize = partitionSize(target)
                if (partSize != null) {
                    logLine("Size check: ${item.filename} ${file.length()} bytes, partition $target $partSize bytes")
                    if (file.length() > partSize) flashAllOversize.add(target)
                }
                listOf("flash", target, file.absolutePath)
            }
            label.startsWith("erase ") -> {
                // 2.0.12: erase of an A/B partition hits the picked
                // slot's copy, same as flash.
                val target = slotPartition(item.partition!!)
                if (target != item.partition) logLine("slot ${slotLabel()}: ${item.partition} becomes $target")
                listOf("erase", target)
            }
            label.startsWith("oem ") -> listOf("oem", label.removePrefix("oem ").trim())
            label.startsWith("unlock") -> {
                val key = label.removePrefix("unlock").trim()
                if (key.isEmpty() || key == "(no key in xml)") {
                    logLine("FAILED: unlock step has no key — put the key in the xml step or unlock from the Unlock section")
                    return false
                }
                listOf("oem", "unlock", key)
            }
            label == "lock bootloader" -> listOf("oem", "lock")
            label == "reboot" -> listOf("reboot")
            label == "reboot-bootloader" -> listOf("reboot", "bootloader")
            label.startsWith("getvar ") -> listOf("getvar", label.removePrefix("getvar ").trim())
            else -> return false.also { logLine("FAILED: unknown step $label") }
        }
        val r = Fastboot.run(this, args) { logLine(it) }
        logLine(if (r.ok) "OK: $label" else "FAILED: $label (exit ${r.exitCode})")
        return r.ok
    }

    /** Run pre-staged single-flash steps (used by flashSingle).
     *  2.0.12: the picked slot applies to every "flash" op here too —
     *  before this, only Flash-all honored the picker, so Slot B +
     *  quick-flash silently flashed the active slot. [applySlot]=false
     *  is the explicit bypass for callers whose partition name already
     *  encodes the slot (valFlashLk's lk / lk_a / lk_b buttons) or is typed
     *  raw on purpose (Extras). Log lines show the effective name. */
    private fun runFlashSteps(steps: List<Triple<String, String, File>>, applySlot: Boolean = true) {
        if (!writeGate()) return
        Thread {
            // 2.0.25: the wake lock and the whole run sit inside one
            // catch — an uncaught exception on this thread used to
            // force-close the app mid-flash with nothing in the log.
            try {
                acquireWake()
                for ((op, part, file) in steps) {
                    val effPart = if (applySlot && op == "flash") slotPartition(part) else part
                    if (effPart != part) logLine("slot ${slotLabel()}: $part becomes $effPart")
                    if (op == "flash") {
                        // 2.0.14: partition-size check. A failed getvar
                        // (null) never blocks; an oversize file asks
                        // first — declining skips the flash.
                        val partSize = partitionSize(effPart)
                        if (partSize != null) {
                            logLine("Size check: file ${file.length()} bytes, partition $effPart $partSize bytes")
                            if (file.length() > partSize) {
                                val go = confirmBlocking(
                                    "File is bigger than the partition",
                                    "File: ${file.length()} bytes\nPartition $effPart: $partSize bytes\n\nFlash anyway?",
                                )
                                if (!go) {
                                    logLine("Skipped $effPart — file bigger than partition (declined)")
                                    runOnUiThread { toast("Flash skipped — see log") }
                                    return@Thread
                                }
                            }
                        } else {
                            logLine("Size check: no partition-size answer for $effPart — continuing")
                        }
                        // 2.0.14: optional pre-flash backup (toggle,
                        // default off). Pulls the target partition to
                        // Download/MotoFlasher/backups/ first; a failed
                        // backup asks before flashing, never blocks.
                        if (autoBackup) {
                            logLine("Backing up $effPart before flash…")
                            val backupOk = backupPartition(effPart)
                            if (!backupOk) {
                                val go = confirmBlocking(
                                    "Backup failed",
                                    "Could not back up $effPart.\n\nFlash anyway?",
                                )
                                if (!go) {
                                    logLine("Skipped $effPart — backup failed (declined)")
                                    runOnUiThread { toast("Flash skipped — see log") }
                                    return@Thread
                                }
                            }
                        }
                    }
                    logLine("== $op $effPart from ${file.name}")
                    val r = Fastboot.run(this, listOf(op, effPart, file.absolutePath)) { logLine(it) }
                    if (!r.ok) {
                        logLine("FAILED: $op $effPart (exit ${r.exitCode})")
                        runOnUiThread { toast("Flash failed — see log") }
                        return@Thread
                    }
                    logLine("OK: $op $effPart")
                }
                runOnUiThread { toast("Flash done") }
            } catch (e: Exception) {
                logLine("ERROR during flash: ${e.message}")
                runOnUiThread { toast("Flash failed — see log") }
            } finally {
                releaseWake()
            }
        }.start()
    }

    /** 2.0.14: pull [part] off the target and publish it to
     *  Download/MotoFlasher/backups/<part>-<timestamp>.img.
     *  True only when the backup file actually landed. */
    private fun backupPartition(part: String): Boolean {
        if (!Adb.isInstalled(this)) {
            val err = Adb.install(this)
            if (err != null) {
                logLine("Backup failed: $err")
                return false
            }
        }
        // 2.0.23: no pulls/ publish here — the backup publishes to
        // backups/ itself below.
        val pulled = pullPartitionBlocking(part, null) ?: run {
            logLine("Backup failed: could not pull $part off the target — ${lastPullError ?: "see the full output in the log above"}")
            return false
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val published = BromDownloads.publish(this, pulled, "backups", "$part-$stamp.img") { logLine(it) }
        if (published == null) {
            logLine("Backup failed: could not publish $part backup to Download/MotoFlasher/backups/")
            return false
        }
        logLine("Backup saved: ${published.absolutePath} (${published.length()} bytes)")
        return true
    }

    override fun onDestroy() {
        // 2.0.13: stop the watcher and every animator so nothing
        // outlives the screen.
        stopWatcher()
        if (::progressStrip.isInitialized) progressStrip.hide()
        stopBoltPulse()
        valChipPulse?.cancel()
        valChipPulse = null
        // 2.0.14: shimmer, flash-all tick, chip fades, verdict mark.
        stopShimmer()
        flashAllTick?.cancel()
        flashAllTick = null
        UiStyle.cancelChipFades()
        if (::statusMark.isInitialized) statusMark.clear()
        UiStyle.stopLedPulse(statusText)
        UiStyle.stopLedPulse(deviceText)
        // 2.0.18: kill the logcat / record streams and their pulses
        // so no adb process outlives the screen.
        logcatProc?.destroyForcibly()
        logcatProc = null
        recordProc?.destroyForcibly()
        recordProc = null
        logcatHandler.removeCallbacks(logcatDrain)
        logcatPulse?.cancel()
        recordPulse?.cancel()
        for ((_, a) in buttonPulses) a.cancel()
        buttonPulses.clear()
        releaseWake()
        super.onDestroy()
    }
}
