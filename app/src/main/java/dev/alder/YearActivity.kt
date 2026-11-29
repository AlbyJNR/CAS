package dev.alder

import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The year in film, or in TV (Alan, 2026-11-29): a way back through the years. The years run along the top, this
 * year first; under them the months of the year in view. The best three stand as posters, the winner the largest
 * and in the middle; the places after them are a numbered list beside the posters. The screen follows the remote as
 * it rests on a year or a month. OK on a poster or a line opens that title.
 */
class YearActivity : Screen() {
    private val tv by lazy { intent.getBooleanExtra("tv", false) }
    private val country by lazy { java.util.Locale.getDefault().country.ifEmpty { "GB" } }
    private val today = java.time.LocalDate.now()
    private var year = today.year
    private var month: Int? = null
    private val lists = mutableMapOf<String, List<ImdbPick>>() // this visit's answers, by year and month
    private val yearChips = mutableMapOf<Int, TextView>()
    private val monthChips = mutableMapOf<Int?, TextView>()
    private var request = 0
    private var waiting: Runnable? = null
    private var firstFocus = true
    private lateinit var monthLine: LinearLayout
    private lateinit var podium: LinearLayout
    private lateinit var rest: LinearLayout
    private lateinit var restScroll: ScrollView
    private lateinit var word: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val yearLine = HomingRow(this) { yearChips[year] }.apply { clipChildren = false; setPadding(dp(6), dp(4), dp(PAD), dp(4)) }
        (today.year downTo FIRST_YEAR).forEach { y ->
            val c = strip(y.toString(), y == year, { y != year }) { year = y; month = null; showMonths(); show() }
            yearChips[y] = c
            yearLine.addView(c, LinearLayout.LayoutParams(-2, -2).apply { if (yearLine.childCount > 0) marginStart = dp(6) })
        }
        monthLine = HomingRow(this) { monthChips[month] }.apply { clipChildren = false; setPadding(dp(6), dp(4), dp(PAD), dp(4)) }
        podium = LinearLayout(this).apply { gravity = Gravity.BOTTOM; clipChildren = false; clipToPadding = false; setPadding(dp(8), dp(12), dp(8), dp(8)) }
        rest = column(Gravity.START).apply { clipChildren = false; clipToPadding = false; setPadding(dp(4), dp(4), dp(4), dp(40)) }
        restScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(rest) }
        word = text("", BODY, color = TEXT_2)
        val head = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM
            addView(text(if (tv) "The year in TV" else "The year in film", SERIF_TITLE, serif = true).apply { maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text("Ratings from IMDb", SMALL, color = TEXT_3), wrap())
        }
        fun scroller(line: View) = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; addView(line) }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(BASE)
            clipChildren = false
            addView(column(Gravity.START).apply {
                clipChildren = false
                addView(head, LinearLayout.LayoutParams(-1, -2).apply { marginStart = dp(6); marginEnd = dp(6) })
                addView(scroller(yearLine), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                addView(scroller(monthLine), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
                addView(word, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8); topMargin = dp(10) })
                addView(LinearLayout(context).apply {
                    clipChildren = false
                    addView(podium, LinearLayout.LayoutParams(-2, -2)) // at the top of its space, the three posters level at their feet
                    // A pane of its own round the list, which clips: the lines that have scrolled up stay under the months.
                    addView(FrameLayout(context).apply { addView(restScroll, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(20) })
                }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(2) })
            }, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = dp(PAD - 6); rightMargin = dp(PAD - 6); topMargin = dp(TOP) })
        })
        showMonths()
        show()
    }

    /** A chip of the years or the months: [pick] runs when the remote rests on it (or OK is pressed) and [changes] says it is not the one in view. */
    private fun strip(label: String, on: Boolean, changes: () -> Boolean, pick: () -> Unit): TextView {
        val c = chip(label, on)
        val lit = c.onFocusChangeListener
        c.setOnFocusChangeListener { v, has ->
            lit?.onFocusChange(v, has)
            waiting?.let(v::removeCallbacks)
            if (has && changes()) waiting = Runnable { if (changes()) pick() }.also { v.postDelayed(it, SWITCH_MS) }
        }
        c.setOnClickListener { waiting?.let(c::removeCallbacks); if (changes()) pick() else podium.getChildAt(1)?.requestFocus() ?: podium.getChildAt(0)?.requestFocus() }
        return c
    }

    /** The months of the year in view that have begun, after "All year". */
    private fun showMonths() {
        monthLine.removeAllViews()
        monthChips.clear()
        fun add(m: Int?, label: String) {
            val c = strip(label, m == month, { m != month }) { month = m; show() }
            monthChips[m] = c
            monthLine.addView(c, LinearLayout.LayoutParams(-2, -2).apply { if (monthLine.childCount > 0) marginStart = dp(6) })
        }
        add(null, "All year")
        monthsOf(year, today).forEach { m -> add(m, java.time.Month.of(m).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK)) }
    }

    private fun show() {
        yearChips.forEach { (y, c) -> c.select(y.toString(), y == year); if (c.hasFocus()) c.chipFocus(true) }
        monthChips.forEach { (m, c) -> c.select(if (m == null) "All year" else java.time.Month.of(m).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK), m == month); if (c.hasFocus()) c.chipFocus(true) }
        val y = year
        val m = month
        val key = "$y/$m"
        val token = ++request
        lists[key]?.let { return draw(it) }
        podium.removeAllViews()
        rest.removeAllViews()
        word.text = ""
        podium.addView(ring(), LinearLayout.LayoutParams(dp(28), dp(28)).apply { topMargin = dp(20) })
        background({ imdbPeriodBest(y, m, tv, country) }) { r ->
            if (isFinishing || token != request) return@background
            val picks = r.getOrNull()
            podium.removeAllViews()
            if (picks == null) return@background podium.addView(failed("Couldn't reach IMDb. Check the TV's connection.") { monthChips[month]?.requestFocus(); show() })
            lists[key] = picks
            draw(picks)
        }
    }

    private fun draw(picks: List<ImdbPick>) {
        podium.removeAllViews()
        rest.removeAllViews()
        restScroll.scrollTo(0, 0)
        val name = (month?.let { java.time.Month.of(it).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK) + " " } ?: "") + year
        word.text = if (picks.isEmpty()) "Nothing to show for $name yet." else "The best of $name"
        if (picks.isEmpty()) { firstFocus = false; return } // an empty year (the first days of January): the remote stays on the years
        // The podium: second, first, third, the winner the largest and in the middle.
        val stands = listOfNotNull(picks.getOrNull(1)?.let { it to SECOND_W }, picks[0] to FIRST_W, picks.getOrNull(2)?.let { it to THIRD_W })
        var winner: View? = null
        stands.forEach { (pk, w) ->
            val stand = stand(pk, w)
            if (pk === picks[0]) winner = stand
            podium.addView(stand, LinearLayout.LayoutParams(-2, -2).apply { if (podium.childCount > 0) marginStart = dp(14) })
        }
        val lineW = resources.displayMetrics.widthPixels - dp(2 * PAD) - dp(SECOND_W + FIRST_W + THIRD_W + 2 * 14 + 16 + 20 + 8)
        picks.drop(3).forEach { pk -> rest.addView(rankedLine(pk, year = false) { open(it) }, LinearLayout.LayoutParams(lineW, -2)) }
        // The remote starts on the winner; after that it stays on the years and months as they are moved along.
        if (firstFocus) { firstFocus = false; winner?.let { it.post { it.requestFocus() } } }
    }

    /** One of the three on the podium: its poster, with its place in large figures and its rating on it, and its name under it. */
    private fun stand(pk: ImdbPick, widthDp: Int): View {
        val poster = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(GLASS) }
        // A shade up from the foot of the poster, so the figure reads on any picture.
        val shade = View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0)) }
        val rim = View(this)
        val place = text("${pk.rank}", if (pk.rank == 1) 46f else 34f, bold = true, color = Color.WHITE)
        val name = text(pk.name, SMALL, bold = true, color = TEXT_2).apply { setLines(2); ellipsize = TextUtils.TruncateAt.END }
        val badge = text(pk.rating ?: "", SMALL, bold = true, color = Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = rounded(SCORE_COLOURS[scoreBand(pk.rating)], 6)
            visibility = if (pk.rating == null) View.GONE else View.VISIBLE
        }
        Images.load(pk.poster, poster, dp(widthDp))
        return column(Gravity.START).apply {
            isFocusable = true
            defaultFocusHighlightEnabled = false
            clipChildren = false
            contentDescription = "${pk.rank}. ${pk.name}, ${pk.rating ?: ""}"
            addView(FrameLayout(context).apply {
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(8).toFloat())
                }
                clipToOutline = true
                addView(poster, FrameLayout.LayoutParams(-1, -1))
                addView(shade, FrameLayout.LayoutParams(-1, dp(widthDp * 3 / 5), Gravity.BOTTOM))
                addView(place, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(9); bottomMargin = dp(2) })
                addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { topMargin = dp(7); rightMargin = dp(7) })
                addView(rim, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(dp(widthDp), dp(widthDp * 3 / 2)))
            addView(name, LinearLayout.LayoutParams(dp(widthDp), -2).apply { topMargin = dp(8) })
            setOnFocusChangeListener { v, has ->
                rim.background = if (has) GradientDrawable().apply { setStroke(dp(3), TEXT); cornerRadius = dp(8).toFloat() } else null
                name.setTextColor(if (has) TEXT else TEXT_2)
                v.grow(has, 1.04f).start()
            }
            setOnClickListener { open(pk) }
        }
    }

    private fun open(pk: ImdbPick) = startActivity(Intent(this, DetailsActivity::class.java)
        .putExtra("type", pk.type).putExtra("id", pk.id).putExtra("name", pk.name).putExtra("poster", pk.poster))

    private companion object {
        const val TOP = 36
        const val SWITCH_MS = 300L
        const val FIRST_W = 144
        const val SECOND_W = 116
        const val THIRD_W = 100
    }
}
