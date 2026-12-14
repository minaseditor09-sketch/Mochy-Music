// IslandLyrics.kt

package com.mochyy.mochymusic.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.media3.common.Player
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.car.CarLyricLines
import com.mochyy.mochymusic.car.CarLyricsSource
import com.mochyy.mochymusic.constants.IslandLyricsKey
import com.mochyy.mochymusic.constants.IslandLyricsLeadKey
import com.mochyy.mochymusic.lyrics.LyricsEntry
import com.mochyy.mochymusic.lyrics.LyricsUtils
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.ui.utils.resize
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.hyperIslandProtocol
import com.mochyy.mochymusic.utils.requestPromotedOngoing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.BreakIterator
import kotlin.math.abs

// the line being sung as an android 16 live update, a status bar chip on most phones; on hyperos 3+ it's a super island focus notification
// with balanced text-only lyrics tinted from the album cover, while keeping the rounded cover art on tap-to-expand
@RequiresApi(36)
class IslandLyrics(
    private val context: Context,
    private val source: CarLyricsSource,
    private val playing: StateFlow<MediaMetadata?>,
    private val player: () -> Player,
    private val scope: CoroutineScope,
    private val screenOn: StateFlow<Boolean>,
) {
    // which song and line the island says right now, so a tick that lands on the same line doesn't post it again
    private class Shown(val mediaId: String, val line: String?)

    private val manager = context.getSystemService(NotificationManager::class.java)
    private var job: Job? = null
    private var shown: Shown? = null
    private var channelMade = false
    // the playing song's cover and extracted bright accent color for hyperos's super island
    private var art: Icon? = null
    private var artColor: String? = null
    private var lastPostAt = 0L
    @Volatile
    private var leadMs = DefaultHyperLeadMs.toLong()
    // the lyric line the last sungLine looked at and the one last posted, so a new line skips the wait between pieces
    private var lineIndex = -1
    private var postedLineIndex = -1
    private val hyperIsland by lazy { hyperIslandProtocol(context) >= 3 }
    // set when this phone's skin broke building the live update, so it stops trying instead of failing every line
    private var broken = false

    private val openApp by lazy {
        PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    }

    @Volatile
    var isActive: Boolean = false
        private set

    // call on the main thread, the player is read there
    fun start() {
        if (job != null) return
        job = scope.launch {
            launch { context.dataStore.data.map { it[IslandLyricsLeadKey] ?: DefaultHyperLeadMs }.distinctUntilChanged().collect { leadMs = it.toLong() } }
            val wanted = context.dataStore.data.map { it[IslandLyricsKey] ?: false }.distinctUntilChanged()
            // nobody sees the island with the screen off, so the lines rest until it's on again
            combine(wanted, screenOn) { on, screen -> on && screen }
                .distinctUntilChanged()
                .collectLatest { on ->
                    isActive = on
                    if (on) follow() else hide()
                }
        }
    }

    fun stop() {
        isActive = false
        job?.cancel()
        job = null
        hide()
    }

    private suspend fun follow() {
        try {
            playing.distinctUntilChangedBy { it?.id }.collectLatest { song ->
                if (song == null) hide() else sing(song)
            }
        } finally {
            hide()
        }
    }

    private suspend fun sing(song: MediaMetadata) {
        // the island swaps to the new song's title at once instead of leaving the old line up while these lyrics load
        art = null
        artColor = null
        if (shown != null) post(song, null)
        if (hyperIsland) {
            val loaded = loadArt(song)
            art = loaded?.first
            artColor = loaded?.second
            // the cover & accent color land after the title went up, so redraw the island right away
            shown?.takeIf { it.mediaId == song.id }?.let { post(song, it.line, force = true) }
        }
        val lyrics = source.load(song)?.takeIf { it.synced }
        // with live updates turned off for mochy the post would land as a plain notification in the shade, changing every line
        // on hyperos the super island draws it from miui.focus.param, so android's live update switch doesn't gate it there
        if (lyrics == null || broken || (!hyperIsland && !manager.canPostPromotedNotifications())) {
            hide()
            return
        }
        while (true) {
            val current = player()
            // playWhenReady stays on while the next song buffers, so the island doesn't drop out and back in at every song change
            val playingNow = current.playWhenReady && current.playbackState != Player.STATE_IDLE && current.playbackState != Player.STATE_ENDED
            val waitMs = when {
                // the next song is a moment from reaching this loop, so the island keeps what it says until then
                current.currentMediaItem?.mediaId != song.id -> PlayingTickMs
                !playingNow -> {
                    hide()
                    PausedTickMs
                }
                else -> {
                    // hyperos takes a moment to redraw the island, so it's sent a little ahead to land on the word instead of after it
                    val pos = current.currentPosition + if (hyperIsland) leadMs else 0L
                    post(song, sungLine(lyrics, pos))
                    // the wait only knows when the next line starts, so with pieces paging inside a line it wakes often enough to catch them
                    lyrics.nextChangeInMs(pos, current.playbackParameters.speed, minMs = PlayingTickMs, maxMs = if (hyperIsland) HyperPieceTickMs else 1_500L)
                }
            }
            delay(waitMs)
        }
    }

    // before the first line and in long instrumental stretches there's no line, and the island shows the song's title instead
    private fun sungLine(lyrics: CarLyricLines, positionMs: Long): String? {
        val index = lyrics.lineAt(positionMs)
        lineIndex = index
        val line = lyrics.lines.getOrNull(index)?.text?.replace('\n', ' ')?.trim()
            ?.takeIf { it.isNotEmpty() && !lyrics.isBreak(index, positionMs) } ?: return null
        if (!hyperIsland) return line
        // hyperos's island can't scroll text, so a long line is paged through in island-wide pieces spread over the time it's sung
        val entry = lyrics.lines[index]
        val lineEnd = LyricsUtils.lineEndMs(lyrics.lines, index)
        // a fast line can't fit a piece per HyperMinGapMs, and the island won't redraw quicker; rather than skipping pieces it gets fewer, wider ones
        val fits = ((lineEnd - entry.time) / HyperMinGapMs).toInt().coerceAtLeast(1)
        // without cover art inside the lyrics pill, both sides of the island hold text with extra horizontal room
        val width = maxOf(HyperPieceChars, (displayWidth(line) + fits - 1) / fits).coerceAtMost(HyperPieceMaxChars)
        val pieces = islandPieces(line, width)
        if (pieces.size == 1) return line
        val position = positionMs + lyrics.offsetMs
        // each piece comes up when its first word is sung: by the word timing when the line has it, else by how far into the text it sits
        var offset = 0
        var showing = pieces.first()
        for (piece in pieces) {
            val at = line.indexOf(piece, offset).takeIf { it >= 0 } ?: offset
            if (pieceStartMs(entry, line, lineEnd, at) > position) break
            showing = piece
            offset = at + piece.length
        }
        return showing
    }

    // when the character at [charOffset] of [line] is sung; words are found in the line by their text rather than counted, since cjk
    // lyrics time each character with no spaces between them
    private fun pieceStartMs(entry: LyricsEntry, line: String, endMs: Long, charOffset: Int): Long {
        if (charOffset == 0) return entry.time
        entry.words?.takeIf { it.isNotEmpty() }?.let { words ->
            var cursor = 0
            for (word in words) {
                val text = word.text.trim()
                if (text.isEmpty()) continue
                val at = line.indexOf(text, cursor).takeIf { it >= 0 } ?: cursor
                cursor = at + text.length
                if (cursor > charOffset) return (word.startTime * 1000).toLong()
            }
        }
        return entry.time + (endMs - entry.time) * charOffset / line.length.coerceAtLeast(1)
    }

    // the island shows the short text, the shade shows the line over the song and its artists
    private fun post(song: MediaMetadata, line: String?, force: Boolean = false) {
        if (broken) return
        val last = shown
        if (!force && last != null && last.mediaId == song.id && last.line == line) return
        // hyperos re-inflates the island on every focus update and chokes if they come too fast, so pieces of one line wait their turn;
        // a new line goes out at once so the island never lags the singing; a skip leaves shown alone, so the next tick retries
        val sameLine = lineIndex == postedLineIndex
        if (hyperIsland && !force && sameLine && android.os.SystemClock.elapsedRealtime() - lastPostAt < HyperMinGapMs) return
        lastPostAt = android.os.SystemClock.elapsedRealtime()
        postedLineIndex = lineIndex
        shown = Shown(song.id, line)
        makeChannel()
        val artists = song.artists.joinToString { it.name }
        val title = line ?: song.title
        val text = when {
            line == null -> artists
            artists.isBlank() -> song.title
            else -> context.getString(R.string.island_lyrics_song, song.title, artists)
        }
        // a skin missing part of the live update api would otherwise take the whole music service down with it
        val notification = runCatching { build(title, text) }.getOrElse {
            broken = true
            hide()
            return
        }
        // without the notification permission android throws on some phones instead of dropping it quietly
        runCatching { manager.notify(NotificationId, notification) }
    }

    private fun build(title: String, text: String): Notification =
        Notification.Builder(context, if (hyperIsland) HyperChannelId else ChannelId)
            .apply { if (hyperIsland) addExtras(focusExtras(title, text)) }
            .setSmallIcon(R.drawable.mochy_notification)
            .setContentTitle(title)
            .setContentText(text)
            // on hyperos a promoted live update beats the focus template and draws the plain island, so only other phones promote
            .apply { if (!hyperIsland) setShortCriticalText(title).requestPromotedOngoing(true) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openApp)
            .build()

    // round the cover bitmap for smooth corners on the expanded card, and extract a readable dominant accent color for island lyrics
    private suspend fun loadArt(song: MediaMetadata): Pair<Icon, String?>? {
        val url = song.thumbnailUrl ?: return null
        val request = ImageRequest.Builder(context).data(url.resize(ArtPx, ArtPx)).allowHardware(false).build()
        return runCatching {
            val bitmap = context.imageLoader.execute(request).image?.toBitmap() ?: return@runCatching null
            val rounded = Icon.createWithBitmap(roundCoverBitmap(bitmap, ArtPx, ArtCornerFraction))
            val accent = extractIslandAccentHex(bitmap)
            rounded to accent
        }.getOrNull()
    }

    // xiaomi's super island template: omit cover art from bigIslandArea.imageTextInfoLeft so lyrics get maximum room across both sides
    // of the camera cutout, nudge short halves inward toward the center of each wing, and tint text with the cover's dominant accent
    private fun focusExtras(line: String, songText: String): Bundle {
        val pic = JSONObject().put("type", 1).put("pic", PicArt)
        val (rawLeft, rawRight) = splitIslandLine(line)
        val (leftText, rightText) = padIslandHalves(rawLeft, rawRight)
        val accentHex = artColor

        fun makeTextInfo(text: String): JSONObject = JSONObject()
            .put("title", text)
            .apply {
                if (accentHex != null) {
                    put("showHighlightColor", true)
                    put("useHighLight", true)
                }
            }

        val leftArea = if (leftText.isNotEmpty()) {
            JSONObject()
                .put("type", 1)
                .put("textInfo", makeTextInfo(leftText))
        } else {
            // single very short word: keep left area valid with cover icon fallback
            JSONObject()
                .put("type", 1)
                .put("picInfo", pic)
        }

        val rightArea = JSONObject()
            .put("type", 2)
            .put("textInfo", makeTextInfo(rightText))

        val island = JSONObject()
            .put("islandProperty", 1)
            .apply { if (accentHex != null) put("highlightColor", accentHex) }
            .put("bigIslandArea", JSONObject()
                .put("imageTextInfoLeft", leftArea)
                .put("imageTextInfoRight", rightArea))
            .put("smallIslandArea", JSONObject().put("picInfo", pic))
        val param = JSONObject()
            .put("protocol", 1)
            .put("enableFloat", false)
            .put("updatable", true)
            // with only updatable the island was drawn once and froze; HyperNotification pairs it with isShowNotification for one that keeps updating
            .put("isShowNotification", true)
            // mochy cancels the island on pause, song change and screen off; without reopen hyperos refuses the same id ever again
            .put("reopen", "reopen")
            // hyperos drops an update whose sequence isn't above the highest it has seen for this id, and it remembers that across
            // app restarts, so a counter starting at 1 again gets every line filtered out as old; the clock only goes up
            .put("sequence", System.currentTimeMillis())
            .put("ticker", line)
            .put("tickerPic", PicArt)
            .put("aodTitle", line)
            .put("aodPic", PicArt)
            // the chat card keeps the rounded cover next to the line and the song under it when tapping the island
            .put("chatInfo", JSONObject().put("picProfile", PicArt).put("title", line).put("content", songText).put("appIconPkg", context.packageName))
            .put("param_island", island)
        val pics = Bundle().apply {
            putParcelable(PicArt, art ?: Icon.createWithResource(context, R.mipmap.ic_launcher))
        }
        return Bundle().apply {
            putString("miui.focus.param", JSONObject().put("param_v2", param).toString())
            putBundle("miui.focus.pics", pics)
        }
    }

    private fun hide() {
        if (shown == null) return
        shown = null
        manager.cancel(NotificationId)
    }

    // low importance keeps it from buzzing on every line, and hyperos still lifts a low channel's live update onto the island
    private fun makeChannel() {
        if (channelMade) return
        channelMade = true
        // hyperos ignores focus payloads on a low channel and a channel's importance can't be raised later, hence its own silent high one
        val channel = if (hyperIsland) {
            NotificationChannel(HyperChannelId, context.getString(R.string.island_lyrics_channel), NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null); enableVibration(false); setShowBadge(false) }
        } else {
            NotificationChannel(ChannelId, context.getString(R.string.island_lyrics_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        }
        manager.createNotificationChannel(channel)
    }

    private companion object {
        const val ChannelId = "island_lyrics"
        const val HyperChannelId = "island_lyrics_hyperos"
        const val HyperMinGapMs = 600L
        // widths in latin letters, a cjk character counts two; wider now that both sides of the island are text-only
        const val HyperPieceChars = 22
        const val HyperPieceMaxChars = 28
        const val DefaultHyperLeadMs = 700
        const val HyperPieceTickMs = 200L
        const val NotificationId = 890
        const val PlayingTickMs = 90L
        const val PausedTickMs = 500L
        const val PicArt = "miui.focus.pic_art"
        const val ArtPx = 256
        const val ArtCornerFraction = 0.22f
    }
}

// center-crop to a square and draw with anti-aliased rounded corners so expanded HyperIsland cards match HyperOS icon geometry
private fun roundCoverBitmap(src: Bitmap, sizePx: Int, cornerFraction: Float): Bitmap {
    val target = sizePx.coerceAtLeast(1)
    val out = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    val scale = maxOf(target.toFloat() / src.width.coerceAtLeast(1), target.toFloat() / src.height.coerceAtLeast(1))
    val dx = (target - src.width * scale) * 0.5f
    val dy = (target - src.height * scale) * 0.5f
    shader.setLocalMatrix(Matrix().apply {
        setScale(scale, scale)
        postTranslate(dx, dy)
    })
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        this.shader = shader
    }
    val radius = target * cornerFraction
    canvas.drawRoundRect(RectF(0f, 0f, target.toFloat(), target.toFloat()), radius, radius, paint)
    return out
}

