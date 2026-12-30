package app.mono.browser

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Themes of the user's own: a picture, a colour, or both. Without one the app stays black and white.

/** [colour] is 0 for the accent from the settings, [FOUND] for that of the picture, or a colour. [found] is the picture's, or 0 if it is grey. */
data class Look(val id: String, val name: String, val picture: Boolean = false, val colour: Int = 0, val found: Int = 0, val blur: Int = 0, val dim: Int = 25, val all: Boolean = true) {
    val own get() = if (colour == FOUND) found else colour

    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("picture", picture).put("colour", colour).put("found", found).put("blur", blur).put("dim", dim).put("all", all)

    companion object {
        const val FOUND = 1
        fun of(o: JSONObject) = Look(o.getString("id").also { require(Regex("[a-z0-9]{1,20}").matches(it)) }, o.optString("name"), o.optBoolean("picture"), o.optInt("colour"), o.optInt("found"), o.optInt("blur").coerceIn(0, 100), o.optInt("dim", 25).coerceIn(0, 80), o.optBoolean("all", true))
    }
}

/** A picture ready to be drawn: [home] for the start page, and [panel], which is always soft, behind lists and menus. */
class Backdrop(val home: Bitmap, val panel: Bitmap) {
    private val ends: Pair<Int, Int> by lazy {
        val b = Bitmap.createScaledBitmap(panel, 24, 40, true)
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        px.minByOrNull(::luminance)!! to px.maxByOrNull(::luminance)!!
    }

    /** How much of [veil] has to lie over the panel for [text] to be readable everywhere on it. */
    fun cover(veil: Int, text: Int): Float {
        var a = 0.6f
        while (a < 0.95f && minOf(contrast(mix(ends.first, veil, a), text), contrast(mix(ends.second, veil, a), text)) < 4.5) a += 0.03f
        return a
    }
}

