package com.cronch.motoflasher

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Moto Flasher — phonk / cyberpunk bleak look for the programmatic UI.
 *
 * 2.0.11 GUI revamp: near-black gritty background, angular buttons
 * (sharp corners, dark fill, thin neon border, uppercase labels,
 * pressed = solid accent fill), sharp-cornered cards with thin
 * borders, solid neon headings instead of rainbow everywhere. Phonk
 * palette: deep purple/black base, blood-red + magenta accents.
 * Exo 2 font (bundled in assets/fonts/Exo2.ttf, loaded with a system
 * fallback), used hard: uppercase, letter-spaced headers. A gradient
 * stays on the main logo banner only. Styling only: no behavior
 * lives here, no gates, no flashing logic. Buttons are colored by
 * role — magenta = action, red = destructive, purple = query,
 * cyan = BROM. No emojis anywhere in the app (Kyle's order 2026-11-27) —
 * waiting states are plain words.
 *
 * App shell: a top app bar (logo banner + version + root status,
 * name shown ONCE) and a bottom tab bar (Home / Flash / BROM / Val /
 * ADB / Extras / More). All dialogs, checkboxes and the log row are
 * themed here too, so nothing is left stock.
 *
 * 2.0.12 GUI overhaul (Kyle: 2.0.11 "looks cheap like ai made it"):
 * one accent per theme used sparingly (active tab, section headers,
 * primary buttons), everything else desaturated grays; chamfered
 * buttons (cut corners, custom drawable, accent left bar on primary
 * actions); layered panels (gradient page bg, panel + 1px border +
 * top highlight); condensed uppercase headings; rebuilt bottom tab
 * bar (64dp+, Canvas-drawn geometric icons, solid accent active
 * block, 2dp accent top line); status LEDs beside key status lines.
 * Skin only — no behavior lives here.
 */
object UiStyle {
    // Palette (2.0.11 phonk/cyberpunk: near-black base, magenta + blood-red
    // accents, cyan secondary). Colours are vars, not vals — applyTheme()
    // swaps the whole palette at startup (persisted pick) and every UI
    // builder below reads them at call time, so a theme change is a
    // recreate away. MAGENTA is the primary action colour in every theme,
    // even when the theme's accent is not literally magenta (Ember =
    // orange-red, Frost = blue). CYAN is the secondary accent.
    var BG: Int = 0xFF07040C.toInt()
    var CARD: Int = 0xFF110A1D.toInt()
    // 2.0.12: borders/secondary are desaturated grays now — the accent
    // (MAGENTA var, theme-swapped) is the only saturated color besides
    // semantic red/green/amber and the logo.
    var CARD_STROKE: Int = 0xFF4A4458.toInt()
    var TEXT: Int = 0xFFF5EFFF.toInt()
    var TEXT_DIM: Int = 0xFFA79FB5.toInt()
    var MAGENTA: Int = 0xFFFF2E88.toInt()
    var MAGENTA_PRESSED: Int = 0xFFD11B6E.toInt()
    var PURPLE: Int = 0xFF9A93A8.toInt()
    var CYAN: Int = 0xFF00E5FF.toInt()
    var CYAN_DIM: Int = 0xFF00B8D4.toInt()
    var SUN_TOP: Int = 0xFFFF2E88.toInt()
    var SUN_MID: Int = 0xFFFF7A18.toInt()
    var SUN_BOTTOM: Int = 0xFFFFD600.toInt()
    var DANGER: Int = 0xFFE8112D.toInt()
    var DANGER_PRESSED: Int = 0xFFA30D20.toInt()
    var GHOST: Int = 0xFF1E1B26.toInt()
    var GHOST_PRESSED: Int = 0xFF2E2A3A.toInt()
    var GREEN: Int = 0xFF69F0AE.toInt()
    var AMBER: Int = 0xFFFFD600.toInt()
    var RED: Int = 0xFFFF5252.toInt()
    // 2.0.12: status LED "unknown" gray + dark text/icon on solid accent.
    var LED_OFF: Int = 0xFF6B6B6B.toInt()
    var ON_ACCENT: Int = 0xFF0A0A0E.toInt()
    var LOG_BG: Int = 0xFF050208.toInt()
    var LOG_TEXT: Int = 0xFF4DFF88.toInt()
    // Input-field fill + hint (follow the card colour per theme).
    var INPUT_BG: Int = 0xFF160C28.toInt()
    var INPUT_HINT: Int = 0xFF9A86C2.toInt()

    // 2.0.14: master animation switch (Settings, persisted). OFF
    // disables every animation: the progress strip still shows as a
    // static fill, LEDs stay solid, no pulses / shimmers / entrances /
    // press dips / fades. MainActivity sets this from prefs at
    // startup and on toggle; every animation helper below checks it
    // at call time so the toggle applies immediately.
    var animationsEnabled: Boolean = true

    /** Themes. "neon" is the default — the 2.0.11 phonk/cyberpunk look.
     *  2.0.15 adds bloodline (deep red), toxic (lime green), icebox
     *  (ice cyan), goldrush (amber/gold) and mono (white/gray) —
     *  same one-accent-on-near-black language. */
    val THEMES = listOf("neon", "ember", "frost", "bloodline", "toxic", "icebox", "goldrush", "mono")

    fun applyTheme(name: String) {
        when (name) {
            "ember" -> {
                BG = 0xFF0D0503.toInt(); CARD = 0xFF1E0D07.toInt(); CARD_STROKE = 0xFF57463E.toInt()
                TEXT = 0xFFFFF1E6.toInt(); TEXT_DIM = 0xFFB3A196.toInt()
                MAGENTA = 0xFFFF5722.toInt(); MAGENTA_PRESSED = 0xFFD84315.toInt()
                PURPLE = 0xFFA89890.toInt(); CYAN = 0xFFFFD600.toInt(); CYAN_DIM = 0xFFFFAB00.toInt()
                SUN_TOP = 0xFFFF5722.toInt(); SUN_MID = 0xFFFF7A18.toInt(); SUN_BOTTOM = 0xFFFFD600.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF241B16.toInt(); GHOST_PRESSED = 0xFF38291F.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF080302.toInt(); LOG_TEXT = 0xFFFFAB91.toInt()
                INPUT_BG = 0xFF241005.toInt(); INPUT_HINT = 0xFFC08A6E.toInt()
            }
            "frost" -> {
                BG = 0xFF030A10.toInt(); CARD = 0xFF0A1A28.toInt(); CARD_STROKE = 0xFF3D5266.toInt()
                TEXT = 0xFFEAF6FF.toInt(); TEXT_DIM = 0xFF9FB2C2.toInt()
                MAGENTA = 0xFF00B0FF.toInt(); MAGENTA_PRESSED = 0xFF0077C2.toInt()
                PURPLE = 0xFF8FA3B5.toInt(); CYAN = 0xFF40C4FF.toInt(); CYAN_DIM = 0xFF0091EA.toInt()
                SUN_TOP = 0xFF00B0FF.toInt(); SUN_MID = 0xFF2979FF.toInt(); SUN_BOTTOM = 0xFF7C4DFF.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF16222E.toInt(); GHOST_PRESSED = 0xFF22364A.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF02080F.toInt(); LOG_TEXT = 0xFF4DFF88.toInt()
                INPUT_BG = 0xFF0A1F33.toInt(); INPUT_HINT = 0xFF6E93B0.toInt()
            }
            "bloodline" -> { // 2.0.15: deep red on near-black
                BG = 0xFF0C0305.toInt(); CARD = 0xFF1C0A10.toInt(); CARD_STROKE = 0xFF574048.toInt()
                TEXT = 0xFFFFEDEE.toInt(); TEXT_DIM = 0xFFB39AA0.toInt()
                MAGENTA = 0xFFFF1744.toInt(); MAGENTA_PRESSED = 0xFFC4001D.toInt()
                PURPLE = 0xFFA88F96.toInt(); CYAN = 0xFFFF5252.toInt(); CYAN_DIM = 0xFFD32F2F.toInt()
                SUN_TOP = 0xFFFF1744.toInt(); SUN_MID = 0xFFFF5252.toInt(); SUN_BOTTOM = 0xFFFF8A80.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF261419.toInt(); GHOST_PRESSED = 0xFF3A2029.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF080203.toInt(); LOG_TEXT = 0xFFFF8A80.toInt()
                INPUT_BG = 0xFF240810.toInt(); INPUT_HINT = 0xFFC27A86.toInt()
            }
            "toxic" -> { // 2.0.15: lime green on near-black
                BG = 0xFF050A02.toInt(); CARD = 0xFF101C07.toInt(); CARD_STROKE = 0xFF4A5C3D.toInt()
                TEXT = 0xFFF2FFE8.toInt(); TEXT_DIM = 0xFFA3B396.toInt()
                MAGENTA = 0xFF76FF03.toInt(); MAGENTA_PRESSED = 0xFF64DD17.toInt()
                PURPLE = 0xFF93A88C.toInt(); CYAN = 0xFFC6FF00.toInt(); CYAN_DIM = 0xFFAEEA00.toInt()
                SUN_TOP = 0xFF76FF03.toInt(); SUN_MID = 0xFFC6FF00.toInt(); SUN_BOTTOM = 0xFFEEFF41.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF1A2412.toInt(); GHOST_PRESSED = 0xFF28361C.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF030802.toInt(); LOG_TEXT = 0xFFB2FF59.toInt()
                INPUT_BG = 0xFF16240A.toInt(); INPUT_HINT = 0xFF8FB573.toInt()
            }
            "icebox" -> { // 2.0.15: ice cyan on near-black
                BG = 0xFF020A0C.toInt(); CARD = 0xFF081A1E.toInt(); CARD_STROKE = 0xFF3D5A5E.toInt()
                TEXT = 0xFFE8FDFF.toInt(); TEXT_DIM = 0xFF9AB8BC.toInt()
                MAGENTA = 0xFF18FFFF.toInt(); MAGENTA_PRESSED = 0xFF00B8D4.toInt()
                PURPLE = 0xFF8FA8AD.toInt(); CYAN = 0xFF84FFFF.toInt(); CYAN_DIM = 0xFF4DD0E1.toInt()
                SUN_TOP = 0xFF18FFFF.toInt(); SUN_MID = 0xFF84FFFF.toInt(); SUN_BOTTOM = 0xFFE0F7FA.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF122227.toInt(); GHOST_PRESSED = 0xFF1D333A.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF01080A.toInt(); LOG_TEXT = 0xFF84FFFF.toInt()
                INPUT_BG = 0xFF0A2126.toInt(); INPUT_HINT = 0xFF6E9AA3.toInt()
            }
            "goldrush" -> { // 2.0.15: amber/gold on near-black
                BG = 0xFF0C0802.toInt(); CARD = 0xFF1E1607.toInt(); CARD_STROKE = 0xFF5C4E38.toInt()
                TEXT = 0xFFFFF6E0.toInt(); TEXT_DIM = 0xFFB8A888.toInt()
                MAGENTA = 0xFFFFC400.toInt(); MAGENTA_PRESSED = 0xFFFF8F00.toInt()
                PURPLE = 0xFFADA08C.toInt(); CYAN = 0xFFFFD740.toInt(); CYAN_DIM = 0xFFFFAB00.toInt()
                SUN_TOP = 0xFFFFC400.toInt(); SUN_MID = 0xFFFFD740.toInt(); SUN_BOTTOM = 0xFFFFECB3.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF261E10.toInt(); GHOST_PRESSED = 0xFF3A2E1A.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF080602.toInt(); LOG_TEXT = 0xFFFFD740.toInt()
                INPUT_BG = 0xFF241A08.toInt(); INPUT_HINT = 0xFFC2A15E.toInt()
            }
            "mono" -> { // 2.0.15: white/gray, no accent color
                BG = 0xFF0A0A0A.toInt(); CARD = 0xFF161616.toInt(); CARD_STROKE = 0xFF4D4D4D.toInt()
                TEXT = 0xFFFFFFFF.toInt(); TEXT_DIM = 0xFFA6A6A6.toInt()
                MAGENTA = 0xFFF5F5F5.toInt(); MAGENTA_PRESSED = 0xFFBDBDBD.toInt()
                PURPLE = 0xFF9E9E9E.toInt(); CYAN = 0xFFE0E0E0.toInt(); CYAN_DIM = 0xFFBDBDBD.toInt()
                SUN_TOP = 0xFFF5F5F5.toInt(); SUN_MID = 0xFFBDBDBD.toInt(); SUN_BOTTOM = 0xFF757575.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF1F1F1F.toInt(); GHOST_PRESSED = 0xFF303030.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF050505.toInt(); LOG_TEXT = 0xFFE0E0E0.toInt()
                INPUT_BG = 0xFF1A1A1A.toInt(); INPUT_HINT = 0xFF8C8C8C.toInt()
            }
            else -> { // neon (default): phonk / cyberpunk bleak
                BG = 0xFF07040C.toInt(); CARD = 0xFF110A1D.toInt(); CARD_STROKE = 0xFF4A4458.toInt()
                TEXT = 0xFFF5EFFF.toInt(); TEXT_DIM = 0xFFA79FB5.toInt()
                MAGENTA = 0xFFFF2E88.toInt(); MAGENTA_PRESSED = 0xFFD11B6E.toInt()
                PURPLE = 0xFF9A93A8.toInt(); CYAN = 0xFF00E5FF.toInt(); CYAN_DIM = 0xFF00B8D4.toInt()
                SUN_TOP = 0xFFFF2E88.toInt(); SUN_MID = 0xFFFF7A18.toInt(); SUN_BOTTOM = 0xFFFFD600.toInt()
                DANGER = 0xFFE8112D.toInt(); DANGER_PRESSED = 0xFFA30D20.toInt()
                GHOST = 0xFF1E1B26.toInt(); GHOST_PRESSED = 0xFF2E2A3A.toInt()
                GREEN = 0xFF69F0AE.toInt(); AMBER = 0xFFFFD600.toInt(); RED = 0xFFFF5252.toInt()
                LOG_BG = 0xFF050208.toInt(); LOG_TEXT = 0xFF4DFF88.toInt()
                INPUT_BG = 0xFF160C28.toInt(); INPUT_HINT = 0xFF9A86C2.toInt()
            }
        }
    }

    /** Rainbow ramp for banner / section-title text (magenta → orange → yellow → green → cyan → purple). */
    val RAINBOW: IntArray = intArrayOf(
        0xFFFF2E88.toInt(), 0xFFFF7A18.toInt(), 0xFFFFD600.toInt(),
        0xFF69F0AE.toInt(), 0xFF00E5FF.toInt(), 0xFF7B2FFF.toInt(),
        0xFFFF2E88.toInt(),
    )

    enum class Status { OK, WAIT, FAIL, INFO }

    private var exo2: Typeface? = null
    private var exo2Tried = false

    /** Exo 2 from assets/fonts/Exo2.ttf; null when the asset is missing (callers fall back). */
    fun exo(ctx: Context): Typeface? {
        if (!exo2Tried) {
            exo2Tried = true
            exo2 = try {
                Typeface.createFromAsset(ctx.assets, "fonts/Exo2.ttf")
            } catch (_: Exception) {
                null
            }
        }
        return exo2
    }

    /** Apply Exo 2 (or bold sans fallback) to a TextView. */
    fun applyFont(ctx: Context, v: TextView, bold: Boolean = false) {
        val f = exo(ctx)
        if (f != null) v.typeface = if (bold) Typeface.create(f, Typeface.BOLD) else f
        else v.setTypeface(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    /** 2.0.12: headings get a condensed feel — sans-serif-condensed
     *  bold where the device has it (Typeface.create falls back to the
     *  default sans when the family is missing, never throws). */
    fun applyHeadingFont(v: TextView) {
        v.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }

    /** Rainbow per-character span, like the neon LK banner text. */
    fun rainbow(text: String): CharSequence {
        if (text.isEmpty()) return text
        val span = SpannableString(text)
        for (i in text.indices) {
            val pos = i.toFloat() / maxOf(1, text.length - 1).toFloat() * (RAINBOW.size - 1)
            val idx = pos.toInt().coerceIn(0, RAINBOW.size - 2)
            val frac = pos - idx
            val c = blend(RAINBOW[idx], RAINBOW[idx + 1], frac)
            span.setSpan(ForegroundColorSpan(c), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return span
    }

    private fun blend(a: Int, b: Int, f: Float): Int {
        fun ch(c: Int, shift: Int): Int = (c shr shift) and 0xFF
        val r = (ch(a, 16) + (ch(b, 16) - ch(a, 16)) * f).roundToInt()
        val g = (ch(a, 8) + (ch(b, 8) - ch(a, 8)) * f).roundToInt()
        val bl = (ch(a, 0) + (ch(b, 0) - ch(a, 0)) * f).roundToInt()
        return Color.rgb(r, g, bl)
    }

    /**
     * 2.0.12: chamfered button background — cut corners (~6dp), dark
     * fill (accent blended toward black), 1.5dp border in the accent
     * colour, optional 3dp accent bar on the left edge (primary
     * actions). Pressed = solid accent fill (invert). Custom drawable:
     * GradientDrawable cannot cut corners.
     *
     * 2.0.24 detail pass (Kyle: the flat fill read generic): the fill
     * is a subtle vertical gradient (fill → fillBottom, a step
     * darker), with a 1px highlight line just inside the top edge
     * and a 1px shade line just inside the bottom edge — machined
     * depth, same chamfer language. fillBottom defaults to fill
     * (flat) for solid states: pressed buttons, DONE chips, the
     * active tab block.
     */
    class ChamferDrawable(
        private val fill: Int,
        private val border: Int,
        private val borderPx: Float,
        private val chamferPx: Float,
        private val leftBar: Int = 0,
        private val leftBarPx: Float = 0f,
        private val fillBottom: Int = fill,
    ) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill; style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = border; style = Paint.Style.STROKE; strokeWidth = borderPx }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = leftBar; style = Paint.Style.FILL }
        private val hlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blend(fill, Color.WHITE, 0.22f); style = Paint.Style.STROKE
            strokeWidth = maxOf(1f, borderPx * 0.66f)
        }
        private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blend(fillBottom, Color.BLACK, 0.30f); style = Paint.Style.STROKE
            strokeWidth = maxOf(1f, borderPx * 0.66f)
        }
        private val path = Path()

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            val l = bounds.left + borderPx / 2
            val t = bounds.top + borderPx / 2
            val r = bounds.right - borderPx / 2
            val b = bounds.bottom - borderPx / 2
            val c = chamferPx
            path.reset()
            path.moveTo(l + c, t)
            path.lineTo(r - c, t); path.lineTo(r, t + c)
            path.lineTo(r, b - c); path.lineTo(r - c, b)
            path.lineTo(l + c, b); path.lineTo(l, b - c)
            path.lineTo(l, t + c)
            path.close()
            fillPaint.shader = if (fillBottom != fill) {
                android.graphics.LinearGradient(
                    0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
                    fill, fillBottom, android.graphics.Shader.TileMode.CLAMP,
                )
            } else {
                null
            }
        }

        override fun draw(canvas: Canvas) {
            canvas.drawPath(path, fillPaint)
            canvas.save()
            canvas.clipPath(path)
            if (leftBarPx > 0f) {
                canvas.drawRect(
                    bounds.left.toFloat(), bounds.top.toFloat(),
                    bounds.left + leftBarPx, bounds.bottom.toFloat(), barPaint,
                )
            }
            // 2.0.24: machined edges — highlight inside the top,
            // shade inside the bottom, both clipped to the chamfer.
            val hlY = bounds.top + borderPx + hlPaint.strokeWidth / 2
            val shY = bounds.bottom - borderPx - shadePaint.strokeWidth / 2
            if (shY > hlY) {
                canvas.drawLine(bounds.left.toFloat(), hlY, bounds.right.toFloat(), hlY, hlPaint)
                canvas.drawLine(bounds.left.toFloat(), shY, bounds.right.toFloat(), shY, shadePaint)
            }
            canvas.restore()
            canvas.drawPath(path, borderPaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha; borderPaint.alpha = alpha; barPaint.alpha = alpha
            hlPaint.alpha = alpha; shadePaint.alpha = alpha
        }

        override fun setColorFilter(cf: ColorFilter?) {
            fillPaint.colorFilter = cf; borderPaint.colorFilter = cf; barPaint.colorFilter = cf
            hlPaint.colorFilter = cf; shadePaint.colorFilter = cf
        }

        @Deprecated("deprecated in API 29")
        override fun getOpacity(): Int = PixelFormat.OPAQUE

        /** 2.0.24: shadow outline follows the chamfered shape, so
         *  elevation shadows (see lift) hug the cut corners instead
         *  of casting a plain rectangle. The chamfered rect is
         *  convex, which setConvexPath requires. */
        override fun getOutline(outline: android.graphics.Outline) {
            if (path.isEmpty) {
                super.getOutline(outline)
                return
            }
            outline.setConvexPath(path)
        }
    }

    /**
     * 2.0.12: layered panel — fill one step lighter than the page,
     * 1px border, lighter 1px highlight along the top edge for depth.
     */
    class PanelDrawable(
        private val fill: Int,
        border: Int,
        private val highlight: Int,
        private val radiusPx: Float,
        private val borderPx: Float,
    ) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill; style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = border; style = Paint.Style.STROKE; strokeWidth = borderPx }
        private val hlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = highlight; style = Paint.Style.STROKE; strokeWidth = borderPx }

        /** 2.0.13: settable so the DEVICE card can flash its border
         *  in the accent colour when a device connects. */
        var borderColor: Int = border
            set(v) {
                field = v
                borderPaint.color = v
                invalidateSelf()
            }

        /** 2.0.14: shimmer position along the top edge while an
         *  operation runs (0..1, accent segment sweeping left to
         *  right). Negative = no shimmer. MainActivity drives it. */
        var shimmerPhase: Float = -1f
            set(v) {
                field = v
                invalidateSelf()
            }

        private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = borderPx * 2f
            strokeCap = Paint.Cap.ROUND
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val r = RectF(
                b.left + borderPx / 2, b.top + borderPx / 2,
                b.right - borderPx / 2, b.bottom - borderPx / 2,
            )
            canvas.drawRoundRect(r, radiusPx, radiusPx, fillPaint)
            canvas.drawRoundRect(r, radiusPx, radiusPx, borderPaint)
            canvas.drawLine(r.left + radiusPx, r.top + borderPx, r.right - radiusPx, r.top + borderPx, hlPaint)
            if (shimmerPhase >= 0f) {
                // Accent segment (25% of the top edge) travelling
                // left to right, clipped to the highlight span.
                val x0 = r.left + radiusPx
                val x1 = r.right - radiusPx
                val len = x1 - x0
                if (len > 0f) {
                    val seg = len * 0.25f
                    val sx = x0 - seg + (len + seg) * shimmerPhase
                    shimmerPaint.color = MAGENTA
                    canvas.save()
                    canvas.clipRect(x0, r.top, x1, r.top + borderPx * 3f)
                    canvas.drawLine(sx, r.top + borderPx, sx + seg, r.top + borderPx, shimmerPaint)
                    canvas.restore()
                }
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha; borderPaint.alpha = alpha; hlPaint.alpha = alpha
        }

        override fun setColorFilter(cf: ColorFilter?) {
            fillPaint.colorFilter = cf; borderPaint.colorFilter = cf; hlPaint.colorFilter = cf
        }

        @Deprecated("deprecated in API 29")
        override fun getOpacity(): Int = PixelFormat.OPAQUE

        /** 2.0.24: shadow outline = the panel's rounded rect, so
         *  card elevation shadows match the panel shape. */
        override fun getOutline(outline: android.graphics.Outline) {
            val b = bounds
            if (b.isEmpty) {
                super.getOutline(outline)
                return
            }
            val p = Path()
            p.addRoundRect(
                RectF(
                    b.left + borderPx / 2, b.top + borderPx / 2,
                    b.right - borderPx / 2, b.bottom - borderPx / 2,
                ),
                radiusPx, radiusPx, Path.Direction.CW,
            )
            outline.setConvexPath(p)
        }
    }

    /** Chamfered button background, normal + pressed (invert) states.
     *  2.0.24: the normal fill eases from accent-toward-black at the
     *  top to a step darker at the bottom (gradient in
     *  ChamferDrawable); pressed stays solid accent. */
    private fun chamfered(accent: Int, pressed: Int, ctx: Context, primary: Boolean = false): StateListDrawable {
        val density = ctx.resources.displayMetrics.density
        val borderPx = 1.5f * density
        val chamferPx = ctx.dp(6).toFloat()
        val barPx = if (primary) ctx.dp(3).toFloat() else 0f
        // 2.0.25: subtler gradient (was 0.74 → 0.88, read muddy) —
        // a gentle top-light falloff, closer to machined metal.
        val normal = ChamferDrawable(
            blend(accent, Color.BLACK, 0.80f), accent, borderPx, chamferPx, accent, barPx,
            fillBottom = blend(accent, Color.BLACK, 0.88f),
        )
        val down = ChamferDrawable(pressed, accent, borderPx, chamferPx, accent, barPx)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), down)
            addState(intArrayOf(), normal)
        }
    }

    /** Page background: near-black with a subtle vertical gradient,
     *  darker toward the bottom. Panels sit one step lighter on top. */
    fun pageBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(BG, blend(BG, Color.BLACK, 0.55f)),
    ).apply { shape = GradientDrawable.RECTANGLE }

    /** Magenta sun gradient: the app banner background (logo only). */
    fun bannerBackground(ctx: Context): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0xFF2A0A4A.toInt(), SUN_TOP, SUN_MID, SUN_BOTTOM),
    ).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(2).toFloat()
    }

    /** App banner: rainbow title + cyan subtitle on the sun gradient. */
    fun banner(ctx: Context, title: String, subtitle: String): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bannerBackground(ctx)
            setPadding(ctx.dp(18), ctx.dp(18), ctx.dp(18), ctx.dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = ctx.dp(12) }
            addView(TextView(ctx).apply {
                text = rainbow(title)
                textSize = 30f
                setTypeface(null, Typeface.BOLD)
                applyFont(ctx, this, bold = true)
                gravity = Gravity.CENTER
                setShadowLayer(6f, 0f, 0f, 0xFF000000.toInt())
            })
            addView(TextView(ctx).apply {
                text = subtitle
                textSize = 14f
                setTextColor(Color.WHITE)
                applyFont(ctx, this)
                gravity = Gravity.CENTER
                setPadding(0, ctx.dp(4), 0, 0)
                setShadowLayer(4f, 0f, 0f, 0xFF000000.toInt())
            })
        }

    /** One section card: layered panel (fill + 1px border + top
     *  highlight), 16dp padding, 12dp gap below. */
    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = PanelDrawable(
            CARD, CARD_STROKE, blend(CARD, Color.WHITE, 0.16f),
            // 2.0.25: 4dp corner (was 2) — softer premium panel,
            // and a touch more air between cards (14dp).
            ctx.dp(4).toFloat(), ctx.dp(1).toFloat(),
        )
        // 2.0.24: cards lift off the page gradient.
        lift(this, 2, MAGENTA)
        setPadding(ctx.dp(16), ctx.dp(16), ctx.dp(16), ctx.dp(16))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = ctx.dp(14) }
    }

    /** Section header inside a card — condensed bold, accent colour,
     *  uppercase, letter-spaced. One pattern everywhere: accent text
     *  + full-width accent rule (divider below). 2.0.25: slim
     *  vertical accent bar in front of the text — a machined
     *  marker that ties the header to the button language. */
    fun sectionTitle(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        isAllCaps = true
        letterSpacing = 0.08f
        textSize = 18f
        setTextColor(MAGENTA)
        applyHeadingFont(this)
        setPadding(0, 0, 0, ctx.dp(4))
        // 2.0.25: a slim vertical accent bar instead of the old
        // square bullet — same machined language, cleaner read.
        val bullet = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dp(1).toFloat()
            setColor(MAGENTA)
            setBounds(0, 0, ctx.dp(3), ctx.dp(15))
        }
        setCompoundDrawables(bullet, null, null, null)
        compoundDrawablePadding = ctx.dp(10)
    }

    /** 2.0.24: small dim group label inside a card (Val tab groups:
     *  Patch / Unlock key / LK file / Flash). Condensed, uppercase,
     *  dim — a signpost, not a second header. */
    fun subTitle(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        isAllCaps = true
        letterSpacing = 0.1f
        textSize = 12f
        setTextColor(TEXT_DIM)
        applyHeadingFont(this)
        setPadding(0, ctx.dp(10), 0, ctx.dp(2))
    }

    /** Full-width accent rule under a section header. */
    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(MAGENTA)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(2),
            // 2.0.15: 8dp to match the 4/8/12/16 spacing rhythm
            // everywhere else (was 10dp).
        ).apply { bottomMargin = ctx.dp(8) }
    }

    /** Body/description text inside a card. */
    fun body(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        textSize = 14f
        setTextColor(TEXT_DIM)
        applyFont(ctx, this)
        setPadding(0, 0, 0, ctx.dp(8))
    }

    /** Status line (device / gate / connection readouts). */
    fun status(ctx: Context, initial: String): TextView = TextView(ctx).apply {
        text = initial
        textSize = 14f
        setTextColor(TEXT)
        applyFont(ctx, this)
        setPadding(0, ctx.dp(4), 0, ctx.dp(4))
    }

    /** Status line with a small square LED on the left (gray =
     *  unknown until setLed/setStatus says otherwise). The LED is a
     *  compound drawable, so every existing text set keeps working. */
    fun ledStatus(ctx: Context, initial: String): TextView = status(ctx, initial).apply {
        // 2.0.25: a real round LED with a machined ring, not the
        // old square glyph — square read cheap at a glance.
        val led = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(LED_OFF)
            setStroke(maxOf(1, ctx.dp(1)), blend(LED_OFF, Color.WHITE, 0.35f))
            setBounds(0, 0, ctx.dp(10), ctx.dp(10))
        }
        setCompoundDrawables(led, null, null, null)
        compoundDrawablePadding = ctx.dp(10)
    }

    /** Horizontal row with baseline alignment OFF.
     *  2.0.24: LinearLayout defaults to baselineAligned=true, which
     *  lines children up by their first text baseline instead of
     *  their tops — in a button row, a 2-line label pushes its
     *  button down below its 1-line partner and the row height
     *  (max ascent + max descent) can come out shorter than the
     *  tall button, so its bottom edge clips against the next
     *  view. That is the REBOOT SIDELOAD bug from Kyle's 2.0.23
     *  screenshot. Every horizontal row in the app goes through
     *  here now; row buttons also carry MATCH_PARENT height, so
     *  tops and bottoms line up exactly. */
    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
    }

    /** 2.0.24: real drop shadow (Kyle: buttons and cards should
     *  lift off the background). Elevation + the drawable's own
     *  outline (ChamferDrawable / PanelDrawable getOutline), spot
     *  shadow tinted with the accent at low alpha so the lift
     *  reads on the near-black cards instead of vanishing into
     *  them. Ambient shadow stays black. */
    fun lift(v: View, elevDp: Int, spot: Int) {
        v.elevation = v.context.dp(elevDp).toFloat()
        v.outlineSpotShadowColor = Color.argb(
            0x66, Color.red(spot), Color.green(spot), Color.blue(spot),
        )
        v.outlineAmbientShadowColor = Color.BLACK
    }

    /** 2.0.13: quick press feedback — scale to 0.97 on finger-down,
     *  spring back on up/cancel (~120ms). The listener never
     *  consumes the event, so clicks fire exactly as before; the
     *  pressed-state background already inverts to the accent fill. */
    fun addPressFeedback(v: View) {
        v.setOnTouchListener { view, ev ->
            // 2.0.14: the flag is checked per touch so the Settings
            // toggle applies to already-built buttons immediately.
            if (animationsEnabled) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN ->
                        view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(120).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        view.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                }
            }
            false
        }
    }

    private fun styledButton(
        ctx: Context, text: String, accent: Int, pressed: Int, fn: () -> Unit,
        row: Boolean = false, primary: Boolean = false,
    ): Button = Button(ctx).apply {
        this.text = text
        isAllCaps = true
        letterSpacing = 0.06f
        background = chamfered(accent, pressed, ctx, primary)
        // 2.0.24: drop shadow in the button's own accent.
        lift(this, 3, accent)
        setTextColor(Color.WHITE)
        applyFont(ctx, this, bold = true)
        textSize = 15f
        minHeight = ctx.dp(52)
        // 2.0.10: vertical padding. Was 0 — wrapped text in half-width
        // row buttons touched the edges and read as clipped on the S26 FE.
        setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(8))
        layoutParams = if (row) {
            // Shares a horizontal row evenly with its siblings.
            // 2.0.24: MATCH_PARENT height (was WRAP_CONTENT) — in a
            // row, a 2-line label ("REBOOT SIDELOAD") made its
            // button taller than its 1-line partner ("REBOOT EDL"),
            // and with LinearLayout's default baseline alignment the
            // taller button also sat lower and clipped against the
            // next view (Kyle's 2.0.23 screenshot). MATCH_PARENT +
            // UiStyle.row() (baselineAligned off) makes every
            // button in a row the same height, tops and bottoms
            // lined up — the same fix gridButton already had.
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                leftMargin = ctx.dp(4)
                rightMargin = ctx.dp(4)
                topMargin = ctx.dp(4)
                bottomMargin = ctx.dp(4)
            }
        } else {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = ctx.dp(4)
                bottomMargin = ctx.dp(4)
            }
        }
        addPressFeedback(this)
        setOnClickListener { fn() }
    }

    /** Primary action button (flash, pick, connect, read) — theme accent, left bar. */
    fun actionButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, MAGENTA, MAGENTA_PRESSED, fn, primary = true)

    /** Destructive button (erase, relock, unlock, write) — red, left bar. */
    fun dangerButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, DANGER, DANGER_PRESSED, fn, primary = true)

    /** Secondary button (refresh, status checks) — gray border, no bar. */
    fun ghostButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, PURPLE, GHOST_PRESSED, fn)

    /** BROM primary button (connect / blankflash runs) — theme accent, left bar. */
    fun bromButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, MAGENTA, MAGENTA_PRESSED, fn, primary = true)

    /** Secondary button sized to share a horizontal row evenly. */
    fun rowButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, PURPLE, GHOST_PRESSED, fn, row = true)

    /** Primary button sized to share a horizontal row evenly. */
    fun rowActionButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, MAGENTA, MAGENTA_PRESSED, fn, row = true, primary = true)

    /** Destructive button sized to share a horizontal row evenly. */
    fun rowDangerButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, DANGER, DANGER_PRESSED, fn, row = true, primary = true)

    /** Secondary button sized to share a horizontal row evenly. */
    fun rowGhostButton(ctx: Context, text: String, fn: () -> Unit): Button =
        styledButton(ctx, text, PURPLE, GHOST_PRESSED, fn, row = true)

    /** Theme picker button (4 per row). Same single-line recipe as
     *  the 2.0.14 Val step chips: 10sp text, tight 2dp side padding,
     *  maxLines 1 — at the old 15sp / 16dp padding the labels wrapped
     *  mid-word ("BLOO DLIN E") in the quarter-width cells. Measured
     *  in Exo 2 bold: "BLOODLINE" is ~59dp at 10sp + 0.05 letter
     *  spacing, inside the ~64dp text area of a 68dp cell at 360dp
     *  total width (11sp measured ~65dp — too wide). Height and
     *  vertical padding keep the standing 52dp / 8dp rules. */
    fun themeButton(ctx: Context, text: String, selected: Boolean, fn: () -> Unit): Button =
        Button(ctx).apply {
            this.text = text
            isAllCaps = true
            letterSpacing = 0.05f
            background = if (selected) {
                chamfered(MAGENTA, MAGENTA_PRESSED, ctx, primary = true)
            } else {
                chamfered(PURPLE, GHOST_PRESSED, ctx)
            }
            // 2.0.24: theme tiles lift like every other button.
            lift(this, 3, if (selected) MAGENTA else PURPLE)
            setTextColor(Color.WHITE)
            applyFont(ctx, this, bold = true)
            textSize = 10f
            maxLines = 1
            setSingleLine(true)
            includeFontPadding = false
            gravity = Gravity.CENTER
            minHeight = ctx.dp(52)
            setPadding(ctx.dp(2), ctx.dp(8), ctx.dp(2), ctx.dp(8))
            // 2.0.24: MATCH_PARENT height like every other row
            // button, so a theme row is one even band.
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f,
            ).apply {
                leftMargin = ctx.dp(4)
                rightMargin = ctx.dp(4)
                topMargin = ctx.dp(4)
                bottomMargin = ctx.dp(4)
            }
            addPressFeedback(this)
            setOnClickListener { fn() }
        }

    /**
     * 2.0.10: button for dense grids (Extras OEM commands, preset rows).
     * Smaller text (13sp) + tight horizontal padding so long one-word
     * labels (MRDUMP_FALLOCATE, PRINTK-RATELIMIT) fit on one line in a
     * half-width cell instead of breaking mid-word; MATCH_PARENT height
     * so both buttons in a row are the same height even when one wraps.
     * Wraps only at spaces, never mid-word at this size on the S26 FE.
     */
    fun gridButton(ctx: Context, text: String, fn: () -> Unit): Button = Button(ctx).apply {
        this.text = text
        isAllCaps = true
        letterSpacing = 0.04f
        background = chamfered(PURPLE, GHOST_PRESSED, ctx)
        lift(this, 3, PURPLE) // 2.0.24: drop shadow
        setTextColor(Color.WHITE)
        applyFont(ctx, this, bold = true)
        textSize = 13f
        // 2.0.15: aligned with styledButton — 52dp min height,
        // 8dp vertical padding (was 48dp / 10dp).
        minHeight = ctx.dp(52)
        setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8))
        layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f,
        ).apply {
            leftMargin = ctx.dp(4)
            rightMargin = ctx.dp(4)
            topMargin = ctx.dp(4)
            bottomMargin = ctx.dp(4)
        }
        addPressFeedback(this)
        setOnClickListener { fn() }
    }

    /** 2.0.24: primary (accent + left bar) version of gridButton —
     *  same 13sp / tight padding / MATCH_PARENT height recipe for
     *  dense 3-across rows (Val "Flash LK to lk / lk_a / lk_b"). */
    fun gridActionButton(ctx: Context, text: String, fn: () -> Unit): Button = Button(ctx).apply {
        this.text = text
        isAllCaps = true
        letterSpacing = 0.04f
        background = chamfered(MAGENTA, MAGENTA_PRESSED, ctx, primary = true)
        lift(this, 3, MAGENTA) // 2.0.24: drop shadow
        setTextColor(Color.WHITE)
        applyFont(ctx, this, bold = true)
        textSize = 13f
        minHeight = ctx.dp(52)
        setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8))
        layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f,
        ).apply {
            leftMargin = ctx.dp(4)
            rightMargin = ctx.dp(4)
            topMargin = ctx.dp(4)
            bottomMargin = ctx.dp(4)
        }
        addPressFeedback(this)
        setOnClickListener { fn() }
    }

    /** Themed checkbox: light Exo 2 text on the dark card, magenta tick. */
    fun styledCheckBox(ctx: Context, text: String, checked: Boolean, onChange: (Boolean) -> Unit): CheckBox =
        CheckBox(ctx).apply {
            this.text = text
            isChecked = checked
            setTextColor(TEXT)
            applyFont(ctx, this)
            buttonTintList = ColorStateList.valueOf(MAGENTA)
            setOnCheckedChangeListener { _, c -> onChange(c) }
        }

    /** Dark chamfered input with a gray border. Fill + hint follow the theme. */
    fun input(ctx: Context, hint: String, initial: String? = null): EditText =
        EditText(ctx).apply {
            this.hint = hint
            if (initial != null) setText(initial)
            background = ChamferDrawable(
                INPUT_BG, PURPLE, ctx.dp(1).toFloat(), ctx.dp(6).toFloat(),
            )
            lift(this, 2, PURPLE) // 2.0.24: drop shadow
            setTextColor(TEXT)
            setHintTextColor(INPUT_HINT)
            applyFont(ctx, this)
            textSize = 15f
            // 2.0.25: inputs match the 52dp button height so a
            // field next to a button lines up instead of sitting
            // short — one control height across the app.
            minHeight = ctx.dp(52)
            setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = ctx.dp(4)
                bottomMargin = ctx.dp(4)
            }
        }

    // ---------- 2.0.1 app shell: logo, app bar, tab bar, dialogs ----------

    private var logoBanner: Bitmap? = null
    private var logoBannerTried = false

    /** Top-bar logo (assets/logo/logo_banner.png); null when the asset
     *  is absent — callers fall back to the gradient tile, never crash. */
    fun logoBanner(ctx: Context): Bitmap? {
        if (!logoBannerTried) {
            logoBannerTried = true
            logoBanner = try {
                BitmapFactory.decodeStream(ctx.assets.open("logo/logo_banner.png"))
            } catch (_: Exception) {
                null
            }
        }
        return logoBanner
    }

    /** 2.0.24: title-bar bolt mark (Kyle: the plain stroke bolt read
     *  generic). A chunky FILLED bolt with a darker echo bolt offset
     *  up-left (double-strike shadow), two speed ticks at the lower
     *  left, and an engraved chamfered frame inside the accent
     *  block — hand-cut, not a stock glyph. Drawn on the same
     *  24-unit grid as TabIconView. MainActivity alpha-pulses this
     *  view while an operation runs, same as the old bolt icon. */
    class BoltMarkView(ctx: Context) : View(ctx) {
        private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ON_ACCENT; style = Paint.Style.FILL
        }
        private val echoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blend(MAGENTA, Color.BLACK, 0.45f); style = Paint.Style.FILL
        }
        private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blend(MAGENTA, Color.BLACK, 0.35f); style = Paint.Style.STROKE
            strokeWidth = 1.2f * ctx.resources.displayMetrics.density
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ON_ACCENT; style = Paint.Style.STROKE
            strokeWidth = 1.6f * ctx.resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
        }
        private val boltPath = Path()
        private val framePath = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = minOf(w, h) / 24f
            val ox = (w - 24f * s) / 2f
            val oy = (h - 24f * s) / 2f
            fun x(v: Float) = ox + v * s
            fun y(v: Float) = oy + v * s
            // Engraved frame: chamfered square inset inside the block.
            val fi = 1.2f
            val fc = 2.5f
            framePath.reset()
            framePath.moveTo(x(fi + fc), y(fi))
            framePath.lineTo(x(24f - fi - fc), y(fi)); framePath.lineTo(x(24f - fi), y(fi + fc))
            framePath.lineTo(x(24f - fi), y(24f - fi - fc)); framePath.lineTo(x(24f - fi - fc), y(24f - fi))
            framePath.lineTo(x(fi + fc), y(24f - fi)); framePath.lineTo(x(fi), y(24f - fi - fc))
            framePath.lineTo(x(fi), y(fi + fc))
            framePath.close()
            canvas.drawPath(framePath, framePaint)
            // Chunky filled bolt.
            boltPath.reset()
            boltPath.moveTo(x(13.5f), y(2.5f))
            boltPath.lineTo(x(6f), y(13f)); boltPath.lineTo(x(10.5f), y(13f))
            boltPath.lineTo(x(8.5f), y(21.5f)); boltPath.lineTo(x(18f), y(10f))
            boltPath.lineTo(x(13f), y(10f))
            boltPath.close()
            // Echo bolt first (offset shadow), then the main strike.
            canvas.save()
            canvas.translate(-1.4f * s, -1.4f * s)
            canvas.drawPath(boltPath, echoPaint)
            canvas.restore()
            canvas.drawPath(boltPath, boltPaint)
            // Speed ticks, lower left.
            canvas.drawLine(x(3.8f), y(15.8f), x(6.8f), y(15.8f), tickPaint)
            canvas.drawLine(x(4.8f), y(18.8f), x(7.4f), y(18.8f), tickPaint)
        }
    }

    /** The top app bar. 2.0.12: the right side (version + root
     *  status) is gone — Kyle's order; root state shows in the Home
     *  Status card. 2.0.13: rebuilt in the 2.0.12 GUI language —
     *  subtle vertical gradient, chamfered bottom corners, accent
     *  bolt block, condensed letter-spaced type, thin accent
     *  underline. The words stay: "MOTO FLASHER" over
     *  "BROM · FASTBOOT · PENUMBRA". [bolt] is the bolt icon view,
     *  exposed so MainActivity can pulse its glow while an
     *  operation runs. 2.0.24: the bolt is BoltMarkView now
     *  (filled double-strike bolt + engraved frame) and the block
     *  gets the gradient fill. */
    data class AppBar(val bar: LinearLayout, val bolt: View)

    fun appBar(ctx: Context): AppBar {
        // Bolt block: accent chamfered square, bolt mark on top.
        val boltIcon = BoltMarkView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply { setMargins(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5)) }
        }
        val boltBlock = FrameLayout(ctx).apply {
            background = ChamferDrawable(
                MAGENTA, MAGENTA, ctx.dp(1).toFloat(), ctx.dp(8).toFloat(),
                fillBottom = blend(MAGENTA, Color.BLACK, 0.18f),
            )
            layoutParams = LinearLayout.LayoutParams(ctx.dp(48), ctx.dp(48)).apply {
                rightMargin = ctx.dp(14)
            }
            addView(boltIcon)
        }
        val titles = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(ctx).apply {
                text = rainbow("MOTO FLASHER")
                textSize = 24f
                letterSpacing = 0.08f
                applyHeadingFont(this)
                setShadowLayer(5f, 0f, 0f, 0xFF000000.toInt())
            })
            addView(TextView(ctx).apply {
                text = "BROM · FASTBOOT · PENUMBRA"
                textSize = 11f
                letterSpacing = 0.18f
                setTextColor(TEXT_DIM)
                applyHeadingFont(this)
                setPadding(0, ctx.dp(2), 0, 0)
            })
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false // 2.0.24: see row()
            gravity = Gravity.CENTER_VERTICAL
            // Subtle gradient (accent-tinted top easing into the card
            // colour) with chamfered bottom corners to match the
            // angular panels below.
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(blend(CARD, MAGENTA, 0.14f), CARD),
            ).apply {
                shape = GradientDrawable.RECTANGLE
                val r = ctx.dp(8).toFloat()
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
            }
            setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(12))
            addView(boltBlock)
            addView(titles)
        }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(row)
            addView(View(ctx).apply {
                setBackgroundColor(MAGENTA)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(2),
                )
            })
        }
        return AppBar(bar, boltIcon)
    }

    /** Geometric tab icon drawn with Canvas — no emoji, no assets.
     *  Kinds by tab position: 0 house, 1 bolt, 2 chip, 3 key,
     *  4 terminal </>, 5 2x2 grid, 6 three dots. Simple stroke
     *  shapes (~1.8dp) on a 24-unit design grid. */
    class TabIconView(ctx: Context, private val kind: Int) : View(ctx) {
        var iconColor: Int = TEXT_DIM
            set(v) { field = v; invalidate() }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val s = minOf(w, h) / 24f
            val ox = (w - 24f * s) / 2f
            val oy = (h - 24f * s) / 2f
            fun x(v: Float) = ox + v * s
            fun y(v: Float) = oy + v * s
            strokePaint.color = iconColor
            strokePaint.strokeWidth = 1.8f * resources.displayMetrics.density
            fillPaint.color = iconColor
            path.reset()
            when (kind) {
                0 -> { // house: roof + walls
                    path.moveTo(x(4f), y(11f)); path.lineTo(x(12f), y(4f)); path.lineTo(x(20f), y(11f))
                    path.moveTo(x(6f), y(9.5f)); path.lineTo(x(6f), y(20f)); path.lineTo(x(18f), y(20f)); path.lineTo(x(18f), y(9.5f))
                    canvas.drawPath(path, strokePaint)
                }
                1 -> { // bolt
                    path.moveTo(x(13f), y(2f)); path.lineTo(x(5f), y(13f)); path.lineTo(x(11f), y(13f))
                    path.lineTo(x(9f), y(22f)); path.lineTo(x(19f), y(10f)); path.lineTo(x(13f), y(10f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                2 -> { // chip: square + pins + inner square
                    canvas.drawRect(x(7f), y(7f), x(17f), y(17f), strokePaint)
                    canvas.drawRect(x(10.5f), y(10.5f), x(13.5f), y(13.5f), strokePaint)
                    for (p in listOf(9.5f, 12f, 14.5f)) {
                        canvas.drawLine(x(p), y(3.5f), x(p), y(7f), strokePaint)
                        canvas.drawLine(x(p), y(17f), x(p), y(20.5f), strokePaint)
                        canvas.drawLine(x(3.5f), y(p), x(7f), y(p), strokePaint)
                        canvas.drawLine(x(17f), y(p), x(20.5f), y(p), strokePaint)
                    }
                }
                3 -> { // key: ring + shaft + teeth
                    canvas.drawCircle(x(8f), y(12f), 4f * s, strokePaint)
                    canvas.drawLine(x(12f), y(12f), x(20f), y(12f), strokePaint)
                    canvas.drawLine(x(16f), y(12f), x(16f), y(16f), strokePaint)
                    canvas.drawLine(x(20f), y(12f), x(20f), y(15f), strokePaint)
                }
                4 -> { // terminal </>
                    path.moveTo(x(9f), y(7f)); path.lineTo(x(4f), y(12f)); path.lineTo(x(9f), y(17f))
                    path.moveTo(x(15f), y(7f)); path.lineTo(x(20f), y(12f)); path.lineTo(x(15f), y(17f))
                    path.moveTo(x(13.5f), y(5f)); path.lineTo(x(10.5f), y(19f))
                    canvas.drawPath(path, strokePaint)
                }
                5 -> { // 2x2 grid
                    canvas.drawRect(x(4f), y(4f), x(11f), y(11f), strokePaint)
                    canvas.drawRect(x(13f), y(4f), x(20f), y(11f), strokePaint)
                    canvas.drawRect(x(4f), y(13f), x(11f), y(20f), strokePaint)
                    canvas.drawRect(x(13f), y(13f), x(20f), y(20f), strokePaint)
                }
                else -> { // three dots
                    for (cx in listOf(5.5f, 12f, 18.5f)) {
                        canvas.drawCircle(x(cx), y(12f), 2f * s, fillPaint)
                    }
                }
            }
        }
    }

    /** Bottom navigation bar for the app shell.
     *  2.0.12: taller bar (64dp+ cells), geometric icon + label per
     *  tab, active tab = solid accent block with dark icon/text,
     *  inactive = dim gray on near-black, 2dp accent line along the
     *  top edge. */
    class TabBar(
        val view: LinearLayout,
        private val labels: List<TextView>,
        private val icons: List<TabIconView>,
        private val cells: List<LinearLayout>,
    ) {
        fun select(index: Int) {
            labels.forEachIndexed { i, label ->
                label.setTextColor(if (i == index) ON_ACCENT else TEXT_DIM)
            }
            icons.forEachIndexed { i, icon ->
                icon.iconColor = if (i == index) ON_ACCENT else TEXT_DIM
            }
            cells.forEachIndexed { i, cell ->
                // 2.0.25: 6dp chamfer — one cut size across buttons
                // and tiles (was 7 here, 8 on chips/blocks, 6 on
                // buttons: three sizes read as three languages).
                // Gradient fill + elevation on the active tile —
                // angled and lifted, not a plain square. Inactive
                // cells stay flat.
                cell.background = if (i == index) {
                    ChamferDrawable(
                        MAGENTA, MAGENTA,
                        view.context.dp(1).toFloat(), view.context.dp(6).toFloat(),
                        fillBottom = blend(MAGENTA, Color.BLACK, 0.18f),
                    )
                } else {
                    ColorDrawable(Color.TRANSPARENT)
                }
                cell.elevation = if (i == index) view.context.dp(3).toFloat() else 0f
            }
        }
    }

    fun tabBar(ctx: Context, titles: List<String>, onSelect: (Int) -> Unit): TabBar {
        val labels = mutableListOf<TextView>()
        val icons = mutableListOf<TabIconView>()
        val cells = mutableListOf<LinearLayout>()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false // 2.0.24: see row()
            setBackgroundColor(CARD)
            setPadding(ctx.dp(4), 0, ctx.dp(4), 0)
        }
        titles.forEachIndexed { i, title ->
            val icon = TabIconView(ctx, i).apply {
                layoutParams = LinearLayout.LayoutParams(ctx.dp(26), ctx.dp(26))
                iconColor = if (i == 0) ON_ACCENT else TEXT_DIM
            }
            val label = TextView(ctx).apply {
                text = title
                isAllCaps = true
                textSize = 11f
                letterSpacing = 0.06f
                applyHeadingFont(this)
                gravity = Gravity.CENTER
                setTextColor(if (i == 0) ON_ACCENT else TEXT_DIM)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = ctx.dp(3) }
            }
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = ctx.dp(64)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = ctx.dp(2)
                    rightMargin = ctx.dp(2)
                    topMargin = ctx.dp(4)
                    bottomMargin = ctx.dp(4)
                }
                setPadding(0, ctx.dp(6), 0, ctx.dp(6))
                // First tab is active at build time: solid accent block
                // now; select() takes over after that.
                // 2.0.25: matches select() — 6dp chamfer, gradient, lift.
                background = if (i == 0) {
                    ChamferDrawable(
                        MAGENTA, MAGENTA, ctx.dp(1).toFloat(), ctx.dp(6).toFloat(),
                        fillBottom = blend(MAGENTA, Color.BLACK, 0.18f),
                    )
                } else {
                    ColorDrawable(Color.TRANSPARENT)
                }
                if (i == 0) lift(this, 3, MAGENTA)
                setOnClickListener { onSelect(i) }
                addView(icon)
                addView(label)
            }
            labels.add(label)
            icons.add(icon)
            cells.add(cell)
            row.addView(cell)
        }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // 2dp accent line along the top edge of the bar.
            addView(View(ctx).apply {
                setBackgroundColor(MAGENTA)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(2),
                )
            })
            addView(row)
        }
        return TabBar(bar, labels, icons, cells)
    }

    /** Themed confirm dialog: dark sharp card, solid neon title, Exo 2,
     *  role-coloured buttons. Replaces the stock AlertDialog everywhere. */
    fun styledDialog(
        ctx: Context, title: String, message: String,
        positiveLabel: String, negativeLabel: String, onYes: () -> Unit,
        // 2.0.14: optional cancel callback (negative button or any
        // other dismissal) — background-thread confirms block on it.
        onNo: () -> Unit = {},
    ) {
        val dialog = AlertDialog.Builder(ctx).create()
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = PanelDrawable(
                CARD, CARD_STROKE, blend(CARD, Color.WHITE, 0.16f),
                ctx.dp(2).toFloat(), ctx.dp(1).toFloat(),
            )
            // 2.0.25: a little more air — dialogs read finished,
            // not cramped.
            setPadding(ctx.dp(22), ctx.dp(22), ctx.dp(22), ctx.dp(18))
        }
        body.addView(TextView(ctx).apply {
            text = title
            isAllCaps = true
            letterSpacing = 0.06f
            textSize = 19f
            setTextColor(MAGENTA)
            applyHeadingFont(this)
            setPadding(0, 0, 0, ctx.dp(10))
        })
        body.addView(TextView(ctx).apply {
            text = message
            textSize = 15f
            setTextColor(TEXT)
            applyFont(ctx, this)
            setPadding(0, 0, 0, ctx.dp(18))
        })
        val row = row(ctx)
        var answered = false
        row.addView(rowGhostButton(ctx, negativeLabel) {
            answered = true
            dialog.dismiss()
            onNo()
        })
        row.addView(rowActionButton(ctx, positiveLabel) {
            answered = true
            dialog.dismiss()
            onYes()
        })
        body.addView(row)
        dialog.setView(body)
        // Dismissal by back button / outside tap counts as "no".
        dialog.setOnDismissListener { if (!answered) onNo() }
        dialog.show()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    // ---------- 2.0.13: animations (UI thread only, cheap, no assets) ----------

    /**
     * Thin operation progress strip (4dp), drawn with Canvas.
     * Indeterminate mode sweeps an accent segment across the track;
     * determinate mode fills to a fraction (flash-all step X of N).
     * Hidden by default. The animator is cancelled on hide() and on
     * detach, so nothing leaks past the operation or the screen.
     */
    class ProgressStripView(ctx: Context) : View(ctx) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blend(CARD, Color.WHITE, 0.08f); style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MAGENTA; style = Paint.Style.FILL
        }
        private var fraction = -1f // <0 = indeterminate
        private var sweep = 0f
        private var animator: ValueAnimator? = null

        init {
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(4),
            )
        }

        fun showIndeterminate() {
            fraction = -1f
            visibility = VISIBLE
            // 2.0.14: animations OFF — the strip still shows, as a
            // static segment parked mid-track (no sweep animator).
            if (animationsEnabled) {
                startSweep()
            } else {
                stopSweep()
                sweep = 0.35f
            }
            invalidate()
        }

        fun showDeterminate(f: Float) {
            fraction = f.coerceIn(0f, 1f)
            visibility = VISIBLE
            stopSweep()
            invalidate()
        }

        fun hide() {
            stopSweep()
            visibility = GONE
        }

        private fun startSweep() {
            if (animator != null) return
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    sweep = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        private fun stopSweep() {
            animator?.cancel()
            animator = null
        }

        override fun onDetachedFromWindow() {
            stopSweep()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            canvas.drawRect(0f, 0f, w, h, trackPaint)
            if (fraction >= 0f) {
                canvas.drawRect(0f, 0f, w * fraction, h, fillPaint)
            } else {
                // Accent segment (30% wide) sweeping left to right.
                val seg = w * 0.3f
                val x = -seg + (w + seg) * sweep
                canvas.drawRect(x, 0f, x + seg, h, fillPaint)
            }
        }
    }

    /**
     * Full-content edge flash: a stroked border drawn over the
     * content area, fading out over ~600ms. Green = operation
     * succeeded, red = it failed. Never clickable; invisible when
     * idle. One-shot animator, cancelled on detach.
     */
    class EdgeFlashView(ctx: Context) : View(ctx) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ctx.dp(3).toFloat()
        }
        private var animator: ValueAnimator? = null

        init {
            isClickable = false
            isFocusable = false
            visibility = INVISIBLE
        }

        fun flash(color: Int) {
            animator?.cancel()
            strokePaint.color = color
            strokePaint.alpha = 255
            visibility = VISIBLE
            // 2.0.14: animations OFF — solid border for ~600ms, no fade.
            if (!animationsEnabled) {
                postDelayed({ visibility = INVISIBLE }, 600)
                invalidate()
                return
            }
            animator = ValueAnimator.ofInt(255, 0).apply {
                duration = 600
                addUpdateListener {
                    strokePaint.alpha = it.animatedValue as Int
                    invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        visibility = INVISIBLE
                    }
                })
                start()
            }
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            animator = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (visibility != VISIBLE) return
            val inset = strokePaint.strokeWidth / 2
            canvas.drawRect(inset, inset, width - inset, height - inset, strokePaint)
        }
    }

    // LED pulse: animates the compound LED drawable's alpha. One
    // animator per TextView, tracked so it can always be stopped.
    private val ledAnimators = mutableMapOf<TextView, ValueAnimator>()

    /** Gentle repeating LED pulse (alpha 90..255, 700ms each way). */
    fun startLedPulse(tv: TextView) {
        stopLedPulse(tv)
        // 2.0.14: animations OFF — LED stays solid.
        if (!animationsEnabled) return
        val led = tv.compoundDrawables[0] as? GradientDrawable ?: return
        val a = ValueAnimator.ofInt(90, 255).apply {
            duration = 700
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                led.alpha = it.animatedValue as Int
                tv.invalidate()
            }
        }
        ledAnimators[tv] = a
        a.start()
    }

    /** Short LED pulse (three cycles), then solid again — used when
     *  a device connects. */
    fun pulseLedOnce(tv: TextView) {
        stopLedPulse(tv)
        // 2.0.14: animations OFF — LED stays solid.
        if (!animationsEnabled) return
        val led = tv.compoundDrawables[0] as? GradientDrawable ?: return
        val a = ValueAnimator.ofInt(90, 255).apply {
            duration = 260
            repeatMode = ValueAnimator.REVERSE
            repeatCount = 5
            addUpdateListener {
                led.alpha = it.animatedValue as Int
                tv.invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(anim: android.animation.Animator) {
                    led.alpha = 255
                    tv.invalidate()
                    ledAnimators.remove(tv)
                }
            })
        }
        ledAnimators[tv] = a
        a.start()
    }

    fun stopLedPulse(tv: TextView) {
        ledAnimators.remove(tv)?.cancel()
        (tv.compoundDrawables[0] as? GradientDrawable)?.alpha = 255
        tv.invalidate()
    }

    /** One-shot border glow on a card: border flashes to the accent
     *  colour and eases back over ~900ms. No-op when the card's
     *  background is not a PanelDrawable. */
    fun glowCardBorder(card: View) {
        // 2.0.14: animations OFF — no glow.
        if (!animationsEnabled) return
        val panel = card.background as? PanelDrawable ?: return
        val from = MAGENTA
        val to = CARD_STROKE
        ValueAnimator.ofObject(ArgbEvaluator(), from, to).apply {
            duration = 900
            addUpdateListener { panel.borderColor = it.animatedValue as Int }
            start()
        }
    }

    enum class ChipState { PENDING, ACTIVE, DONE }

    /** Small chamfered step chip for the Val flow readout.
     *  2.0.14: all six chips are IDENTICAL size — fixed height,
     *  single-line labels, tighter side padding and 10sp text so
     *  "ANALYZE" fits on one line at ~360dp total width (it used to
     *  wrap to "ANALYZ / E" and make its chip taller than the rest).
     *  Equal weight in the row keeps the widths identical too. */
    fun stepChip(ctx: Context, label: String): TextView = TextView(ctx).apply {
        text = label
        isAllCaps = true
        letterSpacing = 0.05f
        textSize = 10f
        gravity = Gravity.CENTER
        maxLines = 1
        setSingleLine(true)
        includeFontPadding = false
        applyHeadingFont(this)
        setPadding(ctx.dp(2), ctx.dp(4), ctx.dp(2), ctx.dp(4))
        // 2.0.24: chips lift like the other tiles.
        lift(this, 2, MAGENTA)
        layoutParams = LinearLayout.LayoutParams(0, ctx.dp(28), 1f).apply {
            leftMargin = ctx.dp(2)
            rightMargin = ctx.dp(2)
            topMargin = ctx.dp(4)
            bottomMargin = ctx.dp(4)
        }
        setChipState(this, ChipState.PENDING)
    }

    // Chip fade animators (2.0.14), one per chip, always cancellable.
    private val chipAnimators = mutableMapOf<TextView, ValueAnimator>()

    /** (fill, border, text) colours for a chip state. */
    private fun chipColors(state: ChipState): Triple<Int, Int, Int> = when (state) {
        ChipState.PENDING -> Triple(blend(CARD, Color.BLACK, 0.25f), PURPLE, TEXT_DIM)
        ChipState.ACTIVE -> Triple(blend(MAGENTA, Color.BLACK, 0.78f), MAGENTA, TEXT)
        ChipState.DONE -> Triple(MAGENTA, MAGENTA, ON_ACCENT)
    }

    /** Chip colours by state: pending = dim on dark, active = accent
     *  border + bright text, done = solid accent with dark text.
     *  2.0.14: a step completing (→ DONE) fades from its previous
     *  colours to solid over ~250ms instead of snapping (skipped
     *  when animations are off). */
    fun setChipState(chip: TextView, state: ChipState) {
        val ctx = chip.context
        val borderPx = 1.5f * ctx.resources.displayMetrics.density
        // 2.0.25: 5dp chamfer — the small-tile step of the one
        // cut scale (buttons/tab tiles 6dp, small tiles 5dp).
        val chamferPx = ctx.dp(5).toFloat()
        val prev = chip.tag as? ChipState
        chip.tag = state
        chipAnimators.remove(chip)?.cancel()
        val (fill, border, textColor) = chipColors(state)
        if (state == ChipState.DONE && prev != null && prev != ChipState.DONE && animationsEnabled) {
            val (pFill, pBorder, pText) = chipColors(prev)
            val eval = ArgbEvaluator()
            val a = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250
                addUpdateListener {
                    val f = it.animatedValue as Float
                    chip.background = ChamferDrawable(
                        eval.evaluate(f, pFill, fill) as Int,
                        eval.evaluate(f, pBorder, border) as Int,
                        borderPx, chamferPx,
                    )
                    chip.setTextColor(eval.evaluate(f, pText, textColor) as Int)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(anim: android.animation.Animator) {
                        chipAnimators.remove(chip)
                    }
                })
            }
            chipAnimators[chip] = a
            a.start()
        } else {
            chip.background = ChamferDrawable(fill, border, borderPx, chamferPx)
            chip.setTextColor(textColor)
        }
    }

    /** Cancel every chip fade (activity teardown). */
    fun cancelChipFades() {
        chipAnimators.values.forEach { it.cancel() }
        chipAnimators.clear()
    }

    /**
     * 2.0.14: small Canvas-drawn verdict mark — a check on success,
     *  an X on failure — stroked in over ~300ms next to the Home
     *  status line. clear() hides it. With animations off the mark
     *  is drawn complete at once (it is a status signal, not motion).
     */
    class CheckMarkView(ctx: Context) : View(ctx) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ctx.dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private var success = true
        private var progress = 0f
        private var animator: ValueAnimator? = null

        init {
            visibility = INVISIBLE
            layoutParams = LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)).apply {
                leftMargin = ctx.dp(8)
            }
        }

        fun show(ok: Boolean) {
            success = ok
            strokePaint.color = if (ok) GREEN else RED
            visibility = VISIBLE
            animator?.cancel()
            if (!animationsEnabled) {
                progress = 1f
                invalidate()
                return
            }
            progress = 0f
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 300
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun clear() {
            animator?.cancel()
            animator = null
            progress = 0f
            visibility = INVISIBLE
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            animator = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (visibility != VISIBLE || progress <= 0f) return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (success) {
                // Check: short stroke down-right, then long up-right.
                val ax = w * 0.12f; val ay = h * 0.55f
                val bx = w * 0.40f; val by = h * 0.82f
                val cx = w * 0.88f; val cy = h * 0.18f
                if (progress <= 0.4f) {
                    val f = progress / 0.4f
                    canvas.drawLine(ax, ay, ax + (bx - ax) * f, ay + (by - ay) * f, strokePaint)
                } else {
                    canvas.drawLine(ax, ay, bx, by, strokePaint)
                    val f = (progress - 0.4f) / 0.6f
                    canvas.drawLine(bx, by, bx + (cx - bx) * f, by + (cy - by) * f, strokePaint)
                }
            } else {
                // X: two diagonals, half the time each.
                val x0 = w * 0.18f; val x1 = w * 0.82f
                val y0 = h * 0.18f; val y1 = h * 0.82f
                if (progress <= 0.5f) {
                    val f = progress / 0.5f
                    canvas.drawLine(x0, y0, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, strokePaint)
                } else {
                    canvas.drawLine(x0, y0, x1, y1, strokePaint)
                    val f = (progress - 0.5f) / 0.5f
                    canvas.drawLine(x1, y0, x1 - (x1 - x0) * f, y0 + (y1 - y0) * f, strokePaint)
                }
            }
        }
    }

    /** 2.0.14: Settings toggle block — a small chamfered ON/OFF
     *  block (solid accent + dark text when on, dim when off).
     *  MainActivity composes the rows and handles the taps. */
    fun toggleBlock(ctx: Context, on: Boolean): TextView = TextView(ctx).apply {
        gravity = Gravity.CENTER
        isAllCaps = true
        letterSpacing = 0.06f
        textSize = 13f
        applyHeadingFont(this)
        setPadding(ctx.dp(14), ctx.dp(6), ctx.dp(14), ctx.dp(6))
        // 2.0.24: settings blocks lift like the other tiles.
        lift(this, 2, MAGENTA)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        setToggleBlock(this, on)
    }

    fun setToggleBlock(block: TextView, on: Boolean) {
        val ctx = block.context
        val borderPx = 1.5f * ctx.resources.displayMetrics.density
        block.text = if (on) "On" else "Off"
        // 2.0.25: 5dp chamfer — small-tile step of the one cut scale.
        block.background = if (on) {
            ChamferDrawable(MAGENTA, MAGENTA, borderPx, ctx.dp(5).toFloat())
        } else {
            ChamferDrawable(blend(CARD, Color.BLACK, 0.25f), PURPLE, borderPx, ctx.dp(5).toFloat())
        }
        block.setTextColor(if (on) ON_ACCENT else TEXT_DIM)
    }

    /** 2.0.14: Settings choice block (e.g. S / M / L) — same block
     *  language as the toggle; the picked one is solid. */
    fun choiceBlock(ctx: Context, label: String, picked: Boolean): TextView = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        isAllCaps = true
        letterSpacing = 0.06f
        textSize = 13f
        applyHeadingFont(this)
        setPadding(ctx.dp(14), ctx.dp(6), ctx.dp(14), ctx.dp(6))
        // 2.0.24: settings blocks lift like the other tiles.
        lift(this, 2, MAGENTA)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = ctx.dp(6) }
        setChoiceBlock(this, picked)
    }

    fun setChoiceBlock(block: TextView, picked: Boolean) {
        val ctx = block.context
        val borderPx = 1.5f * ctx.resources.displayMetrics.density
        // 2.0.25: 5dp chamfer — small-tile step of the one cut scale.
        block.background = if (picked) {
            ChamferDrawable(MAGENTA, MAGENTA, borderPx, ctx.dp(5).toFloat())
        } else {
            ChamferDrawable(blend(CARD, Color.BLACK, 0.25f), PURPLE, borderPx, ctx.dp(5).toFloat())
        }
        block.setTextColor(if (picked) ON_ACCENT else TEXT_DIM)
    }
}

/** Density-independent pixels, for any Context. */
fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** Color a status line: green = ready/ok, amber = waiting, red = failed/stopped. */
fun TextView.setStatus(kind: UiStyle.Status) {
    setTextColor(
        when (kind) {
            UiStyle.Status.OK -> UiStyle.GREEN
            UiStyle.Status.WAIT -> UiStyle.AMBER
            UiStyle.Status.FAIL -> UiStyle.RED
            UiStyle.Status.INFO -> UiStyle.TEXT
        },
    )
    setLed(kind)
}

/** Color only the round LED on a ledStatus line (no-op on plain
 *  status lines, which have no compound drawable). */
fun TextView.setLed(kind: UiStyle.Status) {
    (compoundDrawables[0] as? GradientDrawable)?.setColor(
        when (kind) {
            UiStyle.Status.OK -> UiStyle.GREEN
            UiStyle.Status.WAIT -> UiStyle.AMBER
            UiStyle.Status.FAIL -> UiStyle.RED
            UiStyle.Status.INFO -> UiStyle.LED_OFF
        },
    )
}