// extracts a bright, readable dominant accent color (#RRGGBB) from the album cover for dark Super Island text; returns null for monochrome covers
private fun extractIslandAccentHex(src: Bitmap): String? {
    val sample = Bitmap.createScaledBitmap(src, 24, 24, true)
    val hsv = FloatArray(3)
    var bestWeight = 0f
    var sumR = 0f
    var sumG = 0f
    var sumB = 0f
    var totalWeight = 0f

    for (y in 0 until sample.height) {
        for (x in 0 until sample.width) {
            val px = sample.getPixel(x, y)
            if (Color.alpha(px) < 128) continue
            Color.colorToHSV(px, hsv)
            val sat = hsv[1]
            val bri = hsv[2]
            // skip near-black, near-white, and dull gray pixels
            if (sat < 0.18f || bri < 0.18f) continue
            val weight = sat * sat * (0.4f + 0.6f * bri)
            sumR += Color.red(px) * weight
            sumG += Color.green(px) * weight
            sumB += Color.blue(px) * weight
            totalWeight += weight
            if (weight > bestWeight) bestWeight = weight
        }
    }
    if (sample !== src) sample.recycle()
    if (totalWeight <= 0.01f) return null

    val avgColor = Color.rgb(
        (sumR / totalWeight).toInt().coerceIn(0, 255),
        (sumG / totalWeight).toInt().coerceIn(0, 255),
        (sumB / totalWeight).toInt().coerceIn(0, 255),
    )
    Color.colorToHSV(avgColor, hsv)
    // lift brightness and keep saturation tasteful so text is crisp and legible on the pure-black island
    hsv[1] = hsv[1].coerceIn(0.32f, 0.72f)
    hsv[2] = hsv[2].coerceAtLeast(0.92f)
    val lifted = Color.HSVToColor(hsv)
    return String.format("#%06X", lifted and 0xFFFFFF)
}

