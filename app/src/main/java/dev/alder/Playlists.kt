package dev.alder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Your own playlists (Alan, 2026-11-29): CAS plays a list of channels that you give it, as an IPTV player does. A
 * playlist is an M3U address, from a provider or a public list. CAS supplies none of these and sends none of them
 * anywhere: the addresses stay on this TV (a provider's address can hold a user name and a password). A channel
 * plays as CAS itself; one that asks for another app's name or a made-up referrer is left out.
 */
object Playlists {
    /** [open]: one of the open lists CAS offers by name ([OPEN_LISTS]), not an address you typed. */
    class Playlist(val id: String, val name: String, val url: String, val at: Long, val count: Int, val open: Boolean = false)
    class Entry(val name: String, val url: String, val logo: String?, val group: String)

    const val FRESH_MS = 12 * 3600_000L
    const val MOST = 30_000 // channels kept from one playlist: a provider's list with every film in it can run to hundreds of thousands
    const val FETCH_MS = 90_000L // the longest a playlist may take to arrive
    const val LINE_MOST = 16_384 // characters in one line of a playlist; more is not a playlist (a typed address of a channel itself never ends a line)

    private fun prefs(c: Context) = c.getSharedPreferences("playlists", Context.MODE_PRIVATE)
    private fun file(c: Context, id: String) = File(File(c.filesDir, "playlists").apply { mkdirs() }, "$id.tsv")

    fun all(c: Context): List<Playlist> = runCatching { JSONArray(prefs(c).getString("all", "[]")) }.getOrNull().objects().mapNotNull { j ->
        Playlist(j.text("id") ?: return@mapNotNull null, j.text("name") ?: return@mapNotNull null, j.text("url") ?: return@mapNotNull null, j.optLong("at"), j.optInt("count"), j.optBoolean("open"))
    }

    private fun store(c: Context, list: List<Playlist>) = prefs(c).edit().putString("all", JSONArray(list.map {
        JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("at", it.at).put("count", it.count).put("open", it.open)
    }).toString()).apply()

    fun add(c: Context, name: String, url: String, open: Boolean = false): Playlist =
        Playlist(java.util.UUID.randomUUID().toString().take(8), name, url, 0L, 0, open).also { store(c, all(c) + it) }

    fun rename(c: Context, id: String, name: String) = store(c, all(c).map { if (it.id == id) Playlist(it.id, name, it.url, it.at, it.count, it.open) else it })

    fun remove(c: Context, id: String) {
        store(c, all(c).filter { it.id != id })
        file(c, id).delete(); deadFile(c, id).delete()
        prefs(c).edit().remove("checked:$id").apply()
    }

    /** The playlist's channels as last read, or null. Never touches the network. */
    fun saved(c: Context, p: Playlist): List<Entry>? = file(c, p.id).takeIf { it.exists() }?.let { f ->
        runCatching { f.useLines { lines -> lines.mapNotNull(::entryOf).toList() } }.getOrNull()
    }?.ifEmpty { null }

    fun wantsFetch(p: Playlist): Boolean = System.currentTimeMillis().let { it - p.at >= FRESH_MS || it < p.at }

    /** Reads the playlist from its address, line by line (a big one never sits whole in memory), and keeps what it found. Blocks. */
    fun fetch(c: Context, p: Playlist): List<Entry> {
        val conn = connect(p.url)
        try {
            val until = System.currentTimeMillis() + FETCH_MS
            val entries = conn.inputStream.bufferedReader().use { r -> parseM3u(generateSequence { boundedLine(r, until) }, open = p.open) }
            if (entries.isEmpty()) throw IOException("no channels in the playlist")
            val f = file(c, p.id)
            File(f.path + ".tmp").apply { bufferedWriter().use { w -> entries.forEach { w.write(lineOf(it)); w.newLine() } } }.renameTo(f)
            // Removed while it was being read: nothing of it stays on the TV (its addresses can hold a password).
            if (all(c).none { it.id == p.id }) { f.delete(); throw IOException("the playlist was removed") }
            store(c, all(c).map { if (it.id == p.id) Playlist(it.id, it.name, it.url, System.currentTimeMillis(), entries.size, it.open) else it })
            return entries
        } finally { conn.disconnect() }
    }

    /** A connection to [url] that answered well. A move between http and https, which Java does not follow by itself, is followed here: a short link to a provider's list is one. */
    private fun connect(url: String, hops: Int = 3): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", Http.userAgent)
        }
        val code = try { conn.responseCode } catch (e: IOException) { conn.disconnect(); throw IOException("no answer") } // not the exception's own words: they can hold the address
        if (code in 200..299) return conn
        val next = conn.getHeaderField("Location")?.takeIf { code in 300..399 && hops > 0 }?.let { runCatching { URL(URL(url), it).toString() }.getOrNull() }?.takeIf { it.startsWith("http") }
        conn.disconnect()
        return if (next != null) connect(next, hops - 1) else throw IOException("HTTP $code")
    }

    /**
     * The first time the Live page opens on this TV, the open list for the TV's own country is added by itself (Alan,
     * 2026-11-29: no typing, no picking). Once only: a list you remove stays removed. Nothing is fetched until it is opened.
     */
    fun seed(c: Context, country: String) {
        if (prefs(c).getBoolean("seeded", false)) return
        prefs(c).edit().putBoolean("seeded", true).apply()
        if (all(c).isEmpty()) openListFor(country)?.let { add(c, it.first, it.second, open = true) }
    }

    // ---------- Which channels answer (Alan, 2026-11-29): an open list is full of channels that no longer play ----------

    const val CHECK_MS = 24 * 3600_000L

    private fun deadFile(c: Context, id: String) = File(File(c.filesDir, "playlists").apply { mkdirs() }, "$id.dead")

    /** The addresses of the playlist's channels that did not answer at the last check. */
    fun dead(c: Context, p: Playlist): Set<String> = deadFile(c, p.id).takeIf { it.exists() }?.let { f -> runCatching { f.readLines().filter { it.isNotBlank() }.toHashSet() }.getOrNull() } ?: emptySet()

    /** Keeps what a check has found so far (the screen was left before it ended): the next visit starts from it. */
    fun keepDead(c: Context, p: Playlist, dead: Set<String>) {
        runCatching { val f = deadFile(c, p.id); File(f.path + ".tmp").apply { writeText(dead.joinToString("\n")) }.renameTo(f) }
    }

    /** Keeps the outcome of a whole check, and when it was made. */
    fun setDead(c: Context, p: Playlist, dead: Set<String>) {
        keepDead(c, p, dead)
        prefs(c).edit().putLong("checked:" + p.id, System.currentTimeMillis()).apply()
    }

    /** Whether any check of the playlist has left its findings on this TV. */
    fun hasFindings(c: Context, p: Playlist): Boolean = deadFile(c, p.id).exists()

    /**
     * Whether the playlist's channels are tried now: an open list only, once a day. A playlist you typed is never
     * tried: a provider counts connections, and a thousand of them in a minute could close the account.
     */
    fun wantsCheck(c: Context, p: Playlist): Boolean = p.open && checkDue(prefs(c).getLong("checked:" + p.id, 0L), System.currentTimeMillis())

    /** Whether the channel at [url] answers as a channel would. Blocks, for ten seconds at the very most. */
    fun answers(url: String, hops: Int = 2): Boolean = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000; readTimeout = 5_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", Http.userAgent)
        }
        try {
            val code = conn.responseCode
            // Java does not follow a move from http to https by itself: one step more, by hand.
            if (code in 300..399) return@runCatching hops > 0 && conn.getHeaderField("Location")?.let { URL(URL(url), it).toString() }?.takeIf { it.startsWith("http") }?.let { answers(it, hops - 1) } == true
            if (code !in 200..299) return@runCatching false
            val head = ByteArray(512)
            val n = conn.inputStream.use { it.read(head) }
            looksAlive(url, conn.contentType, if (n > 0) String(head, 0, n, Charsets.ISO_8859_1) else "")
        } finally { conn.disconnect() }
    }.getOrDefault(false)

    // ---------- My channels: the ones you marked, from any playlist ----------

    fun favourites(c: Context): List<Entry> = runCatching { JSONArray(prefs(c).getString("fav", "[]")) }.getOrNull().objects().mapNotNull { j ->
        Entry(j.text("name") ?: return@mapNotNull null, j.text("url") ?: return@mapNotNull null, j.text("logo"), "")
    }

    fun isFavourite(c: Context, url: String) = favourites(c).any { it.url == url }

    /** Marks the channel, or takes the mark off. True when it is now marked. */
    fun toggleFavourite(c: Context, e: Entry): Boolean {
        val now = favourites(c)
        val had = now.any { it.url == e.url }
        val next = if (had) now.filter { it.url != e.url } else now + e
        prefs(c).edit().putString("fav", JSONArray(next.map { JSONObject().put("name", it.name).put("url", it.url).put("logo", it.logo) }).toString()).apply()
        return !had
    }

    /** What the Live page shows of playlists and marks, as one value: it draws again only when this changes. */
    fun stamp(c: Context): String = prefs(c).getString("all", "") + "\n" + prefs(c).getString("fav", "")
}

