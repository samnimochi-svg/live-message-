package com.example.ui

import androidx.compose.ui.res.stringResource
import com.example.R
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.drawing.StrokeRenderer
import com.example.gif.GifGenerator
import com.example.gif.GifQuality
import com.example.model.BackgroundOption
import com.example.video.ExportFormat
import androidx.compose.foundation.clickable
import com.example.model.CanvasAspectRatio
import com.example.model.LiveStroke
import com.example.model.recordedDurationMs
import com.example.model.visibleUpTo
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LivePreviewDialog(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    strokes: List<LiveStroke>,
    background: BackgroundOption,
    aspectRatio: CanvasAspectRatio,
    playbackProgress: Float,
    playbackTotalMs: Long,
    isPlaying: Boolean,
    playbackSpeed: Float,
    loopPlayback: Boolean,
    canvasRatio: Float? = null,
    onTogglePlayPause: () -> Unit,
    onRestart: () -> Unit,
    onSetSpeed: (Float) -> Unit,
    onToggleLoop: () -> Unit,
    onSeek: (Float) -> Unit,
    isExporting: Boolean,
    exportProgress: Float,
    lastExportedFile: File?,
    isSavedToGallery: Boolean,
    exportFormat: ExportFormat,
    onSetExportFormat: (ExportFormat) -> Unit,
    gifQuality: GifQuality = GifQuality.BALANCED,
    onSetGifQuality: (GifQuality) -> Unit = {},
    onExportAndShare: () -> Unit,
    onSaveToGallery: () -> Unit
) {
    if (!isOpen) return

    val context = LocalContext.current

    // 再生時刻：録画した実時間どおり（再生速度は ViewModel 側で反映済み）。
    // 画面に出す時間は、上部の録画時間と同じ「描いていた時間」(recordedMs)。
    // totalMs はそのあとの余韻（粒が消えるまで）を含むので、スライダーの長さだけに使う。
    val recordedMs = strokes.recordedDurationMs()
    val totalMs = playbackTotalMs.coerceAtLeast(1L)
    val currentAnimTime = (playbackProgress * totalMs).toLong()
    val currentCutoffTime = minOf(currentAnimTime, recordedMs)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0F0E17)),
            color = Color(0xFF0F0E17)
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                // 幅 600dp 以上（Fold を開いた画面・タブレット）なら、左にキャンバス / 右に操作パネル
                val expanded = maxWidth >= 600.dp
                val panelWidth = (maxWidth * 0.36f).coerceIn(320.dp, 400.dp)

                val header: @Composable () -> Unit = {
                // Top Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF00F0FF))
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.preview_title),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("btn_close_preview")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.cd_close),
                            tint = Color.White
                        )
                    }
                }

                }

                val canvasContent: @Composable (Modifier) -> Unit = { boxModifier ->
                Box(
                    modifier = boxModifier
                        .aspectRatio(canvasRatio ?: aspectRatio.ratio)
                        .shadow(20.dp, RoundedCornerShape(20.dp))
                        .clip(RoundedCornerShape(20.dp))
                        .testTag("preview_playback_box"),
                    contentAlignment = Alignment.Center
                ) {
                    // Background
                    when (background) {
                        is BackgroundOption.Solid -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(background.colorInt))
                            )
                        }
                        is BackgroundOption.Gradient -> {
                            val brush = Brush.linearGradient(
                                colors = background.colorsInt.map { Color(it) }
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(brush)
                            )
                        }
                        is BackgroundOption.PresetDrawable -> {
                            Image(
                                painter = painterResource(id = background.resId),
                                contentDescription = stringResource(background.nameRes),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        is BackgroundOption.UserPhoto -> {
                            AsyncImage(
                                model = Uri.parse(background.uriString),
                                contentDescription = "User Photo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        is BackgroundOption.UserVideo -> {
                            // 選んだ範囲を、再生位置にぴったり合わせて表示（書き出しと同じ映像になる）
                            SyncedVideoBackground(
                                uriString = background.uriString,
                                clipStartMs = background.clipStartMs,
                                clipLengthMs = background.effectiveClipLengthMs,
                                positionMs = currentAnimTime,
                                playing = isPlaying,
                                modifier = Modifier.fillMaxSize(),
                                speed = playbackSpeed
                            )
                        }
                    }

                    // Stroke Replay Layer
                    androidx.compose.foundation.Canvas(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val cw = size.width
                        val ch = size.height
                        drawIntoCanvas { composeCanvas ->
                            val nativeCanvas = composeCanvas.nativeCanvas
                            val items = ArrayList<StrokeRenderer.StrokeItem>(strokes.size)
                            for (stroke in strokes) {
                                val visiblePoints = stroke.points.visibleUpTo(currentCutoffTime)
                                if (visiblePoints.isNotEmpty()) {
                                    items.add(
                                        StrokeRenderer.StrokeItem(
                                            stroke,
                                            visiblePoints,
                                            if (stroke.fadeOut) StrokeRenderer.fadeAlphaFor(stroke, currentAnimTime) else 1f,
                                            !stroke.fadeOut   // 「残る」線の花火は、消えたら打ち上げ直す
                                        )
                                    )
                                }
                            }
                            // 3D・ネオンの線が交わるところは、ひとつながりにして描く
                            StrokeRenderer.drawStrokes(nativeCanvas, items, currentAnimTime, cw, ch, false)
                        }
                    }
                }

                }

                val controls: @Composable ColumnScope.(Float) -> Unit = { w ->
                // Seek bar + time
                Slider(
                    value = playbackProgress.coerceIn(0f, 1f),
                    onValueChange = { onSeek(it) },
                    modifier = Modifier
                        .fillMaxWidth(w)
                        .testTag("slider_seek"),
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF00F0FF),
                        activeTrackColor = Color(0xFF00F0FF),
                        inactiveTrackColor = Color.White.copy(alpha = 0.15f)
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(w),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatTime(minOf(currentAnimTime, if (background is BackgroundOption.UserVideo) totalMs else recordedMs)),
                        color = Color.LightGray,
                        fontSize = 11.sp
                    )
                    Text(
                        text = formatTime(if (background is BackgroundOption.UserVideo) totalMs else recordedMs),
                        color = Color.LightGray,
                        fontSize = 11.sp
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Playback Controls Row
                Row(
                    modifier = Modifier.fillMaxWidth(w),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF28253B))
                            .testTag("btn_toggle_play")
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) stringResource(R.string.cd_pause) else stringResource(R.string.cd_play),
                            tint = Color(0xFF00F0FF)
                        )
                    }

                    IconButton(
                        onClick = onRestart,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF28253B))
                            .testTag("btn_restart_playback")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Replay,
                            contentDescription = stringResource(R.string.cd_replay),
                            tint = Color.White
                        )
                    }

                    IconButton(
                        onClick = onToggleLoop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (loopPlayback) Color(0xFF00F0FF).copy(alpha = 0.25f) else Color(0xFF28253B))
                            .testTag("btn_toggle_loop")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Repeat,
                            contentDescription = if (loopPlayback) stringResource(R.string.cd_loop_on) else stringResource(R.string.cd_loop_off),
                            tint = if (loopPlayback) Color(0xFF00F0FF) else Color.Gray
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Speed Chips（1.0x = 描いたときと同じ速さ）
                FlowRow(
                    modifier = Modifier.fillMaxWidth(w),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.playback_speed),
                        color = Color.Gray,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 9.dp, end = 2.dp)
                    )
                    listOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f).forEach { speed ->
                        val isSelected = playbackSpeed == speed
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSetSpeed(speed) },
                            label = {
                                Text(
                                    text = "${speed}x",
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF00F0FF),
                                selectedLabelColor = Color.Black,
                                containerColor = Color(0xFF232035),
                                labelColor = Color.LightGray
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.height(32.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Exporting Spinner if in progress
                AnimatedVisibility(
                    visible = isExporting,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(bottom = 12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = Color(0xFF00F0FF),
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 3.dp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.generating, exportFormat.label, (exportProgress * 100).toInt()),
                            color = Color(0xFF93C5FD),
                            fontSize = 12.sp
                        )
                    }
                }

                // 書き出し形式（GIF / MP4）
                Row(
                    modifier = Modifier
                        .fillMaxWidth(w)
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF201E30))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (f in ExportFormat.values()) {
                        val selected = f == exportFormat
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) Color(0xFF00F0FF) else Color.Transparent)
                                .clickable(enabled = !isExporting) { onSetExportFormat(f) }
                                .testTag("format_" + f.extension),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (f == ExportFormat.GIF) stringResource(R.string.format_gif) else stringResource(R.string.format_mp4),
                                color = if (selected) Color(0xFF0D0C15) else Color.White,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                // GIF 画質プリセット（軽量 / バランス / 高画質）
                AnimatedVisibility(
                    visible = exportFormat == ExportFormat.GIF,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth(w)
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.gif_quality_label),
                            color = Color.Gray,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 15.dp, end = 2.dp)
                        )
                        GifQuality.values().forEach { quality ->
                            val isSelected = gifQuality == quality
                            val labelRes = when (quality) {
                                GifQuality.LITE -> R.string.gif_quality_lite
                                GifQuality.BALANCED -> R.string.gif_quality_balanced
                                GifQuality.HIGH -> R.string.gif_quality_high
                            }
                            FilterChip(
                                selected = isSelected,
                                enabled = !isExporting,
                                onClick = { onSetGifQuality(quality) },
                                label = {
                                    Text(
                                        text = stringResource(labelRes),
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFF00F0FF),
                                    selectedLabelColor = Color(0xFF0D0C15),
                                    containerColor = Color(0xFF232035),
                                    labelColor = Color.LightGray
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("gif_quality_${quality.name.lowercase()}")
                            )
                        }
                    }
                }

                // Action Buttons: Share & Save to Gallery
                Column(
                    modifier = Modifier.fillMaxWidth(w),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onExportAndShare,
                        enabled = !isExporting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("btn_share_gif"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFFF2A85)
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            tint = Color.White
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.share_as, exportFormat.label),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = Color.White
                        )
                    }

                    OutlinedButton(
                        onClick = onSaveToGallery,
                        enabled = !isExporting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("btn_save_gallery"),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(
                            imageVector = if (isSavedToGallery) Icons.Default.CheckCircle else Icons.Default.Download,
                            contentDescription = null,
                            tint = if (isSavedToGallery) Color(0xFF00FF66) else Color.White
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isSavedToGallery) stringResource(R.string.saved_to_gallery_done) else if (exportFormat == ExportFormat.MP4) stringResource(R.string.save_to_gallery_video) else stringResource(R.string.save_to_gallery_photo),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = if (isSavedToGallery) Color(0xFF00FF66) else Color.White
                        )
                    }
                }
                }

                if (expanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        // 左：できるだけ大きく
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.Center
                        ) {
                            canvasContent(Modifier)
                        }

                        // 右：操作パネル（はみ出すときはスクロール）
                        Column(
                            modifier = Modifier
                                .width(panelWidth)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            header()
                            Spacer(modifier = Modifier.height(16.dp))
                            this.controls(1f)
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        header()
                        Spacer(modifier = Modifier.height(16.dp))
                        canvasContent(Modifier.fillMaxWidth(0.92f))
                        Spacer(modifier = Modifier.height(14.dp))
                        this.controls(0.92f)
                    }
                }
            }
        }
    }
}

@Composable
private fun formatTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 100L) / 10f
    return stringResource(R.string.time_seconds, totalSec)
}

fun shareGifFile(context: Context, file: File) {
    try {
        val uri = GifGenerator.getShareableUri(context, file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = if (file.extension.equals("mp4", ignoreCase = true)) "video/mp4" else "image/gif"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, context.getString(R.string.share_chooser_title))
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    } catch (e: Exception) {
        e.printStackTrace()
    }
}