// nudges short left/right halves inward using en-spaces (\u2002, not stripped by Android trim) so short words sit centered in their wing
private fun padIslandHalves(left: String, right: String): Pair<String, String> {
    if (left.isEmpty() || right.isEmpty()) return left to right
    val targetWidth = 10
    val enSpace = '\u2002'
    val padLeft = ((targetWidth - displayWidth(left)) / 2).coerceIn(0, 4)
    val padRight = ((targetWidth - displayWidth(right)) / 2).coerceIn(0, 4)
    val paddedLeft = if (padLeft > 0) enSpace.toString().repeat(padLeft) + left else left
    val paddedRight = if (padRight > 0) right + enSpace.toString().repeat(padRight) else right
    return paddedLeft to paddedRight
}

// removes artificial spaces between CJK characters (common in word-timed Japanese/Chinese lyrics) so both sides split symmetrically
private fun normalizeCjkSpaces(text: String): String {
    if (!text.contains(' ')) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == ' ' && out.isNotEmpty() && i + 1 < text.length) {
            val prevCp = Character.codePointBefore(out, out.length)
            val nextCp = Character.codePointAt(text, i + 1)
            if (isWide(prevCp) && isWide(nextCp)) {
                i++
                continue
            }
        }
        out.append(ch)
        i++
    }
    return out.toString()
}