fun luminance(c: Int): Double = Color.luminance(c).toDouble()
fun contrast(a: Int, b: Int): Double { val x = luminance(a); val y = luminance(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

/** [c] made lighter or darker until it can be read on [on]. */
fun readable(c: Int, on: Int): Int {
    val to = if (luminance(on) < 0.2) Color.WHITE else Color.BLACK
    return (0..20).asSequence().map { mix(c, to, it / 20f) }.first { contrast(it, on) >= 4.5 }
}

object Themes {
    private val dir get() = File(App.ctx.filesDir, "themes").apply { mkdirs() }
    fun file(id: String) = File(dir, "$id.jpg")

    var all: List<Look>
        get() = runCatching { JSONArray(App.prefs.themes).let { l -> (0 until l.length()).mapNotNull { runCatching { Look.of(l.getJSONObject(it)) }.getOrNull() } } }.getOrDefault(emptyList())
        set(v) { App.prefs.themes = JSONArray(v.map { it.json() }).toString() }

    /** The theme in use, or null for the plain look. */
    val now: Look? get() { moveOld(); return App.prefs.themeNow.let { n -> if (n.isEmpty()) null else all.firstOrNull { it.id == n } } }

    /** Before there were themes, the start page could have a picture. */
    private fun moveOld() {
        if (!App.prefs.homeImage) return
        App.prefs.homeImage = false
        val old = File(App.ctx.filesDir, "home.jpg")
        val id = freeId()
        if (!old.renameTo(file(id))) return
        all = all + Look(id, freeName(), true, dim = 20, all = false)
        App.prefs.themeNow = id
    }

    fun freeId() = "t" + System.currentTimeMillis().toString(36)
    fun freeName() = all.map { it.name }.let { have -> generateSequence(1) { it + 1 }.map { App.ctx.inEnglish().getString(R.string.theme_number, it) }.first { it !in have } }

    /** Keeps [l], with [b] as its picture if that is new. */
    fun save(l: Look, b: Bitmap?) {
        if (b != null) file(l.id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (!l.picture) file(l.id).delete()
        all = all.let { v -> if (v.any { it.id == l.id }) v.map { if (it.id == l.id) l else it } else v + l }
        last = null
    }

    fun delete(id: String) {
        file(id).delete()
        all = all.filter { it.id != id }
        if (App.prefs.themeNow == id) App.prefs.themeNow = ""
    }

    private var last: Pair<Look, Backdrop>? = null

    fun forget() { last = null }

    /** The picture of [l], which is kept in memory while the theme is in use. */
    fun backdrop(l: Look): Backdrop? {
        if (!l.picture) return null
        last?.let { (of, b) -> if (of.id == l.id && of.blur == l.blur) return b }
        return runCatching { soft(l) }.getOrNull()?.also { last = l to it }
    }

    /** Softening a picture takes a moment, so it is done once; the results are small files. */
    private fun soft(l: Look): Backdrop? {
        val whole = file(l.id)
        val cache = File(App.ctx.cacheDir, "themes")
        fun kept(blur: Int) = File(cache, "${l.id}-${whole.lastModified()}-$blur.png")
        val clear = l.blur <= 0
        val (a, b) = kept(l.blur) to kept(maxOf(l.blur, 45))
        val back = BitmapFactory.decodeFile((if (clear) whole else a).path)
        val menu = if (back == null) null else if (a == b) back else BitmapFactory.decodeFile(b.path)
        if (back != null && menu != null) return Backdrop(back, menu)
        val made = backdrop(BitmapFactory.decodeFile(whole.path) ?: return null, l.blur)
        App.io({
            cache.mkdirs()
            cache.listFiles().orEmpty().filter { it.name.startsWith(l.id + "-") }.forEach { it.delete() }
            for ((f, x) in listOf(a to made.home, b to made.panel)) if (f != a || !clear) {
                val t = File(f.path + ".tmp")
                t.outputStream().use { x.compress(Bitmap.CompressFormat.PNG, 100, it) }
                t.renameTo(f)
            }
        })
        return made
    }

    fun backdrop(b: Bitmap, blur: Int) = Backdrop(blurred(b, blur), blurred(b, maxOf(blur, 45)))

    /** Makes a picture small, softens it, and lets the screen enlarge it again: as good as a true blur, and quick. */
    fun blurred(b: Bitmap, amount: Int): Bitmap {
        if (amount <= 0) return b
        val w = maxOf(16, (b.width / (1 + amount * 0.4f) * minOf(1f, 1080f / b.width)).toInt()).coerceAtMost(b.width)
        var x = b
        while (x.width > w * 2) x = Bitmap.createScaledBitmap(x, x.width / 2, maxOf(1, x.height / 2), true)
        x = box(Bitmap.createScaledBitmap(x, w, maxOf(1, b.height * w / b.width), true), 1)
        if (w < 120) x = box(Bitmap.createScaledBitmap(x, w * 4, x.height * 4, true), 4)
        return x
    }

    private fun box(b: Bitmap, r: Int): Bitmap {
        val w = b.width
        val h = b.height
        var from = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var to = IntArray(w * h)
        fun pass(n: Int, lines: Int, step: Int, next: Int) {
            for (l in 0 until lines) for (i in 0 until n) {
                var red = 0; var green = 0; var blue = 0
                for (k in -r..r) { val c = from[l * next + (i + k).coerceIn(0, n - 1) * step]; red += c shr 16 and 255; green += c shr 8 and 255; blue += c and 255 }
                val m = 2 * r + 1
                to[l * next + i * step] = Color.rgb(red / m, green / m, blue / m)
            }
            from = to.also { to = from }
        }
        repeat(2) { pass(w, h, 1, w); pass(h, w, w, 1) }
        return Bitmap.createBitmap(from, w, h, Bitmap.Config.ARGB_8888)
    }

    /** The colour that stands out in a picture, or 0 when it is all grey. */
    fun colourOf(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 48, 48, true)
        val px = IntArray(48 * 48).also { s.getPixels(it, 0, 48, 0, 0, 48, 48) }
        val weight = FloatArray(18)
        val sum = Array(18) { FloatArray(3) }
        val hsv = FloatArray(3)
        for (c in px) {
            Color.colorToHSV(c, hsv)
            val f = hsv[1] * hsv[2]
            if (f < 0.12f) continue
            val i = (hsv[0] / 20).toInt().coerceIn(0, 17)
            weight[i] += f
            sum[i][0] += f * Color.red(c); sum[i][1] += f * Color.green(c); sum[i][2] += f * Color.blue(c)
        }
        val i = weight.indices.maxByOrNull { weight[it] }!!
        if (weight[i] < 15) return 0
        return Color.rgb((sum[i][0] / weight[i]).toInt(), (sum[i][1] / weight[i]).toInt(), (sum[i][2] / weight[i]).toInt())
    }

    /** Reads a picture the right way up, no wider than [w] and no longer than a long phone. */
    fun read(from: ContentResolver, u: Uri, w: Int): Bitmap {
        fun cut(width: Int, height: Int): Rect {
            val cw = minOf(width, (height * 2.3f).toInt()).coerceAtLeast(1)
            val ch = minOf(height, (width * 2.3f).toInt()).coerceAtLeast(1)
            return Rect((width - cw) / 2, (height - ch) / 2, (width - cw) / 2 + cw, (height - ch) / 2 + ch)
        }
        if (Build.VERSION.SDK_INT >= 28) return ImageDecoder.decodeBitmap(ImageDecoder.createSource(from, u)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val f = minOf(1f, w / minOf(info.size.width, info.size.height).toFloat())
            val tw = maxOf(1, (info.size.width * f).toInt())
            val th = maxOf(1, (info.size.height * f).toInt())
            d.setTargetSize(tw, th)
            d.crop = cut(tw, th)
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        from.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, o) }
        o.inJustDecodeBounds = false
        o.inSampleSize = Integer.highestOneBit(maxOf(1, minOf(o.outWidth, o.outHeight) / w))
        val b = from.openInputStream(u)!!.use { BitmapFactory.decodeStream(it, null, o) }!!
        val turn = when (runCatching { from.openInputStream(u)!!.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } }.getOrDefault(1)) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
        val c = cut(b.width, b.height)
        return Bitmap.createBitmap(b, c.left, c.top, c.width(), c.height(), Matrix().apply { setRotate(turn) }, true)
    }
}

