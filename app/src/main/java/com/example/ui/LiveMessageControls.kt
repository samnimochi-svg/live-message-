package com.example.ui

import androidx.compose.ui.res.stringResource
import com.example.R
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Stars
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.BubbleChart
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.Gradient
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.path
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.example.model.CanvasAspectRatio
import com.example.model.GradientPreset
import com.example.model.LiveTiming
import com.example.model.PenType

/** ペンの太さスライダーの範囲（幅380pxキャンバス基準）。小さくするほど細いペンになる */
const val STROKE_WIDTH_MIN = 3f
const val STROKE_WIDTH_MAX = 16f

@Composable
fun TopActionBar(
    canUndo: Boolean,
    canRedo: Boolean,
    canClear: Boolean,
    recordingProgress: Float,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClear: () -> Unit,
    onOpenPreview: () -> Unit,
    onToggleEdgePanel: () -> Unit,
    modifier: Modifier = Modifier,
    fadeOut: Boolean = false,
    onToggleFadeOut: () -> Unit = {},
    straightLine: Boolean = false,           // 定規（まっすぐな線）
    onToggleStraightLine: () -> Unit = {},
    snap: Boolean = true,                    // 磁石（45度刻みで吸い付く）。定規がオンのときだけ表示
    onToggleSnap: () -> Unit = {},
    maxMs: Long = LiveTiming.DEFAULT_VIDEO_CLIP_MS,  // 録画の上限（動画背景なら選択範囲、それ以外は自動停止の秒数）
    recordedMs: Long = 0L,                   // すでに描かれている線の末尾（これより短くはできない）
    isVideoBackground: Boolean = false,      // 動画背景のときは切り取り画面を開き直す
    onSelectRecordLimitMs: (Long) -> Unit = {},
    onEditVideoRange: () -> Unit = {},
    stacked: Boolean = false,                // true = 大画面の右パネル用：アイコン行 + 幅いっぱいの「完成」ボタンを縦に並べる
    aspectRatio: CanvasAspectRatio = CanvasAspectRatio.SQUARE_1_1,   // キャンバスの比率（1段目のボタンから選ぶ）
    onSelectAspectRatio: (CanvasAspectRatio) -> Unit = {},
    mediaSize: Pair<Int, Int>? = null        // 写真・動画の背景のとき：その幅×高さ（比率は選べない）
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        // 1段目：キャンバスの比率ボタン + 録画時間（自動停止の秒数を選択）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            AspectRatioButton(
                selectedRatio = aspectRatio,
                onSelectRatio = onSelectAspectRatio,
                mediaSize = mediaSize
            )
            RecordLimitButton(
                recordingProgress = recordingProgress,
                maxMs = maxMs,
                recordedMs = recordedMs,
                isVideoBackground = isVideoBackground,
                onSelectLimitMs = onSelectRecordLimitMs,
                onEditVideoRange = onEditVideoRange
            )
        }

        val progressColor by animateColorAsState(
            targetValue = when {
                recordingProgress > 0.85f -> Color(0xFFFF2A85)
                recordingProgress > 0.6f -> Color(0xFFFFD600)
                else -> Color(0xFF00F0FF)
            },
            label = "progress_color"
        )

        LinearProgressIndicator(
            progress = { recordingProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = progressColor,
            trackColor = Color.White.copy(alpha = 0.12f)
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Action Buttons
        //   IconButton は最小タップ領域(48dp)を勝手に確保して隣と重なるので、
        //   Box + clickable で「見た目の大きさ＝場所の大きさ」にそろえる（36dp、間隔は下の Row で確保）
        @Composable
        fun roundIconButton(
            onClick: () -> Unit,
            enabled: Boolean,
            background: Color,
            tag: String,
            icon: androidx.compose.ui.graphics.vector.ImageVector,
            description: String,
            tint: Color
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(background)
                    .clickable(enabled = enabled, onClick = onClick)
                    .testTag(tag),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = description,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        val iconButtons: @Composable () -> Unit = {
            roundIconButton(
                onClick = onUndo, enabled = canUndo,
                background = if (canUndo) Color(0xFF28253B) else Color(0xFF1A1826),
                tag = "btn_undo", icon = Icons.AutoMirrored.Filled.Undo, description = stringResource(R.string.undo),
                tint = if (canUndo) Color.White else Color.Gray
            )
            roundIconButton(
                onClick = onRedo, enabled = canRedo,
                background = if (canRedo) Color(0xFF28253B) else Color(0xFF1A1826),
                tag = "btn_redo", icon = Icons.AutoMirrored.Filled.Redo, description = stringResource(R.string.redo),
                tint = if (canRedo) Color.White else Color.Gray
            )
            roundIconButton(
                onClick = onClear, enabled = canClear,
                background = if (canClear) Color(0xFF28253B) else Color(0xFF1A1826),
                tag = "btn_clear", icon = Icons.Default.DeleteSweep, description = stringResource(R.string.clear_all),
                tint = if (canClear) Color(0xFFF87171) else Color.Gray
            )
            // 時間が経つと線がゆっくり消える（オン/オフ）
            roundIconButton(
                onClick = onToggleFadeOut, enabled = true,
                background = if (fadeOut) Color(0xFF00F0FF).copy(alpha = 0.25f) else Color(0xFF28253B),
                tag = "btn_fade_out", icon = Icons.Default.HourglassBottom,
                description = if (fadeOut) stringResource(R.string.next_line_fades) else stringResource(R.string.next_line_stays),
                tint = if (fadeOut) Color(0xFF00F0FF) else Color.LightGray
            )
            // 定規：オンのあいだはまっすぐな線が引ける
            roundIconButton(
                onClick = onToggleStraightLine, enabled = true,
                background = if (straightLine) Color(0xFF00F0FF).copy(alpha = 0.25f) else Color(0xFF28253B),
                tag = "btn_straight_line", icon = Icons.Default.Straighten,
                description = if (straightLine) stringResource(R.string.ruler_on) else stringResource(R.string.ruler_off),
                tint = if (straightLine) Color(0xFF00F0FF) else Color.LightGray
            )
            // 磁石：定規がオンのときだけ表示。45度刻みの角度に近づくと吸い付く
            if (straightLine) {
                roundIconButton(
                    onClick = onToggleSnap, enabled = true,
                    background = if (snap) Color(0xFF00F0FF).copy(alpha = 0.25f) else Color(0xFF28253B),
                    tag = "btn_snap", icon = MagnetIcon,
                    description = if (snap) stringResource(R.string.magnet_on) else stringResource(R.string.magnet_off),
                    tint = if (snap) Color(0xFF00F0FF) else Color.LightGray
                )
            }
        }

        // Preview / Done Button
        val previewButton: @Composable (Modifier) -> Unit = { btnModifier ->
            Button(
                onClick = onOpenPreview,
                enabled = canClear, // active when there's at least one stroke
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    disabledContainerColor = Color(0xFF232035)
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                shape = RoundedCornerShape(20.dp),
                modifier = btnModifier
                    .height(if (stacked) 44.dp else 38.dp)
                    .background(
                        brush = if (canClear) {
                            Brush.horizontalGradient(
                                listOf(Color(0xFF00F0FF), Color(0xFFFF2A85))
                            )
                        } else {
                            Brush.horizontalGradient(
                                listOf(Color(0xFF232035), Color(0xFF232035))
                            )
                        },
                        shape = RoundedCornerShape(20.dp)
                    )
                    .testTag("btn_preview_done")
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = if (canClear) Color.White else Color.Gray,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.done_preview),
                    color = if (canClear) Color.White else Color.Gray,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // ボタンが増えたので、横に並べきれない狭い画面（折りたたみの外画面など）では
        // 「完成 / プレビュー」を下の段に移す（アイコンが重ならないように）
        val iconCount = if (straightLine) 6 else 5
        val iconsWidth = (iconCount * 36 + (iconCount - 1) * 8).dp
        androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val sideBySide = !stacked && maxWidth >= iconsWidth + 12.dp + 150.dp
        if (!sideBySide) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) { iconButtons() }
                Spacer(modifier = Modifier.height(10.dp))
                previewButton(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Undo, Redo, Clear, Fade, 定規, 磁石
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) { iconButtons() }
                // 狭い画面（折りたたみの外画面など）でもアイコンと重ならないよう、残りの幅の中に収める
                previewButton(Modifier.weight(1f, fill = false).padding(start = 12.dp))
            }
        }
        }
    }
}

