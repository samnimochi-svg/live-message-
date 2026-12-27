package com.example.ui

import androidx.compose.ui.res.stringResource
import com.example.R
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.LiveStroke
import com.example.model.LiveTiming

private val Cyan = Color(0xFF00F0FF)
private val Magenta = Color(0xFFFF2A85)

/**
 * 編集用のタイムライン。
 *  ・バーをなぞる / タップすると、現在位置（白い縦線）が動く。キャンバスはその時刻の状態になる
 *  ・色の帯は、それぞれの線が「いつからいつまで」あるか（同じ時間に重なる線は段が分かれる）
 *  ・現在位置を途中に戻してからキャンバスに描くと、元の線はそのまま残り、別の線が重なる
 *  ・▶ は描かずに再生（動画と線を流して、タイミングを確かめる）
 *
 * 線ごとの「ずっと残る / 消える」の切り替え：
 *  ・色の帯をタップ、または 帯の下の ‹ › ボタンで線を選ぶ（選んだ帯は白い枠になる）
 *  ・すぐ下の「ずっと残る」「消える」ボタンで切り替える
 *  ・「消える」線の帯は、白い点線の枠＋右に伸びるうすい尾（消えるまでの時間）で表す
 *  ・「消える」に切り替えた直後は、消えていく様子が見えるよう、現在位置が自動でその線の消え際へ移る
 *
 * ‹ › と切り替えボタンの行は、線がまだ無いときも常に表示される（押せない状態で出る）。
 */
@Composable
fun EditTimelineBar(
    strokes: List<LiveStroke>,
    editTimeMs: Long,
    maxMs: Long,
    isPlaying: Boolean,
    isDrawing: Boolean,
    hasVideo: Boolean,
    onSeek: (Long) -> Unit,
    onScrubStart: () -> Unit,
    onTogglePlay: () -> Unit,
    onStep: (Long) -> Unit,
    onGoStart: () -> Unit,
    onGoEnd: () -> Unit,
    onEditVideoRange: () -> Unit,
    modifier: Modifier = Modifier,
    onSetStrokeFadeOut: (strokeId: String, fadeOut: Boolean) -> Unit = { _, _ -> }
) {
    val max = maxMs.coerceAtLeast(1L)

    // 選んでいる線（取り消し等で無くなったら選択なし）
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selectedStroke = strokes.firstOrNull { it.id == selectedId }

    // 線ごとの [開始, 終了] と、重ならないように割り当てた段（最大3段）
    val lanes = remember(strokes) { assignLanes(strokes) }
    val selectedLane = lanes.firstOrNull { it.stroke.id == selectedStroke?.id }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF181624))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.timeline_label, fmt(editTimeMs), fmt(max)),
                color = if (isDrawing) Magenta else Cyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("timeline_label")
            )
            if (hasVideo) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF28253B))
                        .clickable(enabled = !isDrawing) { onEditVideoRange() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("btn_edit_video_range"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCut,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = " " + stringResource(R.string.video_range),
                        color = Color.White,
                        fontSize = 11.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        TimelineTrack(
            lanes = lanes,
            editTimeMs = editTimeMs,
            maxMs = max,
            isDrawing = isDrawing,
            selectedId = selectedStroke?.id,
            onSelectStroke = { selectedId = it },
            onSeek = onSeek,
            onScrubStart = onScrubStart
        )

        Spacer(modifier = Modifier.height(4.dp))

        // 線を選ぶ / 「残る・消える」を切り替える行（線が無くても常に表示）
        StrokeSelectRow(
            stroke = selectedStroke,
            hasStrokes = lanes.isNotEmpty(),
            enabled = !isDrawing,
            onSetFadeOut = { fade ->
                selectedStroke?.let { s ->
                    onSetStrokeFadeOut(s.id, fade)
                    if (fade) {
                        // 消えていく様子が見えるよう、その線の消え際へ現在位置を移す
                        val end = selectedLane?.endMs ?: 0L
                        onScrubStart()
                        onSeek(end + LiveTiming.FADE_HOLD_MS + LiveTiming.FADE_MS / 2)
                    }
                }
            },
            onClose = { selectedId = null },
            onStep = { dir ->
                // 描いた順（開始時刻順）に、前 / 次の線へ選択を移す
                val ordered = lanes.sortedBy { it.startMs }.map { it.stroke.id }
                if (ordered.isNotEmpty()) {
                    val cur = ordered.indexOf(selectedStroke?.id)
                    selectedId = when {
                        cur < 0 -> if (dir > 0) ordered.first() else ordered.last()
                        else -> ordered[(cur + dir + ordered.size) % ordered.size]
                    }
                }
            }
        )

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoundIcon(
                enabled = !isDrawing,
                onClick = onGoStart,
                tag = "btn_timeline_start"
            ) {
                Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.cd_to_start), tint = Color.White, modifier = Modifier.size(18.dp))
            }
            StepChip(label = "−0.1", enabled = !isDrawing, tag = "btn_timeline_minus") { onStep(-100L) }
            RoundIcon(
                enabled = !isDrawing,
                onClick = onTogglePlay,
                tag = "btn_timeline_play",
                big = true,
                highlight = isPlaying
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) stringResource(R.string.cd_pause) else stringResource(R.string.cd_play_from_here),
                    tint = Cyan,
                    modifier = Modifier.size(22.dp)
                )
            }
            StepChip(label = "+0.1", enabled = !isDrawing, tag = "btn_timeline_plus") { onStep(100L) }
            RoundIcon(
                enabled = !isDrawing,
                onClick = onGoEnd,
                tag = "btn_timeline_end"
            ) {
                Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.cd_to_end), tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