/** A part of the picture under a veil, always the part that would be there if the picture filled the screen from its lower edge up. */
class Paper(private val b: Bitmap, private val veil: Int, private val radius: Float, private val screen: () -> Pair<Int, Int>) : Drawable() {
    private val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).also { it.shader = shader }
    private val over = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = veil }
    private val shape = Path()

    override fun onBoundsChange(r: Rect) {
        val (sw, sh) = screen()
        val w = maxOf(sw, r.width())
        val h = maxOf(sh, r.height())
        val f = maxOf(w / b.width.toFloat(), h / b.height.toFloat())
        shader.setLocalMatrix(Matrix().apply { setScale(f, f); postTranslate(r.exactCenterX() - b.width * f / 2, r.bottom - h / 2f - b.height * f / 2) })
        shape.reset()
        shape.addRoundRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
    }

    override fun draw(c: Canvas) { c.drawPath(shape, paint); c.drawPath(shape, over) }
    override fun setAlpha(a: Int) = Unit
    override fun setColorFilter(f: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** What lies under a page or a menu: [colour], or the picture of the theme beneath a veil of it. */
fun UiActivity.paper(colour: Int, radius: Int = 0): Drawable = t.back?.takeIf { t.look?.all == true }?.let { b ->
    Paper(b.panel, alpha(colour, b.cover(colour, t.text2)), dp(radius).toFloat()) { root.width to root.height }
} ?: GradientDrawable().apply { setColor(colour); val r = dp(radius).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }

// region Choosing and making
fun BrowserActivity.themesPage() {
    fun card(name: String, on: Boolean, face: View, edit: (() -> Unit)?, click: () -> Unit) = column {
        springy(0.96f)
        contentDescription = name
        isSelected = on
        addView(FrameLayout(context).apply {
            clip(this, 20)
            addView(face, flp(MATCH, MATCH))
            foreground = round(0, 20).apply { setStroke(dp(if (on) 2.5f else 1f), if (on) t.accent else t.line) }
        }, lp(MATCH, dp(210)))
        addView(line {
            addView(text(name, 14, bold = on, lines = 1).apply { setPadding(dp(4), 0, 0, 0) }, lp(0, WRAP, 1f))
            if (edit != null) addView(icon(R.drawable.ic_pencil, t.text2, 13, s(R.string.edit) + " " + name) { edit() }, lp(dp(42), dp(42))) else minimumHeight = dp(42)
        })
        setOnClickListener { click() }
        if (edit != null) setOnLongClickListener { edit(); true }
    }
    fun use(id: String) { prefs.themeNow = id; rebuild() }
    val now = Themes.now
    val cards = ArrayList<View>()
    cards.add(card(s(R.string.theme_plain), now == null, themeFace(null, null), null) { use("") })
    for (l in Themes.all) {
        val small = if (!l.picture) null else runCatching { BitmapFactory.decodeFile(Themes.file(l.id).path, BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull()
        cards.add(card(l.name, now?.id == l.id, themeFace(l, small), { themeEditor(l) }) { use(l.id) })
    }
    cards.add(card(s(R.string.new_theme), false, FrameLayout(this).apply { setBackgroundColor(t.field); addView(icon(R.drawable.ic_plus, t.text2, 0), flp(dp(28), dp(28), Gravity.CENTER)) }, null) { themeEditor(null) })
    Page(s(R.string.themes), scrolling {
        setPadding(dp(14), dp(6), dp(14), 0)
        for (two in cards.chunked(2)) addView(line {
            gravity = Gravity.TOP
            two.forEachIndexed { i, c -> addView(c, lp(0, WRAP, 1f, l = if (i == 1) 14 else 0)) }
            if (two.size == 1) addView(View(context), lp(0, 1, 1f, l = 14))
        })
    }).reopen = { themesPage() }
}

/** The start page with a menu on it, in small. */
private fun BrowserActivity.themeFace(l: Look?, picture: Bitmap?): View {
    val back = picture?.let { Themes.backdrop(it, l!!.blur) }
    val c = Theme(this, t.dark, prefs.tone, false, l, back)
    return FrameLayout(this).apply {
        setBackgroundColor(c.bg)
        if (back != null) {
            addView(ImageView(context).apply { setImageBitmap(back.home); scaleType = ImageView.ScaleType.CENTER_CROP }, flp(MATCH, MATCH))
            addView(View(context).apply { setBackgroundColor(alpha(Color.BLACK, l!!.dim / 100f)) }, flp(MATCH, MATCH))
        }
        addView(column {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(text("Mono", 17, if (back != null) Color.WHITE else c.text, true), lp(WRAP, WRAP))
            addView(View(context).apply { background = round(if (back != null) alpha(c.surface, 0.92f) else c.field, 9) }, lp(MATCH, dp(18), l = 14, r = 14, top = 10))
        }, flp(MATCH, WRAP).apply { topMargin = dp(34) })
        addView(line {
            val under = back?.takeIf { l!!.all }
            background = if (under != null) Paper(under.panel, alpha(c.surface, under.cover(c.surface, c.text2)), dp(14).toFloat()) { this@apply.width to this@apply.height }
                else GradientDrawable().apply { setColor(if (t.dark) c.surface else c.field); val r = dp(14).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
            setPadding(dp(8), 0, dp(8), 0)
            for (i in 0..3) addView(FrameLayout(context).apply {
                addView(View(context).apply { background = round(if (i == 0) c.accent else alpha(c.text, 0.55f), 9) }, flp(dp(if (i == 0) 18 else 12), dp(if (i == 0) 18 else 12), Gravity.CENTER))
            }, lp(0, MATCH, 1f))
        }, flp(MATCH, dp(54), Gravity.BOTTOM))
    }
}

/** A labelled slider from 0 to [max]. */
private fun UiActivity.slider(label: String, value: Int, max: Int, unit: String = "%", track: Drawable? = null, moved: (Int) -> Unit): LinearLayout = column {
    setPadding(dp(20), dp(8), dp(20), 0)
    val shown = text("$value$unit", 13.5f, t.text2)
    addView(line { addView(text(label, 15.5f), lp(0, WRAP, 1f)); addView(shown) })
    addView(SeekBar(context).apply {
        this.max = max
        progress = value
        contentDescription = label
        if (track == null) progressTintList = android.content.res.ColorStateList.valueOf(t.accent) else progressDrawable = track
        thumbTintList = android.content.res.ColorStateList.valueOf(if (track == null) t.accent else t.text)
        minimumHeight = dp(44)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { shown.text = "$p$unit"; if (user) moved(p) }
            override fun onStartTrackingTouch(b: SeekBar) = b.parent.requestDisallowInterceptTouchEvent(true)
            override fun onStopTrackingTouch(b: SeekBar) = Unit
        })
    }, lp(MATCH, WRAP))
}

/** Makes a theme, or changes one. Nothing is kept before Save. [fresh] is a picture which was chosen but not kept yet. */
fun BrowserActivity.themeEditor(old: Look?, draft: Look = old ?: Look(Themes.freeId(), Themes.freeName()), fresh: Bitmap? = null) {
    var l = draft
    var new = fresh
    fun shrink(b: Bitmap) = if (b.width <= 360) b else Bitmap.createScaledBitmap(b, 360, b.height * 360 / b.width, true)
    var small = (new ?: if (l.picture) BitmapFactory.decodeFile(Themes.file(l.id).path) else null)?.let(::shrink)
    lateinit var page: UiActivity.Page
    val face = FrameLayout(this)
    val options = column()
    fun look() { face.removeAllViews(); face.addView(themeFace(l, small), flp(MATCH, MATCH)) }

    fun save() {
        val made = l
        val b = new
        App.io({ Themes.save(made, b); true }) { ok ->
            if (ok != true) return@io toast(s(R.string.failed))
            prefs.themeNow = made.id
            page.close(false)
            rebuild()
            toast(s(R.string.saved))
        }
    }

    fun fill() {
        options.removeAllViews()
        options.addView(row(0, s(R.string.name), l.name) { r -> ask(s(R.string.name), listOf(s(R.string.name) to l.name)) { (n) -> if (n.isNotBlank()) { l = l.copy(name = n.take(40)); r.sub.text = l.name } } })
        options.addView(row(0, s(R.string.picture), s(if (l.picture) R.string.picture_change else R.string.picture_choose)) {
            pickDocument("image/*") { u ->
                val w = resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) }.coerceIn(360, 1440)
                App.io({ Themes.read(contentResolver, u, w).let { it to Themes.colourOf(it) } }) { r ->
                    if (r == null) return@io toast(s(R.string.failed))
                    new = r.first
                    small = shrink(r.first)
                    l = l.copy(picture = true, found = r.second, colour = if (r.second != 0 && (l.colour == 0 || l.colour == Look.FOUND)) Look.FOUND else if (l.colour == Look.FOUND) 0 else l.colour)
                    look(); fill()
                }
            }
        })
        if (l.picture) {
            options.addView(row(0, s(R.string.remove_image)) { new = null; small = null; l = l.copy(picture = false, found = 0, colour = if (l.colour == Look.FOUND) 0 else l.colour); look(); fill() })
            options.addView(slider(s(R.string.blur), l.blur, 100) { l = l.copy(blur = it); look() })
            options.addView(slider(s(R.string.darken), l.dim, 80) { l = l.copy(dim = it); look() })
            options.addView(toggleRow(0, s(R.string.picture_everywhere), s(R.string.picture_everywhere_sub), l.all) { l = l.copy(all = it); look() })
        }
        options.addView(header(s(R.string.button_colour)))
        options.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(line {
                setPadding(dp(16), dp(2), dp(16), dp(10))
                fun dot(sign: Int, c: Int, on: Boolean, label: String, f: () -> Unit) = addView(icon(if (on) R.drawable.ic_check else sign, if (sign == R.drawable.ic_wind && !on) c else if (contrast(c, Color.WHITE) > 3) Color.WHITE else Color.BLACK, 12, label) { f() }.apply { background = round(c, 21); isSelected = on }, lp(dp(42), dp(42), r = 12))
                fun set(c: Int) { l = l.copy(colour = c); look(); fill() }
                dot(R.drawable.ic_ban, t.field, l.colour == 0, s(R.string.colour_none)) { set(0) }
                if (l.found != 0) dot(R.drawable.ic_image, l.found or 0xFF000000.toInt(), l.colour == Look.FOUND, s(R.string.colour_found)) { set(Look.FOUND) }
                val ready = Theme.ACCENTS.drop(1)
                ready.forEachIndexed { i, c -> dot(R.drawable.ic_wind, c, l.colour == c, s(R.string.accent) + " ${i + 1}") { set(c) } }
                val mine = l.colour != 0 && l.colour != Look.FOUND && l.colour !in ready
                dot(R.drawable.ic_palette, if (mine) l.colour else t.soft, mine, s(R.string.colour_own)) { colourSheet(if (l.own != 0) l.own else ready[0]) { set(it) } }
            })
        })
        options.addView(button(s(R.string.save)) { save() }, lp(MATCH, WRAP, l = 20, top = 14, r = 20))
        if (old != null) options.addView(button(s(R.string.delete), false) {
            confirm(s(R.string.delete_theme), l.name, s(R.string.delete), true) { val used = prefs.themeNow == old.id; Themes.delete(old.id); page.close(false); if (used) rebuild() else { closeThemes(); themesPage() } }
        }, lp(MATCH, WRAP, l = 20, top = 4, r = 20))
    }

    look()
    fill()
    page = Page(s(if (old == null) R.string.new_theme else R.string.edit_theme), scrolling {
        addView(FrameLayout(context).apply { clip(this, 24); addView(face, flp(MATCH, MATCH)); foreground = round(0, 24, t.line) }, lp(dp(176), dp(280), top = 8, b = 14).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(options)
    })
    page.reopen = { themeEditor(old, l, new) }
}