// splits a lyric line into balanced (left, right) halves for HyperOS bigIslandArea, optimizing BOTH character width and word count
// so 4-word lines split 2-2 and CJK lyrics split evenly around the camera cutout with matching font sizes
internal fun splitIslandLine(line: String): Pair<String, String> {
    val trimmed = normalizeCjkSpaces(line.trim())
    if (trimmed.isEmpty()) return "" to ""
    val total = displayWidth(trimmed)
    // very short single-word lines stay clean on the right
    if (total <= 6 && !trimmed.contains(' ')) return "" to trimmed

    // 1. Prefer splitting cleanly between words, balancing both visual width and word count
    val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.size >= 2) {
        var bestSplit = words.size / 2
        var bestScore = Float.MAX_VALUE
        for (k in 1 until words.size) {
            val left = words.subList(0, k).joinToString(" ")
            val right = words.subList(k, words.size).joinToString(" ")
            val widthDiff = abs(displayWidth(left) - displayWidth(right)).toFloat()
            val wordDiff = abs(k - (words.size - k)).toFloat()
            val score = widthDiff + wordDiff * 2.5f
            if (score < bestScore) {
                bestScore = score
                bestSplit = k
            }
        }
        val left = words.subList(0, bestSplit).joinToString(" ")
        val right = words.subList(bestSplit, words.size).joinToString(" ")
        return left to right
    }

    // 2. CJK / spaceless text: split at a valid line-break boundary as close to 50/50 width as possible
    val targetLeft = (total * 0.50f).coerceAtLeast(1f)
    val runs = breakRuns(trimmed, BreakIterator.getLineInstance())
    if (runs.size >= 2) {
        var acc = 0
        var bestSplit = 1
        var bestDiff = Float.MAX_VALUE
        for (i in 0 until runs.size - 1) {
            acc += displayWidth(runs[i])
            val diff = abs(acc - targetLeft)
            if (diff < bestDiff) {
                bestDiff = diff
                bestSplit = i + 1
            }
        }
        val left = runs.subList(0, bestSplit).joinToString("").trim()
        val right = runs.subList(bestSplit, runs.size).joinToString("").trim()
        if (left.isNotEmpty() && right.isNotEmpty()) return left to right
    }

    return "" to trimmed
}