private class Lane(val stroke: LiveStroke, val startMs: Long, val endMs: Long, val lane: Int)

private const val MAX_LANES = 3

/** 帯を入れる部分の高さ（以前の 46dp から、タップしやすいよう大きくした） */
private val TRACK_HEIGHT = 54.dp

/** 時間が重なる線は別の段に置く（最大3段。それ以上は段を使い回す） */
private fun assignLanes(strokes: List<LiveStroke>): List<Lane> {
    val laneEnds = LongArray(MAX_LANES) { Long.MIN_VALUE }
    val out = ArrayList<Lane>(strokes.size)
    val ordered = strokes
        .filter { it.points.isNotEmpty() }
        .sortedBy { it.points.first().timestampMs }
    for (s in ordered) {
        val st = s.points.first().timestampMs
        val en = s.points.last().timestampMs
        var lane = -1
        for (i in 0 until MAX_LANES) {
            if (laneEnds[i] <= st) { lane = i; break }
        }
        if (lane < 0) {
            lane = laneEnds.indices.minByOrNull { laneEnds[it] } ?: 0
        }
        laneEnds[lane] = maxOf(en, st + 1L)
        out.add(Lane(s, st, en, lane))
    }
    return out
}

/** 帯のあたり判定：タップ位置に一番近い線の id（なければ null） */
private fun hitLane(
    lanes: List<Lane>,
    p: Offset,
    w: Float,
    h: Float,
    maxMs: Long,
    top: Float,
    gap: Float,
    minBarW: Float,
    slopX: Float
): String? {
    val pxPerMs = w / maxMs
    val laneH = (h - top * 2 - gap * (MAX_LANES - 1)) / MAX_LANES
    var best: String? = null
    var bestScore = Float.MAX_VALUE
    for (l in lanes) {
        val x0 = l.startMs * pxPerMs
        val x1 = maxOf(l.endMs * pxPerMs, x0 + minBarW)
        if (p.x < x0 - slopX || p.x > x1 + slopX) continue
        val cy = top + l.lane * (laneH + gap) + laneH / 2f
        val dy = kotlin.math.abs(p.y - cy)
        if (dy > (laneH + gap) * 1.2f) continue
        // 縦の近さを優先し、同じくらいなら後から描いた（上に重なる）線を選ぶ
        if (dy <= bestScore) {
            best = l.stroke.id
            bestScore = dy
        }
    }
    return best
}