/** 磁石アイコン（馬蹄形。先端に切れ目）。Material のアイコンに無いのでベクターで作る */
private val MagnetIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Magnet",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
        // 本体（U字）
        moveTo(3f, 3f)
        horizontalLineToRelative(5f)
        verticalLineToRelative(9f)
        arcToRelative(4f, 4f, 0f, false, false, 8f, 0f)
        verticalLineTo(3f)
        horizontalLineToRelative(5f)
        verticalLineToRelative(9f)
        arcToRelative(9f, 9f, 0f, false, true, -18f, 0f)
        close()
        // 先端の切れ目（偶奇塗りで抜く）
        moveTo(3f, 6.5f)
        horizontalLineToRelative(5f)
        verticalLineToRelative(1f)
        horizontalLineToRelative(-5f)
        close()
        moveTo(16f, 6.5f)
        horizontalLineToRelative(5f)
        verticalLineToRelative(1f)
        horizontalLineToRelative(-5f)
        close()
    }.build()
}

/**
 * キャンバスの比率ボタン。タップすると 1:1 / 9:16 / 16:9 / 4:3 のメニューが開く。
 * 写真・動画の背景のときは、背景のサイズに合わせるので選べない（その旨を表示するだけ）。
 */
@Composable
fun AspectRatioButton(
    selectedRatio: CanvasAspectRatio,
    onSelectRatio: (CanvasAspectRatio) -> Unit,
    modifier: Modifier = Modifier,
    mediaSize: Pair<Int, Int>? = null
) {
    var expanded by remember { mutableStateOf(false) }
    val label = if (mediaSize != null) stringResource(R.string.ratio_original) else selectedRatio.shortLabel

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable { expanded = true }
                .testTag("btn_aspect_ratio"),
            color = Color(0xFF28253B),
            shape = RoundedCornerShape(14.dp)
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = label,
                    color = Color(0xFF00F0FF),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = stringResource(R.string.cd_canvas_ratio),
                    tint = Color.LightGray,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(Color(0xFF232035))
        ) {
            if (mediaSize != null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.ratio_matches_bg, mediaSize.first, mediaSize.second),
                            color = Color(0xFF00F0FF),
                            fontSize = 12.sp
                        )
                    },
                    onClick = { expanded = false }
                )
            } else {
                CanvasAspectRatio.entries.forEach { ratio ->
                    val isSelected = ratio == selectedRatio
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(ratio.labelRes),
                                color = if (isSelected) Color(0xFF00F0FF) else Color.White,
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        onClick = {
                            onSelectRatio(ratio)
                            expanded = false
                        },
                        modifier = Modifier.testTag("ratio_${ratio.name}")
                    )
                }
            }
        }
    }
}