private fun clean(s: String?) = s.orEmpty().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
internal fun lineOf(e: Playlists.Entry) = listOf(e.name, e.url, e.logo, e.group).joinToString("\t", transform = ::clean)
internal fun entryOf(line: String): Playlists.Entry? = line.split('\t').takeIf { it.size == 4 && it[0].isNotBlank() && it[1].isNotBlank() }
    ?.let { Playlists.Entry(it[0], it[1], it[2].ifBlank { null }, it[3]) }

private val M3U_ATTR = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

/**
 * The channels of an M3U playlist, in its order, [limit] at most. A channel needs a name and an http(s) address.
 * Left out: a channel that tells the player to pose as another program or to send a referrer (#EXTVLCOPT, or
 * "|User-Agent=" after the address), and one that needs a licence key (#KODIPROP): CAS plays as itself. From an
 * [open] list, a channel served from a bare number address is left out too: in those lists such an address is a copy
 * of a channel re-sent by an unknown server, not the channel's own, and it is the kind that fails most. A channel in
 * the DASH form (.mpd) is left out of every list: CAS's player reads HLS and plain streams, not DASH.
 */
internal fun parseM3u(lines: Sequence<String>, limit: Int = Playlists.MOST, open: Boolean = false): List<Playlists.Entry> {
    val out = ArrayList<Playlists.Entry>()
    var name: String? = null
    var logo: String? = null
    var group = ""
    var skip = false
    for (raw in lines) {
        val line = raw.trim().removePrefix("\uFEFF")
        when {
            line.isEmpty() -> Unit
            line.startsWith("#EXTINF", true) -> {
                val attrs = M3U_ATTR.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
                name = line.replace(M3U_ATTR, "").substringAfter(',', "").trim().ifEmpty { attrs["tvg-name"].orEmpty() }.ifEmpty { null }
                logo = attrs["tvg-logo"]?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                group = attrs["group-title"].orEmpty().substringBefore(';').trim()
                skip = false
            }
            line.startsWith("#EXTGRP:", true) -> group = line.substringAfter(':').trim()
            line.startsWith("#EXTVLCOPT", true) -> if (line.contains("http-user-agent", true) || line.contains("http-referrer", true)) skip = true
            line.startsWith("#KODIPROP", true) -> skip = true
            line.startsWith("#") -> Unit
            else -> {
                val n = name
                if (n != null && !skip && '|' !in line && (line.startsWith("https://") || line.startsWith("http://")) && !(open && bareAddress(line)) && !line.substringBefore('?').endsWith(".mpd", true))
                    out += Playlists.Entry(channelName(n), line, logo, group.ifEmpty { "Other" }.let { if (it.equals("Undefined", true)) "Other" else it })
                name = null; logo = null; group = ""; skip = false
                if (out.size >= limit) break
            }
        }
    }
    return out
}