@Composable
private fun TimelineTrack(
    lanes: List<Lane>,
    editTimeMs: Long,
    maxMs: Long,
    isDrawing: Boolean,
    selectedId: String?,
    onSelectStroke: (String?) -> Unit,
    onSeek: (Long) -> Unit,
    onScrubStart: () -> Unit
) {
    val seek by rememberUpdatedState(onSeek)
    val scrubStart by rememberUpdatedState(onScrubStart)
    val select by rememberUpdatedState(onSelectStroke)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(TRACK_HEIGHT)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0F0E17))
            .testTag("timeline_track")
            .pointerInput(maxMs, isDrawing, lanes) {
                if (isDrawing) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    fun toMs(x: Float): Long = ((x / w).coerceIn(0f, 1f) * maxMs).toLong()

                    val hit = hitLane(
                        lanes, down.position, w, h, maxMs,
                        top = 4.dp.toPx(), gap = 2.dp.toPx(),
                        minBarW = 8.dp.toPx(), slopX = 12.dp.toPx()
                    )

                    if (hit == null) {
                        // 帯のない場所：位置を動かす（選択は外す）
                        select(null)
                        scrubStart()
                        seek(toMs(down.position.x))
                        down.consume()
                        drag(down.id) { change ->
                            seek(toMs(change.position.x))
                            change.consume()
                        }
                    } else {
                        // 帯の上：指をほとんど動かさずに離したら「線を選ぶ」。
                        // 動かしたら、位置を動かす（動かし始めた時点から scrub）。
                        val slop = viewConfiguration.touchSlop
                        var scrubbing = false
                        down.consume()
                        drag(down.id) { change ->
                            if (!scrubbing) {
                                val dist = (change.position - down.position).getDistance()
                                if (dist > slop) {
                                    scrubbing = true
                                    scrubStart()
                                }
                            }
                            if (scrubbing) seek(toMs(change.position.x))
                            change.consume()
                        }
                        if (!scrubbing) select(hit)
                    }
                }
            }
    ) {
        val w = size.width
        val h = size.height
        val pxPerMs = w / maxMs

        // 1秒ごとの目盛り（5秒ごとは長め）
        var sec = 1
        while (sec * 1000L < maxMs) {
            val x = sec * 1000L * pxPerMs
            val long = sec % 5 == 0
            drawLine(
                color = Color.White.copy(alpha = if (long) 0.28f else 0.14f),
                start = Offset(x, if (long) 0f else h - 8.dp.toPx()),
                end = Offset(x, h),
                strokeWidth = 1.dp.toPx()
            )
            sec++
        }

        // 線ごとの帯
        val top = 4.dp.toPx()
        val laneGap = 2.dp.toPx()
        val laneH = (h - top * 2 - laneGap * (MAX_LANES - 1)) / MAX_LANES
        val minBarW = 8.dp.toPx()
        for (l in lanes) {
            val x0 = l.startMs * pxPerMs
            val x1 = (l.endMs * pxPerMs).coerceAtLeast(x0 + minBarW)
            val y = top + l.lane * (laneH + laneGap)
            val base = l.stroke.gradientColors.firstOrNull() ?: l.stroke.color
            val baseColor = Color(base)

            // 「消える」線：帯の右に、消えるまでの時間をうすい尾で表す（だんだん透明）
            if (l.stroke.fadeOut) {
                val tailEnd = ((l.endMs + LiveTiming.FADE_HOLD_MS + LiveTiming.FADE_MS) * pxPerMs)
                    .coerceAtMost(w)
                if (tailEnd > x1) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(baseColor.copy(alpha = 0.55f), baseColor.copy(alpha = 0f)),
                            startX = x1,
                            endX = tailEnd
                        ),
                        topLeft = Offset(x1 - laneH / 2f, y),
                        size = Size(tailEnd - x1 + laneH / 2f, laneH),
                        cornerRadius = CornerRadius(laneH / 2f, laneH / 2f)
                    )
                }
            }

            drawRoundRect(
                color = baseColor.copy(alpha = 0.92f),
                topLeft = Offset(x0, y),
                size = Size(x1 - x0, laneH),
                cornerRadius = CornerRadius(laneH / 2f, laneH / 2f)
            )

            // 「消える」線は、帯のまわりに白い点線（残る線との見分け）
            if (l.stroke.fadeOut) {
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.85f),
                    topLeft = Offset(x0, y),
                    size = Size(x1 - x0, laneH),
                    cornerRadius = CornerRadius(laneH / 2f, laneH / 2f),
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f
                        )
                    )
                )
            }

            // 選んでいる線は太い白い枠
            if (l.stroke.id == selectedId) {
                val pad = 2.dp.toPx()
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(x0 - pad, y - pad),
                    size = Size(x1 - x0 + pad * 2, laneH + pad * 2),
                    cornerRadius = CornerRadius(laneH / 2f + pad, laneH / 2f + pad),
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }
        }

        // 現在位置（再生ヘッド）
        val px = (editTimeMs.coerceIn(0L, maxMs) * pxPerMs).coerceIn(0f, w)
        drawLine(
            color = if (isDrawing) Magenta else Color.White,
            start = Offset(px, 0f),
            end = Offset(px, h),
            strokeWidth = 2.dp.toPx()
        )
        drawCircle(
            color = if (isDrawing) Magenta else Cyan,
            radius = 5.dp.toPx(),
            center = Offset(px, 5.dp.toPx())
        )
    }
}