/** 録画の上限（自動停止の秒数）を切り替えるボタン。動画背景のときは範囲を選び直す画面を開く */
@Composable
fun RecordLimitButton(
    recordingProgress: Float,
    maxMs: Long,
    recordedMs: Long,
    isVideoBackground: Boolean,
    onSelectLimitMs: (Long) -> Unit,
    onEditVideoRange: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val tintColor = if (recordingProgress > 0.85f) Color(0xFFFF2A85) else Color(0xFF00F0FF)

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable {
                    if (isVideoBackground) {
                        onEditVideoRange()
                    } else {
                        expanded = true
                    }
                }
                .testTag("btn_record_limit"),
            color = Color(0xFF28253B),
            shape = RoundedCornerShape(14.dp)
        ) {
            Row(
                modifier = Modifier.padding(start = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.recording_progress, recordingProgress * maxMs / 1000f, maxMs / 1000f),
                    color = tintColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = stringResource(R.string.cd_record_limit),
                    tint = Color.LightGray,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(Color(0xFF232035))
        ) {
            val hasDisabled = LiveTiming.RECORD_LIMIT_PRESETS_SEC.any { it * 1000L < recordedMs }
            LiveTiming.RECORD_LIMIT_PRESETS_SEC.forEach { sec ->
                val ms = sec * 1000L
                val isSelected = ms == maxMs
                val isEnabled = ms >= recordedMs
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.chip_seconds, sec),
                            color = when {
                                !isEnabled -> Color.Gray
                                isSelected -> Color(0xFF00F0FF)
                                else -> Color.White
                            },
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    },
                    enabled = isEnabled,
                    onClick = {
                        onSelectLimitMs(ms)
                        expanded = false
                    },
                    modifier = Modifier.testTag("record_limit_${sec}s")
                )
            }
            if (hasDisabled) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.clip_min_note, String.format("%.1f", recordedMs / 1000f)),
                            color = Color.Gray,
                            fontSize = 11.sp
                        )
                    },
                    enabled = false,
                    onClick = {}
                )
            }
        }
    }
}