private val BARE = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

/** Whether the address names its server by number alone (http://203.0.113.7:8080/…), not by a site's name. */
internal fun bareAddress(url: String): Boolean = BARE.matches(url.substringAfter("://").substringBefore('/').substringBefore(':'))

/**
 * The open lists CAS offers by name, so no address has to be typed: the two public projects on GitHub that collect
 * channels (iptv-org, by country and by kind; Free-TV, free-to-air only). CAS did not make them and loads none of them
 * until you pick one.
 */
internal val OPEN_LISTS = listOf(
    "UK" to "https://iptv-org.github.io/iptv/countries/uk.m3u",
    "Ireland" to "https://iptv-org.github.io/iptv/countries/ie.m3u",
    "USA" to "https://iptv-org.github.io/iptv/countries/us.m3u",
    "News" to "https://iptv-org.github.io/iptv/categories/news.m3u",
    "Sport" to "https://iptv-org.github.io/iptv/categories/sports.m3u",
    "Kids" to "https://iptv-org.github.io/iptv/categories/kids.m3u",
    "Free-to-air, UK" to "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists/playlist_uk.m3u8",
    "Free-to-air, world" to "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8",
)

/** The open list for a TV in [country] (its two-letter code), or null where there is none of its own. */
internal fun openListFor(country: String): Pair<String, String>? = when (country.uppercase()) {
    "GB" -> "UK"; "IE" -> "Ireland"; "US" -> "USA"; else -> null
}?.let { name -> OPEN_LISTS.firstOrNull { it.first == name } }

