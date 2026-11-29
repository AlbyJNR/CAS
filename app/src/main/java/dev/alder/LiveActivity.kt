package dev.alder

import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.alder.Screen.Companion.BASE
import dev.alder.Screen.Companion.BODY
import dev.alder.Screen.Companion.CAPS
import dev.alder.Screen.Companion.TEXT
import dev.alder.Screen.Companion.TEXT_3

/**
 * The Live page: the channels you marked (My channels), then a row each for kids, news and sport from CAS's own list
 * ([Live]), then your own playlists ([Playlists]). Every channel is a wide card with its name. OK plays the channel
 * at once. The remote opens on the channel played last.
 */
class LiveActivity : Screen() {
    private lateinit var rowsBox: LinearLayout
    private var shown: Live.Listing? = null
    private var asked = false
    private var stamp = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rowsBox = column(Gravity.START).apply { clipChildren = false; clipToPadding = false; setPadding(0, dp(6), 0, dp(40)) }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; addView(rowsBox) }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(BASE)
            clipChildren = false
            addView(column(Gravity.START).apply {
                clipChildren = false
                addView(text("Live", SERIF_TITLE, serif = true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(PAD) })
                // A pane of its own round the rows, which clips: the rows that have scrolled up stay under the page's name.
                addView(FrameLayout(context).apply { addView(scroll, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
            }, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(TOP) })
        })
        Playlists.seed(this, java.util.Locale.getDefault().country)
        draw(Live.current(this))
        if (intent.getBooleanExtra("add", false)) rowsBox.post { addPlaylist() }
    }

    override fun onResume() {
        super.onResume()
        // Back from a playlist: a channel marked there, or a playlist added, shows here.
        if (stamp != Playlists.stamp(this)) shown?.let(::draw)
        // The list file, read again a few times a day: a channel that moved is put right without a new version.
        if (asked || !Live.wantsFetch(this)) return
        asked = true
        background({ Live.fetch(this) ?: error("no list") }) { r ->
            val fresh = r.getOrNull() ?: return@background
            val now = newer(shown, fresh) ?: return@background
            if (!isFinishing && shown?.let { sameLive(it, now) } != true) draw(now)
        }
    }

    private fun draw(list: Live.Listing) {
        shown = list
        stamp = Playlists.stamp(this)
        // The card under the remote is found again after the page is drawn afresh (a playlist renamed, a channel marked):
        // without that, every redraw threw the remote back to the channel played last.
        val held = generateSequence(currentFocus) { it.parent as? View }.firstNotNullOfOrNull { it.tag as? String }?.takeIf { it.startsWith(KEY) }
        var again: View? = null
        rowsBox.removeAllViews()
        val mine = Playlists.favourites(this).map { Live.Channel("my:" + it.url.hashCode(), it.name, "stream", it.url, null, emptyList(), null) }
        // An "app" card is for a channel that plays in an app the TV has; with no such app here, it is left out.
        val rows = (listOf(Live.Row("My channels", mine)) + list.rows.map { r -> Live.Row(r.name, r.channels.filter { it.kind != "app" || launcher(it) != null }) })
            .filter { it.channels.isNotEmpty() }
        val streams = rows.flatMap { it.channels }.filter { it.kind == "stream" }
        val last = Live.last(this)
        var first: View? = null
        var back: View? = null
        fun line(name: String): LinearLayout {
            rowsBox.addView(caps(name), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(PAD); topMargin = dp(if (rowsBox.childCount > 0) 14 else 4) })
            val line = LinearLayout(this).apply { clipChildren = false; clipToPadding = false; setPadding(dp(PAD), dp(10), dp(PAD), dp(6)) }
            rowsBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; addView(line) })
            return line
        }
        fun LinearLayout.put(card: View) {
            // The card under the remote keeps the page's margin on both sides: Android's own scroll stops with it hard against the screen's edge.
            val lit = card.onFocusChangeListener
            card.setOnFocusChangeListener { v, has -> lit?.onFocusChange(v, has); if (has) v.post { reveal(v) } }
            addView(card, LinearLayout.LayoutParams(-2, -2).apply { if (childCount > 0) marginStart = dp(LIVE_CARD_GAP) })
        }
        rows.forEach { r ->
            val line = line(r.name)
            r.channels.forEach { ch ->
                val card = liveCard(ch.name, ch.note) { open(ch, streams) }.apply { tag = KEY + ch.id }
                if (first == null) first = card
                if (ch.id == last) back = card
                if (card.tag == held) again = card
                line.put(card)
            }
        }
        // Your own playlists: each opens as a screen of its own; a held OK renames it, reads it again or takes it away.
        val lists = line("Playlists")
        Playlists.all(this).forEach { p ->
            val card = liveCard(p.name, if (p.count > 0) channelCount(p.count) else null, held = { manage(p) }) {
                startActivity(Intent(this, PlaylistActivity::class.java).putExtra("id", p.id))
            }.apply { tag = KEY + "playlist:" + p.id }
            if (card.tag == held) again = card
            if (first == null) first = card
            lists.put(card)
        }
        val add = liveCard("Add a playlist", null) { addPlaylist() }.apply { tag = KEY + "add" }
        if (add.tag == held) again = add
        if (first == null) first = add
        lists.put(add)
        (again ?: back ?: first)?.let { it.post { it.requestFocus() } }
    }

    private fun reveal(card: View) {
        val strip = card.parent?.parent as? HorizontalScrollView ?: return
        val left = card.left - dp(PAD)
        val right = card.right + dp(PAD)
        if (left < strip.scrollX) strip.smoothScrollTo(left, 0) else if (right > strip.scrollX + strip.width) strip.smoothScrollTo(right - strip.width, 0)
    }

    /** A new playlist: one of the open lists by name, or an address you type (a provider's, or any other). */
    private fun addPlaylist() {
        val have = Playlists.all(this).map { it.url }
        val open = OPEN_LISTS.filter { it.second !in have }
        // No "Cancel" line: Back closes it, and the list must fit the screen with room above and below.
        choose("Add a playlist", open.map { it.first } + listOf("Type an address"),
            "Open lists from GitHub. CAS did not make them, and some channels do not play.") { i ->
            when {
                i < open.size -> startActivity(Intent(this, PlaylistActivity::class.java).putExtra("id", Playlists.add(this, open[i].first, open[i].second, open = true).id))
                i == open.size -> typePlaylist()
            }
        }
    }

    private fun typePlaylist() = askName("The playlist's address", hint = "example.com/list.m3u") { typed ->
        val url = playlistAddress(typed) ?: return@askName choose("That is not a web address", listOf("OK"), "A playlist's address looks like example.com/list.m3u.") {}
        val p = Playlists.add(this, playlistName(url), url)
        startActivity(Intent(this, PlaylistActivity::class.java).putExtra("id", p.id))
    }

    private fun manage(p: Playlists.Playlist) = choose(p.name, listOf("Rename", "Remove", "Cancel")) {
        when (it) {
            0 -> askName("Name the playlist", initial = p.name) { name -> Playlists.rename(this, p.id, name); shown?.let(::draw) }
            1 -> { Playlists.remove(this, p.id); shown?.let(::draw) }
        }
    }

    private fun open(ch: Live.Channel, streams: List<Live.Channel>) {
        Live.setLast(this, ch.id)
        when (ch.kind) {
            "stream" -> startActivity(Intent(this, LivePlayerActivity::class.java)
                .putExtra("names", streams.map { it.name }.toTypedArray()).putExtra("urls", streams.map { it.url.orEmpty() }.toTypedArray())
                .putExtra("ids", streams.map { it.id }.toTypedArray()).putExtra("index", streams.indexOf(ch).coerceAtLeast(0)))
            "twitch" -> startActivity(Intent(this, LiveWebActivity::class.java).putExtra("channel", ch.channel).putExtra("name", ch.name))
            "app" -> launcher(ch)?.let { runCatching { startActivity(it) } }
        }
    }

    /** The way into the first of the channel's apps that this TV has, or null. */
    private fun launcher(ch: Live.Channel): Intent? = ch.packages.firstNotNullOfOrNull {
        packageManager.getLeanbackLaunchIntentForPackage(it) ?: packageManager.getLaunchIntentForPackage(it)
    }

    private companion object {
        const val TOP = 40
        const val KEY = "card:" // a card's tag: what it is, to find it again after a redraw
    }
}