private fun BrowserActivity.closeThemes() = overlays.toList().forEach { if ((it as? UiActivity.Page)?.titleView?.text == s(R.string.themes)) it.close(false) }

/** Any colour at all, by three sliders or by its number. */
fun BrowserActivity.colourSheet(from: Int, done: (Int) -> Unit) {
    val hsv = FloatArray(3).also { Color.colorToHSV(from, it) }
    fun colour() = Color.HSVToColor(hsv)
    fun code() = String.format(java.util.Locale.ROOT, "#%06X", colour() and 0xFFFFFF)
    val swatch = View(this)
    val hex = input("#2563EB", code())
    val bars = column()
    fun show(write: Boolean) { swatch.background = round(colour(), 18); if (write) hex.setText(code()) }
    fun fill() {
        fun track(vararg c: Int): Drawable = LayerDrawable(arrayOf(GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, c).apply { cornerRadius = dp(6).toFloat(); setSize(0, dp(12)) })).apply { setLayerInset(0, 0, dp(4), 0, dp(4)) }
        bars.removeAllViews()
        bars.addView(slider(s(R.string.hue), hsv[0].toInt(), 359, "°", track(*IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f % 360, 1f, 1f)) })) { hsv[0] = it.toFloat(); show(true) })
        bars.addView(slider(s(R.string.saturation), (hsv[1] * 100).toInt(), 100, track = track(Color.GRAY, Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))) { hsv[1] = it / 100f; show(true) })
        bars.addView(slider(s(R.string.brightness), (hsv[2] * 100).toInt(), 100, track = track(Color.BLACK, Color.WHITE)) { hsv[2] = it / 100f; show(true) })
    }
    show(false)
    fill()
    Sheet(s(R.string.colour_own)) { sh ->
        addView(line { addView(swatch, lp(dp(48), dp(48), r = 12)); addView(hex, lp(0, WRAP, 1f)) }, lp(MATCH, WRAP, l = 20, r = 20, top = 4, b = 6))
        addView(bars)
        addView(buttons(sh, s(R.string.save)) { sh.close(); done(colour()) })
    }
    hex.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun afterTextChanged(e: android.text.Editable) {
            if (!hex.hasFocus()) return
            val n = Regex("#?([0-9a-fA-F]{6})").matchEntire(e.toString().trim())?.groupValues?.get(1)?.toInt(16) ?: return
            Color.colorToHSV(n or 0xFF000000.toInt(), hsv)
            show(false); fill()
        }
    })
}
// endregion