private val NAME_TAIL = Regex("\\s*(\\(\\d{3,4}[pi]\\)|\\[[^\\]]*\\])\\s*$")

/** A channel's name without what a list hangs on its end: the picture's size ("(720p)") and the list's own notes ("[Geo-blocked]"). */
internal fun channelName(raw: String): String {
    var name = raw.trim()
    while (true) { val cut = NAME_TAIL.replace(name, ""); if (cut == name || cut.isBlank()) return name; name = cut }
}

/** A count of channels in words: "1 channel", "1,406 channels". */
internal fun channelCount(n: Int): String = if (n == 1) "1 channel" else "%,d channels".format(java.util.Locale.UK, n)

/** Whether a check is one of the connection, not of the channels: nine in ten did not answer. Such a check is thrown away. */
internal fun checkFailed(failed: Int, total: Int): Boolean = total >= 10 && failed * 10 >= total * 9

/** Whether a check made at [atMs] is a day old at [nowMs] (or the clock went back). */
internal fun checkDue(atMs: Long, nowMs: Long): Boolean = nowMs - atMs >= Playlists.CHECK_MS || nowMs < atMs

/**
 * Whether a good answer's first bytes are a channel's: a playlist of a stream begins "#EXTM3U"; anything else must
 * not be a web page (a server's "not found" page often comes with a good status) and must not be empty.
 */
internal fun looksAlive(url: String, type: String?, head: String): Boolean {
    val start = head.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    val list = url.substringBefore('?').endsWith(".m3u8", true) || type.orEmpty().contains("mpegurl", true)
    return when {
        start.isEmpty() -> false
        list -> start.startsWith("#EXTM3U")
        else -> !start.startsWith("<!DOCTYPE", true) && !start.startsWith("<html", true)
    }
}

/**
 * The next line of a playlist, or null at its end. Not [java.io.BufferedReader.readLine]: an address typed by mistake
 * for a channel itself (a stream of pictures, with no line ends and no end) would be read into memory for ever. A line
 * longer than [Playlists.LINE_MOST], or a playlist still arriving after [untilMs], stops the reading with an error.
 */
internal fun boundedLine(r: java.io.Reader, untilMs: Long, now: () -> Long = System::currentTimeMillis): String? {
    if (now() > untilMs) throw IOException("the playlist took too long")
    val line = StringBuilder()
    while (true) {
        val ch = r.read()
        if (ch < 0) return if (line.isEmpty()) null else line.toString()
        if (ch == '\n'.code) return line.toString()
        if (line.length >= Playlists.LINE_MOST) throw IOException("not a playlist")
        line.append(ch.toChar())
    }
}

/** A typed address made whole ("example.com/list.m3u" gets https://), or null when it is not a web address. */
internal fun playlistAddress(typed: String): String? {
    val t = typed.trim()
    val whole = if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    return whole.takeIf { Regex("^https?://[^\\s/:?#]+\\.[^\\s/?#]+\\S*$", RegexOption.IGNORE_CASE).matches(it) }
}

/** A name for a playlist from its address: the site it comes from. Never the whole address: it can hold a password. */
internal fun playlistName(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore(':').removePrefix("www.").ifEmpty { "Playlist" }

/** The groups of a playlist in the order they first appear, each with how many channels it has. */
internal fun playlistGroups(entries: List<Playlists.Entry>): List<Pair<String, Int>> =
    LinkedHashMap<String, Int>().apply { entries.forEach { merge(it.group, 1, Int::plus) } }.map { it.key to it.value }

internal const val PLAY_WINDOW = 400
internal const val PLAY_CHARS = 120_000 // names and addresses handed over in one go; Android refuses a hand-over near a megabyte

/** How many channels go to the player at once: [PLAY_WINDOW], or fewer when their addresses are long (a provider's carry a token each). */
internal fun windowFor(lengths: List<Int>): Int {
    val average = if (lengths.isEmpty()) 0 else lengths.sum() / lengths.size
    return if (average <= 0) PLAY_WINDOW else (PLAY_CHARS / average).coerceIn(20, PLAY_WINDOW)
}

/** The part of [size] channels handed to the player around [index]: a window of [most], so Up and Down have somewhere to go and the hand-over stays small. */
internal fun playWindow(index: Int, size: Int, most: Int = PLAY_WINDOW): IntRange {
    if (size <= most) return 0 until size
    val start = (index - most / 2).coerceIn(0, size - most)
    return start until start + most
}
