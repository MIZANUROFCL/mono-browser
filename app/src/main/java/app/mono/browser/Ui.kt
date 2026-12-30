package app.mono.browser

import java.util.Locale
import android.content.res.Resources
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Things that arrive: quick off the mark, then a long soft landing. */
val ARRIVE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
/** Things that leave or move aside. */
val EASE = PathInterpolator(0.3f, 0f, 0.1f, 1f)
/** Damped spring that passes its target by a hair before it settles. */
val SPRING = Interpolator { x -> 1 - exp(-6.5f * x) * (cos(6f * x) + 6.5f / 6f * sin(6f * x)) * (1 - x) }

/** Makes the view give a little under the finger and spring back. */
fun <V : View> V.springy(scale: Float = 0.9f): V = apply {
    fun to(v: Float) = ObjectAnimator.ofPropertyValuesHolder(this, PropertyValuesHolder.ofFloat(View.SCALE_X, v), PropertyValuesHolder.ofFloat(View.SCALE_Y, v))
    stateListAnimator = StateListAnimator().apply {
        addState(intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled), to(scale).apply { duration = 110; interpolator = ARRIVE })
        addState(intArrayOf(), to(1f).apply { duration = 420; interpolator = SPRING })
    }
}

fun mix(a: Int, b: Int, f: Float) = Color.rgb(
    (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
    (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
    (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
)

fun alpha(c: Int, a: Float) = Color.argb((a * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))

/** Black, white and greys. One accent can be put on top; 0 is none, and [WALLPAPER] the phone's own colour. */
class Theme(ctx: Context, val dark: Boolean, accentIndex: Int, val private: Boolean, val look: Look? = null, val back: Backdrop? = null) {
    private val own = look?.own ?: 0
    /** True while the app has no colour at all, not even in the icons of sites. */
    val mono = own == 0 && accentIndex !in 1..ACCENTS.lastIndex && (accentIndex != WALLPAPER || Build.VERSION.SDK_INT < 31)
    val bg = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    val surface = if (dark) 0xFF141414.toInt() else 0xFFFFFFFF.toInt()
    val field = if (dark) 0xFF1F1F1F.toInt() else 0xFFF2F2F2.toInt()
    val text = if (dark) 0xFFF5F5F5.toInt() else 0xFF0A0A0A.toInt()
    /** Stronger where a picture shines through from below. */
    val text2 = if (back != null && look?.all == true) (if (dark) 0xFFC0C0C0.toInt() else 0xFF4A4A4A.toInt()) else if (dark) 0xFF9E9E9E.toInt() else 0xFF6B6B6B.toInt()
    val line = if (dark) 0xFF2A2A2A.toInt() else 0xFFE6E6E6.toInt()
    /** For things which are there but off. */
    val soft = if (dark) 0xFF3A3A3A.toInt() else 0xFFD9D9D9.toInt()
    val accent = when {
        mono -> text
        own != 0 -> readable(own or 0xFF000000.toInt(), if (dark) surface else field)
        accentIndex == WALLPAPER -> ctx.getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
        else -> ACCENTS[accentIndex].let { if (dark) mix(it, Color.WHITE, 0.35f) else it }
    }
    val onAccent = if (if (own != 0) contrast(accent, Color.WHITE) < 4 else dark) 0xFF0A0A0A.toInt() else Color.WHITE
    val danger = if (mono) text else if (dark) 0xFFFF8A80.toInt() else 0xFFC62828.toInt()

    companion object {
        val ACCENTS = intArrayOf(0, 0xFF2563EB.toInt(), 0xFF0E8A9E.toInt(), 0xFF15803D.toInt(), 0xFFC2410C.toInt(), 0xFFBE185D.toInt(), 0xFF7C3AED.toInt())
        const val WALLPAPER = 7
        val GREY = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }
}

/** What the phone itself speaks, which the app need not. */
val phoneLocale: Locale get() = Resources.getSystem().configuration.locales[0]

/** This context in the app's one language, dates and numbers included, whatever the phone speaks. */
fun Context.inEnglish(): Context = createConfigurationContext(Configuration(resources.configuration).apply { setLocale(Locale.ENGLISH) })

/** "5 minutes ago" in the app's language. */
fun Context.ago(time: Long): String {
    val m = maxOf(0, System.currentTimeMillis() - time) / 60_000
    val locale = resources.configuration.locales[0]
    val f = android.icu.text.RelativeDateTimeFormatter.getInstance(locale)
    fun past(n: Long, u: android.icu.text.RelativeDateTimeFormatter.RelativeUnit) = f.format(n.toDouble(), android.icu.text.RelativeDateTimeFormatter.Direction.LAST, u)
    return when {
        m < 60 -> past(m, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.MINUTES)
        m < 24 * 60 -> past(m / 60, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.HOURS)
        m < 7 * 24 * 60 -> past(m / 60 / 24, android.icu.text.RelativeDateTimeFormatter.RelativeUnit.DAYS)
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale).format(java.util.Date(time))
    }
}

/** Activity base with the view factories, bottom sheets and full-screen pages the whole app is built from. */
@SuppressLint("ClickableViewAccessibility")
abstract class UiActivity : Activity() {
    private var spoken: Resources? = null
    override fun getResources(): Resources = spoken ?: baseContext.inEnglish().resources.also { spoken = it }

    override fun onConfigurationChanged(c: Configuration) {
        spoken = null
        super.onConfigurationChanged(c)
    }

    lateinit var t: Theme
    lateinit var root: FrameLayout
    var insetL = 0
    var insetT = 0
    var insetR = 0
    var insetB = 0
    val overlays = ArrayList<Overlay>()

    fun dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
    fun s(id: Int, vararg a: Any): String = if (a.isEmpty()) getString(id) else getString(id, *a)
    val systemDark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    // region Drawing
    fun round(color: Int, radius: Number, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    fun ripple(content: Drawable?, radius: Number): Drawable = RippleDrawable(ColorStateList.valueOf(alpha(t.text, 0.08f)), content, round(Color.WHITE, radius))

    fun clip(v: View, radius: Number) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) = o.setRoundRect(0, 0, view.width, view.height, dp(radius).toFloat())
        }
        v.clipToOutline = true
    }

    /** Shows a picture that came from a site, without its colours when the app has none. */
    fun ImageView.site(b: Bitmap) { setImageBitmap(b); colorFilter = if (t.mono) Theme.GREY else null }

    fun drawable(id: Int, color: Int): Drawable = getDrawable(id)!!.mutate().apply { setTint(color) }
    // endregion

    // region View factories
    fun text(str: CharSequence, size: Number = 15, color: Int = t.text, bold: Boolean = false, lines: Int = 0) = TextView(this).apply {
        text = str
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

    fun icon(id: Int, color: Int = t.text, pad: Number = 12, label: String? = null, click: ((View) -> Unit)? = null) = ImageView(this).apply {
        setImageDrawable(drawable(id, color))
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = dp(pad)
        setPadding(p, p, p, p)
        contentDescription = label
        if (click != null) { background = ripple(null, 24); springy(0.86f); setOnClickListener(click) }
    }

    fun column(f: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; f() }
    fun line(f: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; f() }
    fun lp(w: Int, h: Int, weight: Float = 0f, l: Number = 0, top: Number = 0, r: Number = 0, b: Number = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(l), dp(top), dp(r), dp(b)) }

    fun flp(w: Int, h: Int, g: Int = Gravity.NO_GRAVITY) = FrameLayout.LayoutParams(w, h, g)

    /** Filled when it is the main choice; otherwise just its label. */
    fun button(label: String, primary: Boolean = true, danger: Boolean = false, click: () -> Unit) =
        text(label, 15, if (danger && !t.mono) t.danger else if (primary) t.onAccent else t.text, true, 2).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = ripple(round(if (!primary) Color.TRANSPARENT else if (danger && !t.mono) alpha(t.danger, 0.12f) else t.accent, 24), 24)
            springy(0.95f)
            setOnClickListener { click() }
        }

    fun input(hint: String, value: String = "", multi: Boolean = false, uri: Boolean = false) = EditText(this).apply {
        this.hint = hint
        contentDescription = hint
        setText(value)
        textSize = 16f
        setTextColor(t.text)
        setHintTextColor(t.text2)
        highlightColor = alpha(t.accent, if (t.mono) 0.18f else 0.35f)
        background = round(t.field, 16)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        minHeight = dp(48)
        if (multi) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = Gravity.TOP
            typeface = Typeface.MONOSPACE
            textSize = 13f
        } else {
            inputType = InputType.TYPE_CLASS_TEXT or if (uri) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }
        if (Build.VERSION.SDK_INT >= 29) {
            textCursorDrawable = GradientDrawable().apply { setColor(t.accent); setSize(dp(2), 0) }
        }
    }

    /** The app's switch: a pill whose knob slides. It shows state only; its row takes the clicks. */
    inner class Toggle(on: Boolean) : View(this@UiActivity) {
        private var pos = if (on) 1f else 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var on = on
            set(v) {
                if (field == v) return
                field = v
                ValueAnimator.ofFloat(pos, if (v) 1f else 0f).setDuration(300).apply { interpolator = SPRING; addUpdateListener { pos = it.animatedValue as Float; invalidate() } }.start()
            }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(42), dp(25))
        override fun onDraw(c: Canvas) {
            val f = pos.coerceIn(0f, 1f)
            paint.color = mix(t.soft, t.accent, f)
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
            paint.color = mix(if (t.dark) t.text2 else Color.WHITE, t.onAccent, f)
            val r = height * (0.33f + 0.04f * pos)
            c.drawCircle(height / 2f + (width - height) * pos, height / 2f, r, paint)
        }
    }

    /** One list row. Reused by every list and settings page. */
    inner class Row : LinearLayout(this@UiActivity) {
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val title = text("", 15.5f, lines = 2)
        val sub = text("", 13, t.text2, lines = 2)
        val end = FrameLayout(context)

        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(20), dp(8), dp(12), dp(8))
            background = ripple(null, 0)
            addView(image, lp(dp(22), dp(22), r = 18))
            addView(column { addView(title); addView(sub, lp(MATCH, WRAP, top = 2)) }, lp(0, WRAP, 1f))
            addView(end, lp(WRAP, WRAP, l = 8))
        }

        fun set(icon: Int, titleText: CharSequence, subText: CharSequence?) = apply {
            if (icon == 0) image.visibility = View.GONE else { image.visibility = View.VISIBLE; image.colorFilter = null; image.setImageDrawable(drawable(icon, t.text)) }
            title.text = titleText
            sub.text = subText
            sub.visibility = if (subText.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        fun site(url: String, titleText: String, subText: String?) = apply {
            set(R.drawable.ic_globe, titleText, subText)
            Icons.get(url)?.let { b -> image.site(b) }
        }

        fun trailing(v: View?) = apply { end.removeAllViews(); if (v != null) end.addView(v) }
    }

    fun row(icon: Int, title: CharSequence, sub: CharSequence? = null, click: ((Row) -> Unit)? = null) = Row().apply {
        set(icon, title, sub)
        if (click != null) setOnClickListener { click(this) } else background = null
    }

    fun toggleRow(icon: Int, title: String, sub: String?, on: Boolean, change: (Boolean) -> Unit): Row {
        val sw = Toggle(on)
        return row(icon, title, sub) {
            sw.on = !sw.on
            it.stateDescriptionCompat(sw.on)
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            change(sw.on)
        }.trailing(sw).apply { setPadding(paddingLeft, paddingTop, dp(20), paddingBottom); stateDescriptionCompat(on) }
    }

    private fun View.stateDescriptionCompat(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) stateDescription = s(if (on) R.string.on else R.string.off)
    }

    fun header(title: String) = text(title, 12.5f, t.text2, true).apply { setPadding(dp(20), dp(24), dp(20), dp(6)) }

    /** A list backed by recycled [Row]s. */
    inner class Rows<T>(private val bind: Row.(T) -> Unit) : BaseAdapter() {
        var items: List<T> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }

        override fun getCount() = items.size
        override fun getItem(i: Int): T = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View = (old as? Row ?: Row().apply { background = null }).apply { bind(items[i]) }
    }

    fun <T> list(rows: Rows<T>, click: (T) -> Unit, long: ((T) -> Unit)? = null) = ListView(this).apply {
        divider = null
        selector = ripple(null, 0)
        isVerticalFadingEdgeEnabled = false
        clipToPadding = false
        adapter = rows
        setOnItemClickListener { _, _, i, _ -> click(rows.items[i]) }
        if (long != null) setOnItemLongClickListener { _, _, i, _ -> long(rows.items[i]); true }
    }
    // endregion

    // region Overlays
    abstract inner class Overlay {
        abstract val view: View
        var onClose: () -> Unit = {}
        var closed = false
            private set

        /** Opens this overlay again after the theme has changed, or null if it should just go away. */
        var reopen: (() -> Unit)? = null

        /** The VPN's own page, where its messages would say nothing new. */
        var isVpn = false

        abstract fun insets()
        protected abstract fun leave(done: () -> Unit)

        /** Handles the back key first. Return true to stay open. */
        var onBack: () -> Boolean = { false }

        fun close(animate: Boolean = true) {
            if (closed) return
            closed = true
            overlays.remove(this)
            hideKeyboard()
            onClose()
            if (animate) leave { root.removeView(view) } else root.removeView(view)
            overlaysChanged()
        }

        protected fun attach() {
            overlays.add(this)
            root.addView(view, flp(MATCH, MATCH))
            insets()
            overlaysChanged()
        }
    }

    open fun overlaysChanged() {}

    /** Panel that rises from the bottom and can be dragged away. */
    inner class Sheet(title: String? = null, head: View? = null, private val fill: View? = null, build: LinearLayout.(Sheet) -> Unit = {}) : Overlay() {
        private val scrim = View(this@UiActivity).apply { setBackgroundColor(if (t.dark) 0xB0000000.toInt() else 0x59000000); setOnClickListener { close() } }
        private val scroll = ScrollView(this@UiActivity).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val body = column()
        private val panel = object : LinearLayout(this@UiActivity) {
            private var y0 = 0f
            private var drag = false
            private var canDrag = false
            private var speed: VelocityTracker? = null

            // The panel itself moves, so speed is measured on the screen and not inside the panel.
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { speed?.recycle(); speed = VelocityTracker.obtain() }
                speed?.let { v -> MotionEvent.obtain(e).run { offsetLocation(0f, e.rawY - e.y); v.addMovement(this); recycle() } }
                return super.dispatchTouchEvent(e).also { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { speed?.recycle(); speed = null } }
            }

            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { y0 = e.rawY; drag = false; canDrag = if (fill != null) e.y < fill.top else !scroll.canScrollVertically(-1) }
                if (e.actionMasked == MotionEvent.ACTION_MOVE && !drag) {
                    val slop = ViewConfiguration.get(context).scaledTouchSlop
                    if (canDrag && e.rawY - y0 > slop || shelf != null && open < room && y0 - e.rawY > slop) { drag = true; canDrag = true; y0 = e.rawY; hold() }
                }
                return drag
            }

            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (!canDrag) return true
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { y0 = e.rawY; hold() }
                    MotionEvent.ACTION_MOVE -> if (!closed) {
                        animate().cancel(); scrim.animate().cancel()
                        // Up shows more. Down first takes that back; only a sheet which was small to begin with follows the finger away.
                        val to = openFrom - (e.rawY - y0)
                        if (shelf != null) stretch(to.coerceIn(0f, room))
                        translationY = if (openFrom > 0f) 0f else maxOf(0f, -to)
                        scrim.alpha = 1 - translationY / height }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!closed) {
                        val v = speed?.run { computeCurrentVelocity(1000); yVelocity } ?: 0f
                        if (shelf != null && translationY == 0f && (open > 0f || openFrom > 0f)) { settle(if (v < -dp(300)) true else if (v > dp(300)) false else open > room / 2); return true }
                        val away = e.actionMasked == MotionEvent.ACTION_UP && translationY > 0 && (v > dp(700) || translationY > height * 0.3f && v > -dp(300))
                        if (away) { flung = v; close() } else { animate().translationY(0f).setDuration(360).setInterpolator(ARRIVE); scrim.animate().alpha(1f).setDuration(200) }
                    }
                }
                return true
            }

            override fun onMeasure(w: Int, h: Int) {
                val width = minOf(MeasureSpec.getSize(w), dp(560))
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(h) * 0.9f).toInt(), if (fill != null) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            background = paper(t.surface, 24)
            isClickable = true
            addView(View(context).apply { background = round(t.line, 2) }, lp(dp(32), dp(4), top = 10, b = 6).apply { gravity = Gravity.CENTER_HORIZONTAL })
            if (title != null) addView(text(title, 18, bold = true, lines = 2).apply { setPadding(dp(22), dp(8), dp(22), dp(8)) })
            if (head != null) addView(head)
            if (fill != null) addView(fill, lp(MATCH, 0, 1f)) else addView(scroll.apply { addView(body) }, lp(MATCH, WRAP, 1f))
        }
        // What a sheet has more to show when it is pulled up.
        private var shelf: Shelf? = null
        private var open = 0f
        private var openFrom = 0f
        private var room = 0f
        private var settling: ValueAnimator? = null

        /** Keeps [v] below the body until the sheet is pulled up, and [foot] always in sight under both. */
        fun more(v: View, foot: View) {
            shelf = Shelf(v).also { body.addView(it, lp(MATCH, WRAP)) }
            panel.addView(foot)
            panel.getChildAt(0).run { contentDescription = s(R.string.all_tools); setOnClickListener { settle(open == 0f) } }
        }

        private fun hold() { settling?.cancel(); openFrom = open; if (open > 0f) shelf?.high = open.toInt() }

        private fun stretch(to: Float) { if (to != open) { open = to; shelf?.run { high = to.toInt(); show(to / room) } } }

        private fun settle(up: Boolean) {
            if (shelf == null) return
            settling = ValueAnimator.ofFloat(open, if (up) room else 0f).setDuration(340).apply {
                interpolator = ARRIVE
                var off = false
                addUpdateListener { stretch(it.animatedValue as Float) }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(x: Animator) { off = true }
                    // What did not fit on the screen can now be scrolled to.
                    override fun onAnimationEnd(x: Animator) { if (!off && up) shelf?.run { high = full } }
                })
                start()
            }
        }

        private var flung = 0f
        override val view = FrameLayout(this@UiActivity).apply {
            addView(scrim, flp(MATCH, MATCH))
            addView(panel, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }

        init {
            body.build(this)
            attach()
            scrim.alpha = 0f
            scrim.animate().alpha(1f).setDuration(260)
            panel.visibility = View.INVISIBLE
            panel.post {
                shelf?.run {
                    room = minOf(full.toFloat(), view.height * 0.9f - view.paddingTop * 0.9f - panel.height)
                    // On a low screen there is nothing to pull up, so everything is there from the start.
                    if (room < dp(60)) { high = full; show(1f); shelf = null }
                }
                panel.translationY = panel.height.toFloat()
                panel.visibility = View.VISIBLE
                panel.animate().translationY(0f).setDuration(420).setInterpolator(ARRIVE).withLayer()
            }
        }

        override fun insets() {
            panel.setPadding(0, 0, 0, if (fill != null) insetB else dp(12) + insetB)
            view.setPadding(insetL, insetT, insetR, 0)
        }

        override fun leave(done: () -> Unit) {
            // Whatever is behind can be used again straight away, and a flicked sheet keeps the speed of the flick.
            scrim.isClickable = false
            val left = panel.height - panel.translationY
            val time = if (flung > 0) (left * 1000 / flung).toLong().coerceIn(90, 240) else 240L
            scrim.animate().alpha(0f).setDuration(time)
            panel.animate().translationY(panel.height.toFloat()).setDuration(time).setInterpolator(if (flung > 0) DecelerateInterpolator(1.2f) else EASE).withLayer().withEndAction(done)
        }
    }

    /** Shows as much of [v] as it is [high], without laying it out again. */
    private class Shelf(private val v: View) : ViewGroup(v.context) {
        var high = 0
            set(x) { if (field != x) { field = x; requestLayout() } }
        val full get() = v.measuredHeight

        init { addView(v); show(0f) }

        fun show(part: Float) { v.alpha = part.coerceIn(0f, 1f); v.visibility = if (part > 0f) VISIBLE else INVISIBLE }

        override fun onMeasure(w: Int, h: Int) {
            v.measure(MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            setMeasuredDimension(MeasureSpec.getSize(w), high)
        }

        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) = v.layout(0, 0, r - l, v.measuredHeight)
    }

    /** Full-screen page with a title bar. */
    inner class Page(title: String, content: View, vararg actions: View) : Overlay() {
        val titleView = text(title, 18, bold = true, lines = 1)
        private val content = content
        override val view: LinearLayout = column {
            background = paper(t.bg)
            isClickable = true
            addView(line {
                setPadding(dp(4), dp(4), dp(8), dp(4))
                addView(icon(R.drawable.ic_arrow_left, label = s(R.string.back)) { if (!onBack()) close() }, lp(dp(48), dp(48)))
                addView(titleView, lp(0, WRAP, 1f, l = 8))
                for (a in actions) addView(a, lp(dp(48), dp(48)))
            })
            addView(content, lp(MATCH, 0, 1f))
        }

        init {
            attach()
            view.translationX = dp(72).toFloat()
            view.alpha = 0f
            view.animate().translationX(0f).alpha(1f).setDuration(360).setInterpolator(ARRIVE).withLayer()
        }

        private var zoomed = false

        /** Comes from behind the page instead of from the side. */
        fun zoom() = apply {
            zoomed = true
            view.animate().cancel()
            view.translationX = 0f
            view.scaleX = 1.08f
            view.scaleY = 1.08f
            view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320).setInterpolator(ARRIVE).withLayer()
        }

        override fun insets() {
            view.setPadding(insetL, insetT, insetR, 0)
            if (content is ViewGroup && (content is ListView || content is ScrollView)) {
                content.clipToPadding = false
                content.setPadding(0, 0, 0, insetB + dp(16))
            } else content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight, insetB)
        }

        override fun leave(done: () -> Unit) {
            val a = view.animate().alpha(0f).setDuration(200).setInterpolator(EASE).withLayer().withEndAction(done)
            if (zoomed) a.scaleX(1.08f).scaleY(1.08f) else a.translationX(dp(72).toFloat())
        }

        fun instant() = apply { view.animate().cancel(); view.translationX = 0f; view.scaleX = 1f; view.scaleY = 1f; view.alpha = 1f }
    }

    fun scrolling(f: LinearLayout.() -> Unit) = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(column(f)) }

    /** List with a placeholder for when it is empty. */
    fun orEmpty(list: ListView, icon: Int, message: String) = FrameLayout(this).apply {
        val e = column {
            gravity = Gravity.CENTER
            addView(icon(icon, t.text2, 0).apply { alpha = 0.6f }, lp(dp(40), dp(40), b = 18))
            addView(text(message, 15, t.text2).apply { gravity = Gravity.CENTER; setPadding(dp(40), 0, dp(40), 0) })
        }
        addView(e, flp(MATCH, MATCH))
        addView(list, flp(MATCH, MATCH))
        list.emptyView = e
    }
    // endregion

    // region Ready-made sheets
    fun menu(title: String?, items: List<Triple<Int, String, () -> Unit>>) = Sheet(title) { sh ->
        for ((ic, label, f) in items) addView(row(ic, label) { sh.close(); f() })
    }

    fun choose(title: String, options: List<String>, selected: Int, pick: (Int) -> Unit) = Sheet(title) { sh ->
        options.forEachIndexed { i, o ->
            addView(row(0, o) { sh.close(); pick(i) }.apply {
                minimumHeight = dp(52)
                if (i == selected) { this.title.setTextColor(t.accent); trailing(icon(R.drawable.ic_check, t.accent)) }
                isSelected = i == selected
            })
        }
    }

    /** Asks before doing something. Pass null for [cancelled] when there is nothing to choose. */
    fun confirm(title: String, message: String, ok: String, danger: Boolean = false, cancelled: (() -> Unit)? = {}, yes: () -> Unit): Sheet {
        var done = false
        return Sheet(title) { sh ->
            if (message.isNotEmpty()) addView(text(message, 15, t.text2).apply { setPadding(dp(22), dp(4), dp(22), dp(12)); setTextIsSelectable(true) })
            // With nothing to cancel there is one button, and closing the sheet counts as pressing it.
            addView(buttons(sh, ok, danger, cancelled != null) { done = true; sh.close(); yes() })
        }.apply { onClose = { if (!done) (cancelled ?: yes)() } }
    }

    fun buttons(sh: Sheet, ok: String, danger: Boolean = false, cancel: Boolean = true, yes: () -> Unit) = line {
        setPadding(dp(20), dp(12), dp(20), dp(4))
        if (cancel) addView(button(s(R.string.cancel), false) { sh.close() }, lp(0, WRAP, 1f, r = 5))
        addView(button(ok, true, danger, yes), lp(0, WRAP, 1f, l = if (cancel) 5 else 0))
    }

    /** Asks for one or more lines of text; [fields] are hint to initial value. */
    fun ask(title: String, fields: List<Pair<String, String>>, ok: String = s(R.string.save), cancelled: () -> Unit = {}, extra: (LinearLayout.() -> Unit)? = null, yes: (List<String>) -> Unit) {
        var done = false
        val inputs = fields.map { (h, v) -> input(h, v, uri = h.contains("URL")) }
        Sheet(title) { sh ->
            for (i in inputs) addView(i, lp(MATCH, WRAP, l = 20, r = 20, top = 5, b = 5))
            extra?.invoke(this)
            val go = { done = true; sh.close(); yes(inputs.map { it.text.toString().trim() }) }
            inputs.last().apply { imeOptions = EditorInfo.IME_ACTION_DONE; setOnEditorActionListener { _, _, _ -> go(); true } }
            addView(buttons(sh, ok) { go() })
        }.onClose = { if (!done) cancelled() }
        inputs.first().let { it.setSelection(it.text.length); showKeyboard(it) }
    }

    private var toastView: View? = null
    /** Room for the bars below a message. */
    protected open val toastGap get() = dp(124)

    private var lastToast: () -> Unit = {}

    /** Takes the message away, as it would lie over a sheet. What is returned brings it back. */
    fun holdToast(): () -> Unit {
        val v = toastView ?: return {}
        root.removeView(v)
        toastView = null
        return lastToast
    }

    /** Short message above the bars, with an optional action. */
    fun toast(msg: String, action: String? = null, f: () -> Unit = {}) {
        toastView?.let { root.removeView(it) }
        val v = line {
            background = round(t.text, 22)
            elevation = dp(6).toFloat()
            setPadding(dp(18), dp(4), dp(8), dp(4))
            minimumHeight = dp(44)
            val fg = t.bg
            addView(text(msg, 14, fg, lines = 3).apply { setPadding(0, dp(6), dp(10), dp(6)) }, lp(WRAP, WRAP, 1f))
            if (action != null) addView(text(action, 14, if (t.mono) fg else if (t.dark) mix(t.accent, Color.BLACK, 0.5f) else mix(t.accent, Color.WHITE, 0.5f), true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setPadding(dp(12), 0, dp(12), 0)
                setOnClickListener { this@line.visibility = View.GONE; f() }
            })
        }
        toastView = v
        lastToast = { toast(msg, action, f) }
        root.addView(v, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(dp(20), 0, dp(20), insetB + toastGap) })
        v.announceForAccessibility(msg)
        v.alpha = 0f
        v.translationY = dp(24).toFloat()
        v.animate().alpha(1f).translationY(0f).setDuration(420).setInterpolator(SPRING)
        App.ui(if (action != null) 4500 else 2400) { if (toastView === v) { toastView = null; v.animate().alpha(0f).translationY(dp(10).toFloat()).setDuration(180).setInterpolator(EASE).withEndAction { root.removeView(v) } } else root.removeView(v) }
    }
    // endregion

    fun showKeyboard(v: View) {
        v.requestFocus()
        // While the app is still opening there is nothing to type into yet.
        if (!hasWindowFocus() && v.isAttachedToWindow) return v.viewTreeObserver.addOnWindowFocusChangeListener(object : android.view.ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(on: Boolean) { if (on) { v.viewTreeObserver.removeOnWindowFocusChangeListener(this); if (v.isAttachedToWindow) showKeyboard(v) } }
        })
        v.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(v, 0) }, 60)
    }

    fun hideKeyboard() {
        val f = currentFocus ?: return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(f.windowToken, 0)
        if (f is EditText) f.clearFocus()
    }

    /** Lays the window out behind the system bars and reports their size through [insetsChanged]. */
    @Suppress("DEPRECATION")
    fun edgeToEdge() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = if (Build.VERSION.SDK_INT < 26 && !t.dark) 0xFF000000.toInt() else Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        window.setBackgroundDrawable(ColorDrawable(t.bg))
        root.setOnApplyWindowInsetsListener { _, i ->
            insetL = i.systemWindowInsetLeft
            insetT = i.systemWindowInsetTop
            insetR = i.systemWindowInsetRight
            insetB = i.systemWindowInsetBottom
            if (Build.VERSION.SDK_INT >= 28) i.displayCutout?.let { c ->
                insetL = maxOf(insetL, c.safeInsetLeft)
                insetR = maxOf(insetR, c.safeInsetRight)
                insetT = maxOf(insetT, c.safeInsetTop)
            }
            insetsChanged()
            overlays.toList().forEach { it.insets() }
            if (Build.VERSION.SDK_INT >= 30) WindowInsets.CONSUMED else i.consumeSystemWindowInsets()
        }
    }

    /** Whether the phone's own icons above and below the app have to be white. */
    open val whiteStatus get() = t.dark
    open val whiteNav get() = t.dark

    val keyboardOpen get() = insetB > dp(140)

    @Suppress("DEPRECATION")
    fun systemBars(hidden: Boolean) {
        var f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (!whiteStatus) f = f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (!whiteNav && Build.VERSION.SDK_INT >= 26) f = f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (hidden) f = f or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        window.decorView.systemUiVisibility = f
        if (Build.VERSION.SDK_INT >= 30) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance((if (whiteStatus) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) or if (whiteNav) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS, light)
        }
    }

    abstract fun insetsChanged()
}