/**
 * タイムラインの下の 2 段（高さ固定。線が無いときも出る）。
 *  1 段目：いま何を選んでいるか / 使い方のヒント
 *  2 段目：[●] [‹] [›] [ずっと残る] [消える] [×]
 */
@Composable
private fun StrokeSelectRow(
    stroke: LiveStroke?,
    hasStrokes: Boolean,
    enabled: Boolean,
    onSetFadeOut: (Boolean) -> Unit,
    onClose: () -> Unit,
    onStep: (Int) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 選んでいる線の色
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(
                        if (stroke != null) Color(stroke.gradientColors.firstOrNull() ?: stroke.color)
                        else Color(0xFF28253B)
                    )
            )
            Spacer(modifier = Modifier.width(8.dp))
            StepArrow("‹", enabled && hasStrokes, "btn_stroke_prev") { onStep(-1) }
            Spacer(modifier = Modifier.width(6.dp))
            StepArrow("›", enabled && hasStrokes, "btn_stroke_next") { onStep(1) }
            Spacer(modifier = Modifier.width(8.dp))
            FadeChoice(
                label = stringResource(R.string.fade_keep),
                selected = stroke != null && !stroke.fadeOut,
                enabled = enabled && stroke != null,
                tag = "btn_stroke_keep",
                modifier = Modifier.weight(1f)
            ) { onSetFadeOut(false) }
            Spacer(modifier = Modifier.width(6.dp))
            FadeChoice(
                label = stringResource(R.string.fade_vanish),
                selected = stroke != null && stroke.fadeOut,
                enabled = enabled && stroke != null,
                tag = "btn_stroke_fade",
                showIcon = true,
                modifier = Modifier.weight(1f)
            ) { onSetFadeOut(true) }
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .alpha(if (stroke != null) 1f else 0.35f)
                    .clickable(enabled = stroke != null, onClick = onClose)
                    .testTag("btn_stroke_deselect"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.cd_deselect),
                    tint = Color.LightGray,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun StepArrow(label: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(if (enabled) Color(0xFF28253B) else Color(0xFF1A1826))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (enabled) Color.White else Color.Gray,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun RowScope.FadeChoice(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    showIcon: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                when {
                    selected -> Cyan
                    enabled -> Color(0xFF28253B)
                    else -> Color(0xFF1A1826)
                }
            )
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showIcon) {
            Icon(
                imageVector = Icons.Default.HourglassBottom,
                contentDescription = null,
                tint = if (selected) Color.Black else if (enabled) Color.LightGray else Color.Gray,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
        }
        Text(
            text = label,
            color = if (selected) Color.Black else if (enabled) Color.LightGray else Color.Gray,
            fontSize = 11.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
private fun RoundIcon(
    enabled: Boolean,
    onClick: () -> Unit,
    tag: String,
    big: Boolean = false,
    highlight: Boolean = false,
    content: @Composable () -> Unit
) {
    val s = if (big) 40.dp else 32.dp
    Box(
        modifier = Modifier
            .size(s)
            .clip(CircleShape)
            .background(
                when {
                    highlight -> Cyan.copy(alpha = 0.25f)
                    enabled -> Color(0xFF28253B)
                    else -> Color(0xFF1A1826)
                }
            )
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun StepChip(label: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .width(48.dp)
            .height(30.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) Color(0xFF28253B) else Color(0xFF1A1826))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (enabled) Color.White else Color.Gray,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun fmt(ms: Long): String = String.format("%.1f", ms.coerceAtLeast(0L) / 1000f)