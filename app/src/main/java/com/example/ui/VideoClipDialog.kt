package com.example.ui

import androidx.compose.ui.res.stringResource
import com.example.R
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.LiveTiming
import com.example.model.PendingVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Cyan = Color(0xFF00F0FF)

/**
 * 動画を取り込んだ直後に出す画面。
 *   ① 使う長さ（秒）を決める   ② 動画のどの部分を使うか（範囲）を決める   → 「この範囲で編集を始める」
 * 上のプレビューは、選んだ範囲だけをくり返し再生する。
 */
@Composable
fun VideoClipDialog(
    pending: PendingVideo,
    onConfirm: (startMs: Long, lengthMs: Long) -> Unit,
    onCancel: () -> Unit
) {
    val duration = pending.durationMs.coerceAtLeast(500L)
    val maxLen = minOf(duration, LiveTiming.MAX_RECORD_MS).coerceAtLeast(500L)
    val minLen = pending.minLengthMs.coerceIn(500L, maxLen)

    var lengthMs by remember(pending) { mutableStateOf(pending.initialLengthMs.coerceIn(minLen, maxLen)) }
    var startMs by remember(pending) {
        mutableStateOf(pending.initialStartMs.coerceIn(0L, (duration - lengthMs).coerceAtLeast(0L)))
    }

    fun setLength(newLen: Long) {
        val len = newLen.coerceIn(minLen, maxLen)
        lengthMs = len
        startMs = startMs.coerceIn(0L, (duration - len).coerceAtLeast(0L))
    }

    fun setStart(newStart: Long) {
        startMs = ((newStart / 100L) * 100L).coerceIn(0L, (duration - lengthMs).coerceAtLeast(0L))
    }

    // プレビュー：選んだ範囲をくり返し再生
    var previewMs by remember(pending) { mutableStateOf(0L) }
    LaunchedEffect(pending, startMs, lengthMs) {
        previewMs = 0L
        var last = androidx.compose.runtime.withFrameMillis { it }
        while (true) {
            val now = androidx.compose.runtime.withFrameMillis { it }
            previewMs += (now - last)
            last = now
            if (previewMs >= lengthMs) previewMs = 0L
        }
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0F0E17)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = if (pending.isReedit) stringResource(R.string.clip_reselect) else stringResource(R.string.clip_select),
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.clip_original_length, fmt1(duration)),
                            color = Color.Gray,
                            fontSize = 11.sp
                        )
                    }
                    IconButton(onClick = onCancel, modifier = Modifier.testTag("btn_clip_close")) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close), tint = Color.White)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 選んだ範囲のプレビュー
                val ratio = pending.size?.let { (w, h) -> (w.toFloat() / h).coerceIn(0.25f, 4f) } ?: (16f / 9f)
                Box(
                    modifier = Modifier
                        .heightIn(max = 260.dp)
                        .aspectRatio(ratio)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black)
                        .testTag("clip_preview_box")
                ) {
                    SyncedVideoBackground(
                        uriString = pending.uriString,
                        clipStartMs = startMs,
                        clipLengthMs = lengthMs,
                        positionMs = previewMs,
                        playing = true,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // ① 使う長さ
                SectionCard(title = stringResource(R.string.clip_section_length), value = stringResource(R.string.value_seconds, fmt1(lengthMs))) {
                    if (maxLen > minLen) {
                        Slider(
                            value = lengthMs / 1000f,
                            onValueChange = { setLength((it * 10f).roundToInt() * 100L) },
                            valueRange = (minLen / 1000f)..(maxLen / 1000f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("slider_clip_length"),
                            colors = SliderDefaults.colors(
                                thumbColor = Cyan,
                                activeTrackColor = Cyan,
                                inactiveTrackColor = Color.White.copy(alpha = 0.15f)
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (sec in LiveTiming.RECORD_LIMIT_PRESETS_SEC) {
                            val ms = sec * 1000L
                            if (ms < minLen || ms > maxLen) continue
                            FilterChip(
                                selected = lengthMs == ms,
                                onClick = { setLength(ms) },
                                label = { Text(text = stringResource(R.string.chip_seconds, sec), fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Cyan,
                                    selectedLabelColor = Color.Black,
                                    containerColor = Color(0xFF232035),
                                    labelColor = Color.LightGray
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.height(32.dp)
                            )
                        }
                        if (maxLen < LiveTiming.MAX_RECORD_MS && maxLen >= minLen) {
                            FilterChip(
                                selected = lengthMs == maxLen,
                                onClick = { setLength(maxLen) },
                                label = { Text(text = stringResource(R.string.chip_all, fmt1(maxLen)), fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Cyan,
                                    selectedLabelColor = Color.Black,
                                    containerColor = Color(0xFF232035),
                                    labelColor = Color.LightGray
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.height(32.dp)
                            )
                        }
                    }
                    if (minLen > 500L) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.clip_min_note, fmt1(minLen)),
                            color = Color.Gray,
                            fontSize = 10.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // ② 範囲
                SectionCard(
                    title = stringResource(R.string.clip_section_range),
                    value = stringResource(R.string.range_value, fmt1(startMs), fmt1(startMs + lengthMs))
                ) {
                    RangeStrip(
                        uriString = pending.uriString,
                        durationMs = duration,
                        startMs = startMs,
                        lengthMs = lengthMs,
                        onStartChange = { setStart(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        NudgeChip(stringResource(R.string.nudge_minus)) { setStart(startMs - 1000L) }
                        NudgeChip("−0.1") { setStart(startMs - 100L) }
                        NudgeChip("+0.1") { setStart(startMs + 100L) }
                        NudgeChip(stringResource(R.string.nudge_plus)) { setStart(startMs + 1000L) }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = { onConfirm(startMs, lengthMs) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("btn_clip_confirm"),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF2A85)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = if (pending.isReedit) stringResource(R.string.clip_apply) else stringResource(R.string.clip_start_editing),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = Color.White
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .testTag("btn_clip_cancel"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(text = stringResource(R.string.cancel), fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, value: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF181624))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(text = value, color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun NudgeChip(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .width(64.dp)
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF28253B))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = Color.White, fontSize = 12.sp)
    }
}

/**
 * 動画全体を縮小コマで並べた帯。選んだ範囲の枠をドラッグして動かす。
 * 枠の外をタップすると、そこが枠の中心になる。
 */
@Composable
private fun RangeStrip(
    uriString: String,
    durationMs: Long,
    startMs: Long,
    lengthMs: Long,
    onStartChange: (Long) -> Unit
) {
    val context = LocalContext.current
    val thumbs = remember(uriString) { mutableStateListOf<ImageBitmap>() }

    LaunchedEffect(uriString) {
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(uriString))
                for (i in 0 until THUMB_COUNT) {
                    val t = ((i + 0.5f) / THUMB_COUNT * durationMs).toLong()
                    val frame = retriever.getFrameAtTime(
                        t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: continue
                    val h = 120
                    val w = (frame.width * h / frame.height.toFloat()).toInt().coerceAtLeast(1)
                    val scaled = android.graphics.Bitmap.createScaledBitmap(frame, w, h, true)
                    if (scaled !== frame) frame.recycle()
                    thumbs.add(scaled.asImageBitmap())
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                try { retriever.release() } catch (_: Exception) { }
            }
        }
    }

    // ドラッグ中に値が変わっても、つかんでいるジェスチャーが途切れないよう、最新値は State 経由で読む
    val change by rememberUpdatedState(onStartChange)
    val curStart by rememberUpdatedState(startMs)
    val curLength by rememberUpdatedState(lengthMs)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0F0E17))
            .testTag("clip_range_strip")
            .pointerInput(durationMs) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val winLeft = curStart.toFloat() / durationMs * w
                    val winW = curLength.toFloat() / durationMs * w
                    // 枠の中をつかんだらそのまま、枠の外なら枠の中心をそこに移す
                    val grab = if (down.position.x in winLeft..(winLeft + winW)) {
                        down.position.x - winLeft
                    } else {
                        winW / 2f
                    }
                    fun toStart(x: Float): Long = (((x - grab) / w) * durationMs).toLong()
                    change(toStart(down.position.x))
                    down.consume()
                    drag(down.id) { c ->
                        change(toStart(c.position.x))
                        c.consume()
                    }
                }
            }
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            for (i in 0 until THUMB_COUNT) {
                val img = thumbs.getOrNull(i)
                if (img != null) {
                    Image(
                        bitmap = img,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                    )
                } else {
                    Box(modifier = Modifier.weight(1f).fillMaxSize())
                }
            }
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val left = startMs.toFloat() / durationMs * w
            val winW = (lengthMs.toFloat() / durationMs * w).coerceAtLeast(6.dp.toPx())
            val dim = Color.Black.copy(alpha = 0.62f)
            // 枠の外を暗くする
            drawRect(dim, topLeft = Offset(0f, 0f), size = Size(left.coerceAtLeast(0f), h))
            val right = (left + winW).coerceAtMost(w)
            drawRect(dim, topLeft = Offset(right, 0f), size = Size((w - right).coerceAtLeast(0f), h))
            // 枠
            drawRoundRect(
                color = Cyan,
                topLeft = Offset(left, 1.dp.toPx()),
                size = Size(winW, h - 2.dp.toPx()),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                style = Stroke(width = 3.dp.toPx())
            )
        }
    }
}

private const val THUMB_COUNT = 10

private fun fmt1(ms: Long): String = String.format("%.1f", ms.coerceAtLeast(0L) / 1000f)