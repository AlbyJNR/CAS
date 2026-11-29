package dev.alder

import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * One of your playlists: its groups down the left, the channels of the group on the right. The channels follow the
 * remote down the groups. OK plays a channel; a held OK puts it in My channels (or takes it out), which the Live
 * page shows first. Find a channel looks through every group by name.
 */
class PlaylistActivity : Screen() {
    private var list: Playlists.Playlist? = null
    private var entries = emptyList<Playlists.Entry>()
    private var shown = emptyList<Playlists.Entry>()
    private var drawn = 0
    private var group: String? = null // null: every channel
    private val cards = mutableListOf<View>()
    private val groupRows = mutableMapOf<String?, TextView>()
    private var waiting: Runnable? = null
    private lateinit var groupsBox: LinearLayout
    private lateinit var grid: LinearLayout
    private lateinit var gridScroll: ScrollView
    private lateinit var count: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Playlists.all(this).firstOrNull { it.id == intent.getStringExtra("id") } ?: return finish()
        list = p
        groupsBox = column(Gravity.START).apply { setPadding(0, dp(4), 0, dp(40)) }
        grid = column(Gravity.START).apply { clipChildren = false; clipToPadding = false; setPadding(dp(8), dp(8), dp(8), dp(40)) }
        gridScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(grid) }
        count = text("", SMALL, color = TEXT_3)
        val head = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM
            addView(text(p.name, SERIF_TITLE, serif = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(count, wrap())
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(BASE)
            addView(column(Gravity.START).apply {
                addView(head, LinearLayout.LayoutParams(-1, -2))
                addView(LinearLayout(context).apply {
                    addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(groupsBox) }, LinearLayout.LayoutParams(dp(GROUPS_W), -1))
                    // A pane of its own round the cards, which clips: the rows that have scrolled up stay under the name.
                    addView(FrameLayout(context).apply { addView(gridScroll, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(16) })
                }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })
            }, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = dp(PAD); rightMargin = dp(PAD - 8); topMargin = dp(TOP) })
        })
        Playlists.saved(this, p)?.let { entries = it; drawGroups(); show(null, focus = true) }
        if (entries.isNotEmpty() && !Playlists.wantsFetch(p)) return
        if (entries.isEmpty()) grid.addView(ring(), LinearLayout.LayoutParams(dp(28), dp(28)).apply { topMargin = dp(20) })
        read(p)
    }

    /** The playlist from its address. What is on the screen stays when there is something on it: the new list shows next time. */
    private fun read(p: Playlists.Playlist): Unit = background({ Playlists.fetch(this, p) }) { r ->
        if (isFinishing || entries.isNotEmpty()) return@background
        grid.removeAllViews()
        val fresh = r.getOrNull() ?: return@background grid.addView(failed("Couldn't read the playlist. Check its address and the TV's connection.") {
            grid.removeAllViews(); grid.addView(ring(), LinearLayout.LayoutParams(dp(28), dp(28)).apply { topMargin = dp(20) }); read(p)
        })
        entries = fresh
        drawGroups()
        show(null, focus = true)
    }

    private fun drawGroups() {
        groupsBox.removeAllViews()
        groupRows.clear()
        groupsBox.addView(groupRow("Find a channel", null).apply { setOnClickListener { find() } })
        fun add(key: String?, label: String, n: Int) {
            val row = groupRow(label, n)
            val lit = row.onFocusChangeListener
            row.setOnFocusChangeListener { v, has ->
                lit?.onFocusChange(v, has)
                waiting?.let(v::removeCallbacks)
                // The channels follow the remote down the groups, once it rests.
                if (has && key != group) waiting = Runnable { show(key) }.also { v.postDelayed(it, SWITCH_MS) }
            }
            row.setOnClickListener { waiting?.let(row::removeCallbacks); if (key != group) show(key); cards.firstOrNull()?.requestFocus() }
            groupRows[key] = row
            groupsBox.addView(row)
        }
        add(null, "All channels", entries.size)
        playlistGroups(entries).forEach { (name, n) -> add(name, name, n) }
    }

    /** A line of the groups column: the group's name and how many channels it has; white under the remote, a dot when it is the one shown. */
    private fun groupRow(label: String, n: Int?): TextView = text(if (n == null) label else "$label$DOT${"%,d".format(java.util.Locale.UK, n)}", SMALL, color = TEXT_2).apply {
        tag = if (n == null) label else "$label$DOT${"%,d".format(java.util.Locale.UK, n)}"
        isFocusable = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(34)
        setPadding(dp(12), 0, dp(12), 0)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) }
        setOnFocusChangeListener { _, has ->
            background = if (has) rounded(TEXT, 10) else null
            setTextColor(if (has) BASE else if (text.startsWith("•")) TEXT else TEXT_2)
        }
    }

    private fun mark() = groupRows.forEach { (key, row) ->
        val words = row.tag as? String ?: return@forEach
        row.text = if (key == group && shown !== found) "•  $words" else words
        row.setTextColor(if (row.hasFocus()) BASE else if (key == group) TEXT else TEXT_2)
    }

    private var found: List<Playlists.Entry>? = null

    private fun show(key: String?, focus: Boolean = false) {
        group = key
        found = null
        draw(if (key == null) entries else entries.filter { it.group == key }, focus)
    }

    private fun find() = askName("Find a channel", hint = "BBC, News, Sport…") { words ->
        val hits = entries.filter { it.name.contains(words, ignoreCase = true) }
        found = hits
        draw(hits, focus = hits.isNotEmpty())
        count.text = if (hits.isEmpty()) "Nothing found for $words" else "${hits.size} found for $words"
    }

    private fun draw(what: List<Playlists.Entry>, focus: Boolean) {
        shown = what
        drawn = 0
        cards.clear()
        grid.removeAllViews()
        gridScroll.scrollTo(0, 0)
        count.text = channelCount(what.size)
        mark()
        more()
        if (focus) cards.firstOrNull()?.let { it.post { it.requestFocus() } }
    }

    /** The next cards of the group: a playlist can hold thousands, so they are made a few rows at a time, as the remote goes down. */
    private fun more() {
        val until = minOf(shown.size, drawn + PAGE)
        for (i in drawn until until) {
            val e = shown[i]
            val row = (grid.getChildAt(grid.childCount - 1) as? LinearLayout)?.takeIf { i % COLUMNS != 0 }
                ?: LinearLayout(this).apply { clipChildren = false; clipToPadding = false }.also { grid.addView(it, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(2) }) }
            lateinit var card: View
            card = liveCard(e.name, if (Playlists.isFavourite(this, e.url)) MINE else null, e.logo, CARD_W, held = {
                card.findViewWithTag<TextView>("note")?.text = if (Playlists.toggleFavourite(this, e)) MINE else ""
            }) { play(i) }
            val lit = card.onFocusChangeListener
            card.setOnFocusChangeListener { v, has -> lit?.onFocusChange(v, has); if (has && i >= drawn - COLUMNS * 2) more() }
            row.addView(card, LinearLayout.LayoutParams(-2, -2).apply { if (row.childCount > 0) marginStart = dp(LIVE_CARD_GAP) })
            cards += card
        }
        drawn = until
    }

    private fun play(index: Int) {
        val part = playWindow(index, shown.size)
        val some = shown.subList(part.first, part.last + 1)
        startActivity(Intent(this, LivePlayerActivity::class.java)
            .putExtra("names", some.map { it.name }.toTypedArray()).putExtra("urls", some.map { it.url }.toTypedArray())
            .putExtra("index", index - part.first))
    }

    private companion object {
        const val TOP = 40
        const val GROUPS_W = 210
        const val CARD_W = 146
        const val COLUMNS = 4
        const val PAGE = 48
        const val SWITCH_MS = 300L
        const val MINE = "In My channels"
    }
}
