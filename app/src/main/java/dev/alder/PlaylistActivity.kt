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
 *
 * An open list is full of channels that no longer play, so its channels are tried, once a day, a few at a time while
 * the page is open ([Playlists.answers]): one that does not answer fades where it stands and is gone from the page the
 * next time it is drawn. The first visit waits a few seconds for the first answers, so the first page shown is of
 * channels that work.
 */
class PlaylistActivity : Screen() {
    private var list: Playlists.Playlist? = null
    private var entries = emptyList<Playlists.Entry>() // every channel of the playlist, as read
    private val dead = HashSet<String>() // the addresses that did not answer
    private val mine = HashSet<String>() // the addresses in My channels
    private var shown = emptyList<Playlists.Entry>()
    private var found: List<Playlists.Entry>? = null
    private var drawn = 0
    private var group: String? = null // null: every channel
    private val cards = mutableListOf<View>()
    private val cardOf = HashMap<String, View>() // the cards on the page, by address
    private val groupRows = mutableMapOf<String?, TextView>()
    private var waiting: Runnable? = null
    private var checker: java.util.concurrent.ExecutorService? = null
    @Volatile private var closed = false
    private var toCheck = 0
    private var checked = 0
    private var failed = 0
    private var before = emptySet<String>() // what was known dead when this check began
    @Volatile private var paused = false
    private var holding = false // the first page waits for the first answers
    private val release = Runnable { if (holding) { holding = false; drawGroups(); show(null, focus = true) } }
    private lateinit var groupsBox: LinearLayout
    private lateinit var grid: LinearLayout
    private lateinit var gridScroll: ScrollView
    private lateinit var count: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Playlists.all(this).firstOrNull { it.id == intent.getStringExtra("id") } ?: return finish()
        list = p
        // Coming across from the channels, the remote lands on the group that is open, not on whichever is level with
        // the card it left: resting on another group would change the page.
        groupsBox = HomingRow(this) { groupRows[group] }.apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(40)) }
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
        mine += Playlists.favourites(this).map { it.url }
        dead += Playlists.dead(this, p)
        val saved = Playlists.saved(this, p)
        if (saved != null) { entries = saved; begin(p) } else wait("")
        if (saved == null || Playlists.wantsFetch(p)) read(p)
    }

    private fun wait(words: String) {
        grid.removeAllViews()
        grid.addView(ring(), LinearLayout.LayoutParams(dp(28), dp(28)).apply { topMargin = dp(20) })
        count.text = words
    }

    /** The playlist from its address. What is on the screen stays when there is something on it: the new list shows next time. */
    private fun read(p: Playlists.Playlist): Unit = background({ Playlists.fetch(this, p) }) { r ->
        if (isFinishing || entries.isNotEmpty()) return@background
        grid.removeAllViews()
        val fresh = r.getOrNull() ?: return@background grid.addView(failed("Couldn't read the playlist. Check its address and the TV's connection.") { wait(""); read(p) })
        entries = fresh
        begin(p)
    }

    /** The channels are here: the page is drawn, and an open list's channels are tried when that is due. */
    private fun begin(p: Playlists.Playlist) {
        if (!Playlists.wantsCheck(this, p)) { drawGroups(); return show(null, focus = true) }
        // The first visit holds the page for the first answers, a few seconds at most; later visits start from the last findings.
        if (Playlists.hasFindings(this, p)) { drawGroups(); show(null, focus = true) }
        else { holding = true; wait("Finding the channels that work"); main.postDelayed(release, HOLD_MS) }
        toCheck = entries.size
        checked = 0
        failed = 0
        before = dead.toSet()
        // Quiet workers: below the screen's own work, and still while the page is not in front (a channel is playing).
        val pool = java.util.concurrent.Executors.newFixedThreadPool(CHECKERS) { work ->
            Thread { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); work.run() }.apply { isDaemon = true }
        }.also { checker = it }
        entries.forEach { e ->
            pool.execute {
                while (paused && !closed) runCatching { Thread.sleep(500) }
                if (closed) return@execute
                val ok = Playlists.answers(e.url)
                main.post { if (!closed && !isFinishing && !isDestroyed) answered(p, e, ok) }
            }
        }
    }

    private fun answered(p: Playlists.Playlist, e: Playlists.Entry, ok: Boolean) {
        checked++
        if (!ok) failed++
        if (ok) dead -= e.url else if (dead.add(e.url)) cardOf[e.url]?.let { card ->
            card.alpha = 0.35f
            card.findViewWithTag<TextView>("note")?.text = "Not working"
        }
        if (holding && checked >= minOf(FIRST, toCheck)) { main.removeCallbacks(release); release.run() }
        if (checked < toCheck) { if (!holding && found == null) count.text = "Checking channels$DOT${"%,d".format(java.util.Locale.UK, toCheck - checked)} to go"; return }
        checker?.shutdown()
        checker = null
        // Nearly nothing answered: that is the TV's connection, not the list. The findings are thrown away, the page
        // goes back to what was known before, and the next visit tries again.
        if (checkFailed(failed, toCheck)) {
            dead.clear(); dead += before
            drawGroups()
            return show(group, focus = !groupsBox.hasFocus())
        }
        // Every channel tried: the findings are kept for a day, and the groups say how many work.
        Playlists.setDead(this, p, dead.intersect(entries.map { it.url }.toSet()))
        if (found == null) count.text = channelCount(shown.count { it.url !in dead })
        if (!groupsBox.hasFocus()) drawGroups()
    }

    private fun working() = entries.filter { it.url !in dead }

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
                // After Find a channel the page shows what was found, not the group: resting on the group brings it back.
                if (has && (key != group || found != null)) waiting = Runnable { show(key) }.also { v.postDelayed(it, SWITCH_MS) }
            }
            row.setOnClickListener { waiting?.let(row::removeCallbacks); if (key != group || found != null) show(key); cards.firstOrNull()?.requestFocus() }
            groupRows[key] = row
            groupsBox.addView(row)
        }
        val alive = working()
        add(null, "All channels", alive.size)
        playlistGroups(alive).forEach { (name, n) -> add(name, name, n) }
        mark()
    }

    /** A line of the groups column: the group's name and how many channels it has; white under the remote, a dot when it is the one shown. */
    private fun groupRow(label: String, n: Int?): TextView = text("", SMALL, color = TEXT_2).apply {
        val words = if (n == null) label else "$label$DOT${"%,d".format(java.util.Locale.UK, n)}"
        tag = words
        text = words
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
        val on = key == group && found == null
        row.text = if (on) "•  $words" else words
        row.setTextColor(if (row.hasFocus()) BASE else if (on) TEXT else TEXT_2)
    }

    private fun show(key: String?, focus: Boolean = false) {
        group = key
        found = null
        draw(if (key == null) entries else entries.filter { it.group == key }, focus)
    }

    private fun find() = askName("Find a channel", hint = "BBC, News, Sport…") { words ->
        val hits = working().filter { it.name.contains(words, ignoreCase = true) }
        found = hits
        draw(hits, focus = hits.isNotEmpty())
        count.text = if (hits.isEmpty()) "Nothing found for $words" else "${"%,d".format(java.util.Locale.UK, hits.size)} found for $words"
    }

    /** The page of [what], without the channels known not to answer. */
    private fun draw(what: List<Playlists.Entry>, focus: Boolean) {
        shown = what.filter { it.url !in dead }
        drawn = 0
        cards.clear()
        cardOf.clear()
        grid.removeAllViews()
        gridScroll.scrollTo(0, 0)
        if (checker == null || found != null) count.text = channelCount(shown.size)
        mark()
        if (shown.isEmpty()) grid.addView(text("No channel here plays right now.", BODY, color = TEXT_2), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12); marginStart = dp(4) })
        more()
        if (focus) (cards.firstOrNull() ?: groupRows[group])?.let { it.post { it.requestFocus() } }
    }

    /** The next cards of the group: a playlist can hold thousands, so they are made a few rows at a time, as the remote goes down. */
    private fun more() {
        val until = minOf(shown.size, drawn + PAGE)
        for (i in drawn until until) {
            val e = shown[i]
            val row = (grid.getChildAt(grid.childCount - 1) as? LinearLayout)?.takeIf { i % COLUMNS != 0 }
                ?: LinearLayout(this).apply { clipChildren = false; clipToPadding = false }.also { grid.addView(it, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(2) }) }
            lateinit var card: View
            card = liveCard(e.name, if (e.url in mine) MINE else null, e.logo, CARD_W, held = {
                val now = Playlists.toggleFavourite(this, e)
                if (now) mine += e.url else mine -= e.url
                card.findViewWithTag<TextView>("note")?.text = if (now) MINE else ""
            }) { play(e) }
            val lit = card.onFocusChangeListener
            card.setOnFocusChangeListener { v, has -> lit?.onFocusChange(v, has); if (has && i >= drawn - COLUMNS * 2) more() }
            row.addView(card, LinearLayout.LayoutParams(-2, -2).apply { if (row.childCount > 0) marginStart = dp(LIVE_CARD_GAP) })
            cards += card
            cardOf[e.url] = card
        }
        drawn = until
    }

    /** Plays [e], with the channels round it for Up and Down: those of the page as it is now, the ones found dead since left out. */
    private fun play(e: Playlists.Entry) {
        val now = shown.filter { it.url !in dead || it === e }
        val index = now.indexOf(e).coerceAtLeast(0)
        val part = playWindow(index, now.size, windowFor(now.map { it.name.length + it.url.length }))
        val some = now.subList(part.first, part.last + 1)
        startActivity(Intent(this, LivePlayerActivity::class.java)
            .putExtra("names", some.map { it.name }.toTypedArray()).putExtra("urls", some.map { it.url }.toTypedArray())
            .putExtra("index", index - part.first))
    }

    override fun onStop() { super.onStop(); paused = true }
    override fun onStart() { super.onStart(); paused = false }

    override fun onDestroy() {
        closed = true
        main.removeCallbacks(release)
        // Left before every channel was tried: what was found is kept, and the next visit goes on from it.
        checker?.let { pool -> pool.shutdownNow(); list?.let { p -> Playlists.keepDead(this, p, dead) } }
        checker = null
        super.onDestroy()
    }

    private companion object {
        const val TOP = 40
        const val GROUPS_W = 210
        const val CARD_W = 146
        const val COLUMNS = 4
        const val PAGE = 48
        const val SWITCH_MS = 300L
        const val MINE = "In My channels"
        const val CHECKERS = 6 // channels tried at once: enough to finish a thousand in a few minutes, few enough for a stick
        const val FIRST = 48 // answers the first visit waits for: the first page of cards
        const val HOLD_MS = 7_000L // and the longest it waits for them
    }
}