// a line cut into island-wide pieces at most [max] wide, as even as the fewest pieces allow, so a line doesn't end on one stray word
// that flashes past. width counts a cjk character as two, the way the island draws it, and pieces break where the language allows a
// line break (spaces, between cjk characters, thai words), so chinese, japanese and korean lines page too
internal fun islandPieces(line: String, max: Int): List<String> {
    if (displayWidth(line) <= max) return listOf(line)
    val fewest = packPieces(line, max).size
    val total = displayWidth(line)
    // the narrowest width that still needs no more pieces than packing to the full width does, but never so narrow that a phrase
    // which fits whole (a word, or chinese between its spaces) gets cut up
    val widestPhrase = line.split(' ').map { displayWidth(it) }.filter { it <= max }.maxOrNull() ?: 0
    val even = (maxOf((total + fewest - 1) / fewest, widestPhrase) until max).firstNotNullOfOrNull { width ->
        packPieces(line, width).takeIf { it.size <= fewest }
    } ?: packPieces(line, max)
    // a lone word (or character) left at the end rides along with the piece before it, the island has a little room past [max];
    // only at the end, a lone phrase mid-line (chinese between its spaces) is a piece of its own
    val last = even.last()
    val before = even.getOrNull(even.lastIndex - 1)
    val pieces = if (before != null && last.size == 1 && displayWidth((before + last).joinToString("").trim()) <= max + LoneWordSlack) {
        even.dropLast(2) + listOf(before + last)
    } else {
        even
    }
    return pieces.map { it.joinToString("").trim() }
}