/**
 * 大画面（折りたたみを開いた内側ディスプレイ・タブレットなど）用の操作パネル。
 * タップで開閉するポップアップではなく、ペン・色・太さを常時すべて表示する。
 * 画面に十分な余白があるレイアウトでだけ使う（DrawingToolBar の panelStyle = true のとき）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpandedToolPanel(
    activePen: PenType,
    presetColors: List<Int>,
    activeColor: Int,
    gradientPresets: List<GradientPreset>,
    activeGradientIndex: Int,
    activeStrokeWidth: Float,
    isGradient: Boolean,
    gradientColors: List<Color>,
    previewColor: Color,
    onSelectPen: (PenType) -> Unit,
    onSelectColor: (Int) -> Unit,
    onSelectGradient: (Int) -> Unit,
    onSetStrokeWidth: (Float) -> Unit,
    onOpenBgPicker: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("panel_tool_section")
    ) {
        // ---- ペン：常時すべて表示 ----
        ToolSectionLabel(stringResource(R.string.tool_pen))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PenType.entries.forEach { pen ->
                PenChoice(
                    pen = pen,
                    isSelected = pen == activePen,
                    onClick = { onSelectPen(pen) }
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ---- 色：常時すべて表示（グラデーションペンのときは色の組み合わせ） ----
        ToolSectionLabel(stringResource(R.string.tool_color))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (isGradient) {
                gradientPresets.forEachIndexed { index, preset ->
                    val isSelected = activeGradientIndex == index
                    Box(
                        modifier = Modifier
                            .size(
                                width = if (isSelected) 54.dp else 46.dp,
                                height = if (isSelected) 34.dp else 28.dp
                            )
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.horizontalGradient(preset.colors.map { Color(it) }))
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) Color.White else Color.White.copy(alpha = 0.25f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable { onSelectGradient(index) }
                            .testTag("gradient_$index")
                    )
                }
            } else {
                presetColors.forEach { colorInt ->
                    val isSelected = activeColor == colorInt
                    Box(
                        modifier = Modifier
                            .size(if (isSelected) 34.dp else 28.dp)
                            .clip(CircleShape)
                            .background(Color(colorInt))
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) Color.White else Color.White.copy(alpha = 0.25f),
                                shape = CircleShape
                            )
                            .clickable { onSelectColor(colorInt) }
                            .testTag("color_$colorInt")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ---- 太さ：常時スライダーを表示 ----
        ToolSectionLabel(stringResource(R.string.tool_width))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.width_thin),
                style = MaterialTheme.typography.labelSmall.copy(color = Color.Gray)
            )
            Slider(
                value = activeStrokeWidth,
                onValueChange = { onSetStrokeWidth(it) },
                valueRange = STROKE_WIDTH_MIN..STROKE_WIDTH_MAX,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .testTag("slider_stroke_width"),
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFF00F0FF),
                    activeTrackColor = Color(0xFF00F0FF),
                    inactiveTrackColor = Color.White.copy(alpha = 0.15f)
                )
            )
            Text(
                text = stringResource(R.string.width_thick),
                style = MaterialTheme.typography.labelSmall.copy(color = Color.Gray)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(activeStrokeWidth.coerceIn(STROKE_WIDTH_MIN, STROKE_WIDTH_MAX).dp)
                        .clip(CircleShape)
                        .background(previewColor)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ---- 背景：ポップアップではなく、タップで背景選択画面を開くボタン ----
        ToolSectionLabel(stringResource(R.string.tool_background))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .clickable { onOpenBgPicker() }
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("btn_open_bg_picker"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Image,
                    contentDescription = stringResource(R.string.cd_change_background),
                    tint = Color(0xFF93C5FD),
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.tool_background),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/** パネル内のセクション見出し（例：「ペン」「色」「太さ」「背景」） */
@Composable
private fun ToolSectionLabel(text: String) {
    Text(
        text = text,
        color = Color.Gray,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}

private enum class ToolKind { PEN, COLOR, WIDTH }

/** ボタン列の真上に、列と同じ幅でポップアップを出す位置 */
private class AboveAnchorPositionProvider(
    private val gapPx: Int,
    private val insetPx: Int
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val x = (anchorBounds.left + insetPx).coerceIn(0, maxX)
        val y = (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(0)
        return IntOffset(x, y)
    }
}

/**
 * 下の操作列（1段）：ペン / 色 / 太さ / 背景。
 * ペン・色・太さはタップすると、ボタン列の真上に横並びの選択肢が開く（公式アプリと同じ使い方）。
 * ポップアップはキャンバスに重ねて出すので、開いてもキャンバスの大きさは変わらない。
 */
@Composable
fun DrawingToolBar(
    activePen: PenType,
    presetColors: List<Int>,
    activeColor: Int,
    gradientPresets: List<GradientPreset>,
    activeGradientIndex: Int,
    activeStrokeWidth: Float,
    onSelectPen: (PenType) -> Unit,
    onSelectColor: (Int) -> Unit,
    onSelectGradient: (Int) -> Unit,
    onSetStrokeWidth: (Float) -> Unit,
    onOpenBgPicker: () -> Unit,
    modifier: Modifier = Modifier,
    panelStyle: Boolean = false    // true = 上だけ丸い下部バーではなく、パネルの一部として描く
) {
    var openTool by remember { mutableStateOf<ToolKind?>(null) }
    var barWidthPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current

    val isGradient = activePen == PenType.GRADIENT && gradientPresets.isNotEmpty()
    val gradientColors: List<Color> =
        if (isGradient) gradientPresets[activeGradientIndex.coerceIn(0, gradientPresets.size - 1)].colors.map { Color(it) }
        else emptyList()
    // 太さの見本の色（グラデーションのときは後ろ側の色）
    val previewColor = if (isGradient) gradientColors.last() else Color(activeColor)

    if (panelStyle) {
        ExpandedToolPanel(
            activePen = activePen,
            presetColors = presetColors,
            activeColor = activeColor,
            gradientPresets = gradientPresets,
            activeGradientIndex = activeGradientIndex,
            activeStrokeWidth = activeStrokeWidth,
            isGradient = isGradient,
            gradientColors = gradientColors,
            previewColor = previewColor,
            onSelectPen = onSelectPen,
            onSelectColor = onSelectColor,
            onSelectGradient = onSelectGradient,
            onSetStrokeWidth = onSetStrokeWidth,
            onOpenBgPicker = onOpenBgPicker,
            modifier = modifier
        )
        return
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(
                if (panelStyle) RoundedCornerShape(0.dp)
                else RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ),
        color = if (panelStyle) Color.Transparent else Color(0xFF1A1826)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { barWidthPx = it.width }
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // ペン
                ToolButton(
                    label = stringResource(activePen.nameRes),
                    selected = openTool == ToolKind.PEN,
                    onClick = { openTool = if (openTool == ToolKind.PEN) null else ToolKind.PEN },
                    tag = "btn_tool_pen",
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF00F0FF).copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = getPenIcon(activePen),
                            contentDescription = stringResource(activePen.nameRes),
                            tint = Color(0xFF00F0FF),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                // 色
                ToolButton(
                    label = stringResource(R.string.tool_color),
                    selected = openTool == ToolKind.COLOR,
                    onClick = { openTool = if (openTool == ToolKind.COLOR) null else ToolKind.COLOR },
                    tag = "btn_tool_color",
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(
                                if (isGradient) Brush.horizontalGradient(gradientColors)
                                else Brush.horizontalGradient(listOf(Color(activeColor), Color(activeColor)))
                            )
                            .border(2.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                    )
                }

                // 太さ
                ToolButton(
                    label = stringResource(R.string.tool_width),
                    selected = openTool == ToolKind.WIDTH,
                    onClick = { openTool = if (openTool == ToolKind.WIDTH) null else ToolKind.WIDTH },
                    tag = "btn_tool_width",
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(activeStrokeWidth.coerceIn(STROKE_WIDTH_MIN, STROKE_WIDTH_MAX).dp)
                                .clip(CircleShape)
                                .background(previewColor)
                        )
                    }
                }

                // 背景（ポップアップではなく、背景の選択画面を開く）
                ToolButton(
                    label = stringResource(R.string.tool_background),
                    selected = false,
                    onClick = {
                        openTool = null
                        onOpenBgPicker()
                    },
                    tag = "btn_open_bg_picker",
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = stringResource(R.string.cd_change_background),
                            tint = Color(0xFF93C5FD),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // ---- ボタン列の真上に開く、横並びの選択肢 ----
            if (openTool != null) {
                val gapPx = with(density) { 6.dp.roundToPx() }
                val insetPx = with(density) { 8.dp.roundToPx() }
                val provider = remember(gapPx, insetPx) { AboveAnchorPositionProvider(gapPx, insetPx) }
                val popupWidth = with(density) { (barWidthPx - insetPx * 2).coerceAtLeast(0).toDp() }

                Popup(
                    popupPositionProvider = provider,
                    onDismissRequest = { openTool = null },
                    properties = PopupProperties(focusable = true)
                ) {
                    Surface(
                        modifier = Modifier
                            .width(popupWidth)
                            .shadow(12.dp, RoundedCornerShape(20.dp)),
                        color = Color(0xFF232035),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        when (openTool) {
                            ToolKind.PEN -> {
                                val listState = rememberLazyListState(
                                    initialFirstVisibleItemIndex =
                                        (PenType.entries.indexOf(activePen) - 1).coerceAtLeast(0)
                                )
                                LazyRow(
                                    state = listState,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(PenType.entries) { pen ->
                                        PenChoice(
                                            pen = pen,
                                            isSelected = pen == activePen,
                                            onClick = {
                                                onSelectPen(pen)
                                                openTool = null
                                            }
                                        )
                                    }
                                }
                            }

                            ToolKind.COLOR -> {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (activePen == PenType.GRADIENT) {
                                        // グラデーションペン：色の組み合わせを選ぶ
                                        itemsIndexed(gradientPresets) { index, preset ->
                                            val isSelected = activeGradientIndex == index
                                            Box(
                                                modifier = Modifier
                                                    .size(
                                                        width = if (isSelected) 54.dp else 46.dp,
                                                        height = if (isSelected) 34.dp else 28.dp
                                                    )
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(Brush.horizontalGradient(preset.colors.map { Color(it) }))
                                                    .border(
                                                        width = if (isSelected) 3.dp else 1.dp,
                                                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.25f),
                                                        shape = RoundedCornerShape(14.dp)
                                                    )
                                                    .clickable {
                                                        onSelectGradient(index)
                                                        openTool = null
                                                    }
                                                    .testTag("gradient_$index")
                                            )
                                        }
                                    } else {
                                        items(presetColors) { colorInt ->
                                            val isSelected = activeColor == colorInt
                                            Box(
                                                modifier = Modifier
                                                    .size(if (isSelected) 34.dp else 28.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(colorInt))
                                                    .border(
                                                        width = if (isSelected) 3.dp else 1.dp,
                                                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.25f),
                                                        shape = CircleShape
                                                    )
                                                    .clickable {
                                                        onSelectColor(colorInt)
                                                        openTool = null
                                                    }
                                                    .testTag("color_$colorInt")
                                            )
                                        }
                                    }
                                }
                            }

                            ToolKind.WIDTH -> {
                                // 太さ：細い〜太いを無段階で調整（調整中は開いたまま。外をタップすると閉じる）
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.width_thin),
                                        style = MaterialTheme.typography.labelSmall.copy(color = Color.Gray)
                                    )
                                    Slider(
                                        value = activeStrokeWidth,
                                        onValueChange = { onSetStrokeWidth(it) },
                                        valueRange = STROKE_WIDTH_MIN..STROKE_WIDTH_MAX,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 8.dp)
                                            .testTag("slider_stroke_width"),
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color(0xFF00F0FF),
                                            activeTrackColor = Color(0xFF00F0FF),
                                            inactiveTrackColor = Color.White.copy(alpha = 0.15f)
                                        )
                                    )
                                    Text(
                                        text = stringResource(R.string.width_thick),
                                        style = MaterialTheme.typography.labelSmall.copy(color = Color.Gray)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Box(
                                        modifier = Modifier.size(36.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(activeStrokeWidth.coerceIn(STROKE_WIDTH_MIN, STROKE_WIDTH_MAX).dp)
                                                .clip(CircleShape)
                                                .background(previewColor)
                                        )
                                    }
                                }
                            }

                            null -> Unit
                        }
                    }
                }
            }
        }
    }
}