internal const val LIVE_CARD_W = 150
internal const val LIVE_CARD_H = 76
internal const val LIVE_CARD_GAP = 12
private const val LIVE_TILE_R = 12
private const val LIVE_LOGO = 30

/**
 * A channel's card: its name on a wide tile ([logo] beside it when the playlist gives one), white under the remote;
 * [note] under it ("UK only", "Sound only"), which the caller may change (the view tagged "note"). A held OK calls [held].
 */
internal fun Screen.liveCard(name: String, note: String?, logo: String? = null, widthDp: Int = LIVE_CARD_W, held: (() -> Unit)? = null, open: () -> Unit): View {
    val label = text(name, BODY, bold = true).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    val face = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(10), 0, dp(10), 0) }
    if (logo != null) {
        val picture = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        face.addView(picture, LinearLayout.LayoutParams(dp(LIVE_LOGO), dp(LIVE_LOGO)).apply { marginEnd = dp(8) })
        label.maxWidth = dp(widthDp - 20 - LIVE_LOGO - 8)
        Images.load(logo, picture, dp(LIVE_LOGO), failed = { picture.visibility = View.GONE }, done = { picture.visibility = View.VISIBLE })
    }
    face.addView(label, LinearLayout.LayoutParams(-2, -2))
    val tile = FrameLayout(this).apply { background = glass(LIVE_TILE_R); addView(face, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }
    val under: TextView = text(note ?: "", CAPS, color = TEXT_3).apply { maxLines = 1; tag = "note" }
    return column(Gravity.CENTER_HORIZONTAL).apply {
        isFocusable = true
        defaultFocusHighlightEnabled = false
        clipChildren = false
        contentDescription = listOfNotNull(name, note).joinToString(", ")
        addView(tile, LinearLayout.LayoutParams(dp(widthDp), dp(LIVE_CARD_H)))
        addView(under, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(5) })
        setOnFocusChangeListener { v, has ->
            tile.background = if (has) rounded(TEXT, LIVE_TILE_R) else glass(LIVE_TILE_R)
            label.setTextColor(if (has) BASE else TEXT)
            v.grow(has, 1.06f).start()
        }
        setOnClickListener { open() }
        if (held != null) setOnLongClickListener { held(); true }
    }
}