private const val LoneWordSlack = 4

// the line as runs of text, each keeping the spaces after it: whatever sits between spaces stays together (a word, or a chinese phrase),
// a run too wide for a piece breaks where the language allows (between cjk characters, thai words), and anything still too wide is cut
// between characters (whole graphemes, so marks stay on their letter)
private fun packPieces(line: String, max: Int): List<List<String>> {
    val pieces = mutableListOf<List<String>>()
    var current = mutableListOf<String>()
    var width = 0
    fun add(run: String) {
        val runWidth = displayWidth(run.trimEnd())
        if (current.isNotEmpty() && width + runWidth > max) {
            pieces += current
            current = mutableListOf()
            width = 0
        }
        current += run
        width += displayWidth(run)
    }
    for (phrase in Regex("\\S+\\s*").findAll(line).map { it.value }) {
        if (displayWidth(phrase.trimEnd()) <= max) {
            add(phrase)
            continue
        }
        for (run in breakRuns(phrase, BreakIterator.getLineInstance())) {
            if (displayWidth(run.trimEnd()) > max) breakRuns(run, BreakIterator.getCharacterInstance()).forEach(::add) else add(run)
        }
    }
    if (current.isNotEmpty()) pieces += current
    return pieces
}

private fun breakRuns(text: String, breaks: BreakIterator): List<String> {
    breaks.setText(text)
    val runs = mutableListOf<String>()
    var start = breaks.first()
    var end = breaks.next()
    while (end != BreakIterator.DONE) {
        runs += text.substring(start, end)
        start = end
        end = breaks.next()
    }
    return runs
}

// how wide text draws in latin-letter widths: cjk and fullwidth characters take two, combining marks none
internal fun displayWidth(text: CharSequence): Int {
    var width = 0
    var i = 0
    while (i < text.length) {
        val point = Character.codePointAt(text, i)
        width += when {
            Character.getType(point) == Character.NON_SPACING_MARK.toInt() || Character.getType(point) == Character.ENCLOSING_MARK.toInt() -> 0
            isWide(point) -> 2
            else -> 1
        }
        i += Character.charCount(point)
    }
    return width
}

private fun isWide(point: Int): Boolean = when (Character.UnicodeScript.of(point)) {
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
    else -> Character.UnicodeBlock.of(point).let {
        it == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION || (it == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS && point < 0xFF61)
    }
}