/** 操作列の 1 ボタン（上に絵、下に小さな名前） */
@Composable
private fun ToolButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) Color(0xFF2D2A45) else Color.Transparent)
            .border(1.dp, if (selected) Color(0xFF00F0FF) else Color.Transparent, shape)
            .clickable { onClick() }
            .padding(vertical = 5.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) { icon() }
        Text(
            text = label,
            color = if (selected) Color.White else Color.LightGray,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

/** ペンの選択肢 1 つ（横並びのポップアップ用：上に絵、下に名前） */
@Composable
private fun PenChoice(
    pen: PenType,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .width(72.dp)
            .clip(shape)
            .background(if (isSelected) Color(0xFF2D2A45) else Color(0xFF1E1C2E))
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) Color(0xFF00F0FF) else Color.White.copy(alpha = 0.15f),
                shape = shape
            )
            .clickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .testTag("pen_${pen.name}"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(
                    if (isSelected) Color(0xFF00F0FF).copy(alpha = 0.25f)
                    else Color.White.copy(alpha = 0.08f)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = getPenIcon(pen),
                contentDescription = stringResource(pen.nameRes),
                tint = if (isSelected) Color(0xFF00F0FF) else Color.LightGray,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(pen.nameRes),
            color = if (isSelected) Color.White else Color.LightGray,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

private fun getPenIcon(pen: PenType): ImageVector {
    return when (pen) {
        PenType.NEON -> Icons.Default.Lightbulb
        PenType.SPARKLE -> Icons.Default.AutoAwesome
        PenType.PUFFY -> Icons.Default.Brush
        PenType.GAL_NEON -> Icons.Default.Stars
        PenType.NIKUKYU -> Icons.Default.Pets
        PenType.PARTICLE -> Icons.Default.Star
        PenType.HEARTS -> Icons.Default.Favorite
        PenType.FIREWORKS -> Icons.Default.Flare
        PenType.SNOW -> Icons.Default.AcUnit
        PenType.GRADIENT -> Icons.Default.Gradient
        PenType.BUBBLES -> Icons.Default.BubbleChart
        PenType.FIREFLY -> Icons.Default.BlurOn
    }
}