package com.example

import androidx.compose.ui.res.stringResource
import com.example.R
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.BackgroundOption
import com.example.model.LiveStroke
import com.example.model.PenType
import com.example.ui.BackgroundPickerSheet
import com.example.ui.DrawingToolBar
import com.example.ui.EditTimelineBar
import com.example.ui.SidePanelDrawer
import com.example.ui.SidePanelHandle
import com.example.ui.LiveMessageCanvas
import com.example.ui.LivePreviewDialog
import com.example.ui.TopActionBar
import com.example.ui.VideoClipDialog
import com.example.ui.shareGifFile
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.LiveMessageUiState
import com.example.viewmodel.LiveMessageViewModel

/** この幅（dp）以上なら「大画面レイアウト」（Galaxy Z Fold の内側ディスプレイ・タブレットなど） */
private val ExpandedMinWidth = 600.dp

private val AppBackground = Color(0xFF0D0C15)
private val PanelBackground = Color(0xFF1A1826)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                LiveMessageApp()
            }
        }
    }
}

@Composable
fun LiveMessageApp(
    viewModel: LiveMessageViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.toastMessage) {
        state.toastMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground),
        containerColor = AppBackground,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        // 画面の幅で自動的にレイアウトを切り替える。
        // 折りたたみを開く / 閉じる、分割画面にする、などで幅が変わると即座に切り替わる。
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isExpanded = maxWidth >= ExpandedMinWidth

            val activeStroke = buildActiveStroke(state, viewModel)

            if (isExpanded) {
                // 右パネルの幅：画面幅の約38%（320〜420dp）
                val panelWidth = (maxWidth * 0.38f).coerceIn(320.dp, 420.dp)
                ExpandedLayout(
                    state = state,
                    viewModel = viewModel,
                    activeStroke = activeStroke,
                    panelWidth = panelWidth
                )
            } else {
                CompactLayout(
                    state = state,
                    viewModel = viewModel,
                    activeStroke = activeStroke
                )
            }

            // Floating side panel handle
            // 大画面では右パネルと重なるので出さない（ヘッダーの履歴ボタンから開ける）
            if (!isExpanded) {
                SidePanelHandle(
                    onClick = { viewModel.toggleEdgePanel() },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 0.dp)
                )
            }

            // Side panel drawer
            SidePanelDrawer(
                isOpen = state.isEdgePanelOpen,
                onClose = { viewModel.closeEdgePanel() },
                savedMessages = state.savedMessages,
                onSelectPen = { viewModel.selectPen(it) },
                onOpenBgPicker = { viewModel.toggleBgPicker(true) },
                onClearCanvas = { viewModel.clearCanvas() },
                onShareSaved = { file -> shareGifFile(context, file) },
                onDeleteSaved = { viewModel.deleteSavedMessage(it) }
            )

            // Background Picker Sheet
            BackgroundPickerSheet(
                isOpen = state.isBgPickerOpen,
                onDismiss = { viewModel.toggleBgPicker(false) },
                currentBg = state.background,
                presetDrawables = viewModel.presetDrawables,
                presetGradients = viewModel.presetGradients,
                presetSolids = viewModel.presetSolids,
                onSelectOption = { viewModel.setBackground(it) },
                onSelectPhoto = { viewModel.onUserPhotoSelected(it) },
                onSelectVideo = { viewModel.onUserVideoSelected(it) }
            )

            // 動画を取り込んだとき：使う長さ（秒）→ 範囲を選ぶ
            state.pendingVideo?.let { pending ->
                VideoClipDialog(
                    pending = pending,
                    onConfirm = { start, length -> viewModel.confirmVideoClip(start, length) },
                    onCancel = { viewModel.cancelVideoClip() }
                )
            }

            // Fullscreen Live Preview & Export Dialog
            LivePreviewDialog(
                isOpen = state.isPreviewOpen,
                onDismiss = { viewModel.closePreview() },
                strokes = state.strokes,
                background = state.background,
                aspectRatio = state.aspectRatio,
                playbackProgress = state.playbackProgress,
                playbackTotalMs = state.playbackTotalMs,
                isPlaying = state.isPlaying,
                playbackSpeed = state.playbackSpeed,
                loopPlayback = state.loopPlayback,
                canvasRatio = state.canvasRatio,
                onTogglePlayPause = { viewModel.togglePlayPause() },
                onRestart = { viewModel.restartPlayback() },
                onSetSpeed = { viewModel.setPlaybackSpeed(it) },
                onToggleLoop = { viewModel.toggleLoop() },
                onSeek = { viewModel.seekTo(it) },
                isExporting = state.isExporting,
                exportProgress = state.exportProgress,
                lastExportedFile = state.lastExportedFile,
                isSavedToGallery = state.isSavedToGallery,
                exportFormat = state.exportFormat,
                onSetExportFormat = { viewModel.setExportFormat(it) },
                onExportAndShare = {
                    if (state.lastExportedFile != null) {
                        shareGifFile(context, state.lastExportedFile!!)
                    } else {
                        viewModel.exportMedia { file ->
                            shareGifFile(context, file)
                        }
                    }
                },
                onSaveToGallery = {
                    if (state.lastExportedFile != null) {
                        viewModel.saveToGallery()
                    } else {
                        viewModel.exportMedia {
                            viewModel.saveToGallery()
                        }
                    }
                }
            )
        }
    }
}

/** 描いている最中の線（グラデーションペンのときは選択中の色の組み合わせ付き） */
private fun buildActiveStroke(
    state: LiveMessageUiState,
    viewModel: LiveMessageViewModel
): LiveStroke? {
    if (state.currentPoints.isEmpty()) return null
    val activeGradientColors =
        if (state.activePenType == PenType.GRADIENT) {
            viewModel.gradientPresets[
                state.activeGradientIndex.coerceIn(0, viewModel.gradientPresets.size - 1)
            ].colors
        } else {
            emptyList()
        }
    // id を固定：毎回ちがう乱数だと、粒の動きが再描画のたびにチラつくため
    return LiveStroke(
        id = "active_stroke",
        penType = state.activePenType,
        color = state.activeColor,
        strokeWidth = state.activeStrokeWidth,
        points = state.currentPoints,
        gradientColors = activeGradientColors,
        fadeOut = state.fadeOutEnabled
    )
}

/** 手書きキャンバス本体（コンパクト / 大画面で共通） */
@Composable
private fun DrawingCanvas(
    state: LiveMessageUiState,
    viewModel: LiveMessageViewModel,
    activeStroke: LiveStroke?,
    modifier: Modifier = Modifier
) {
    LiveMessageCanvas(
        aspectRatio = state.aspectRatio,
        background = state.background,
        strokes = state.strokes,
        currentPoints = state.currentPoints,
        activeStroke = activeStroke,
        onStartStroke = { x, y -> viewModel.startStroke(x, y) },
        onDragStroke = { x, y -> viewModel.appendStrokePoint(x, y) },
        onFinishStroke = { viewModel.finishStroke() },
        canvasRatio = state.canvasRatio,
        editTimeMs = state.editTimeMs,
        timelineMode = state.isTimelineView,
        timeAdvancing = state.isDrawing || state.isEditPlaying,
        modifier = modifier
    )
}

/** 編集タイムライン：位置を動かして、途中から別の線を重ねて描ける（コンパクト / 大画面で共通） */
@Composable
private fun TimelineSection(
    state: LiveMessageUiState,
    viewModel: LiveMessageViewModel,
    modifier: Modifier = Modifier
) {
    EditTimelineBar(
        strokes = state.strokes,
        editTimeMs = state.editTimeMs,
        maxMs = state.maxRecordMs,
        isPlaying = state.isEditPlaying,
        isDrawing = state.isDrawing,
        hasVideo = state.background is BackgroundOption.UserVideo,
        onSeek = { viewModel.seekEdit(it) },
        onScrubStart = { viewModel.onTimelineScrubStart() },
        onTogglePlay = { viewModel.toggleEditPlay() },
        onStep = { viewModel.stepEdit(it) },
        onGoStart = { viewModel.seekEdit(0L) },
        onGoEnd = { viewModel.seekEdit(state.recordedMs) }, // 描いた線の最後（続きを描くとき）
        onEditVideoRange = { viewModel.reopenVideoClip() },
        modifier = modifier,
        onSetStrokeFadeOut = { id, fade -> viewModel.setStrokeFadeOut(id, fade) }
    )
}

/** タイトル + 履歴ボタン */
@Composable
private fun AppHeader(
    onHistory: () -> Unit,
    modifier: Modifier = Modifier,
    showSubtitle: Boolean = true
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        brush = Brush.linearGradient(
                            listOf(Color(0xFF00F0FF), Color(0xFFFF2A85))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "LIVE MESSAGE",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.sp,
                            color = Color.White
                        )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        color = Color(0xFF00F0FF).copy(alpha = 0.2f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "β",
                            color = Color(0xFF00F0FF),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                if (showSubtitle) {
                    Text(
                        text = stringResource(R.string.main_subtitle),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color.Gray,
                            fontSize = 11.sp
                        )
                    )
                }
            }
        }

        // Saved history button / Edge opener
        IconButton(
            onClick = onHistory,
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color(0xFF201E30))
                .testTag("btn_history_edge")
        ) {
            Icon(
                imageVector = Icons.Default.History,
                contentDescription = stringResource(R.string.cd_history_panel),
                tint = Color(0xFF00F0FF),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// =====================================================================
// コンパクト（スマホ縦・Fold を閉じたカバー画面・分割画面）：従来どおりの縦並び
// =====================================================================
@Composable
private fun CompactLayout(
    state: LiveMessageUiState,
    viewModel: LiveMessageViewModel,
    activeStroke: LiveStroke?
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AppHeader(onHistory = { viewModel.toggleEdgePanel() })

        // Top Action Bar (Capacity progress, Undo, Redo, Clear, Preview Done)
        TopActionBar(
            canUndo = state.strokes.isNotEmpty(),
            canRedo = state.redoStack.isNotEmpty(),
            canClear = state.strokes.isNotEmpty(),
            recordingProgress = state.recordingProgress,
            onUndo = { viewModel.undo() },
            onRedo = { viewModel.redo() },
            onClear = { viewModel.clearCanvas() },
            onOpenPreview = { viewModel.openPreview() },
            onToggleEdgePanel = { viewModel.toggleEdgePanel() },
            fadeOut = state.fadeOutEnabled,
            onToggleFadeOut = { viewModel.toggleFadeOut() },
            straightLine = state.straightLineEnabled,
            onToggleStraightLine = { viewModel.toggleStraightLine() },
            snap = state.snapEnabled,
            onToggleSnap = { viewModel.toggleSnap() },
            maxMs = state.maxRecordMs,
            // 1段目の左のボタンから、キャンバスの比率（1:1 / 9:16 / 16:9 / 4:3）を選ぶ
            aspectRatio = state.aspectRatio,
            onSelectAspectRatio = { viewModel.setAspectRatio(it) },
            mediaSize = state.mediaSize
        )

        Spacer(modifier = Modifier.height(4.dp))

        // Interactive Live Canvas Area
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            DrawingCanvas(
                state = state,
                viewModel = viewModel,
                activeStroke = activeStroke,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        TimelineSection(state = state, viewModel = viewModel)

        Spacer(modifier = Modifier.height(4.dp))

        // 下の操作列（1段）：ペン / 色 / 太さ / 背景。タップするとすぐ上に選択肢が開く
        DrawingToolBar(
            activePen = state.activePenType,
            presetColors = viewModel.presetColors,
            activeColor = state.activeColor,
            gradientPresets = viewModel.gradientPresets,
            activeGradientIndex = state.activeGradientIndex,
            activeStrokeWidth = state.activeStrokeWidth,
            onSelectPen = { viewModel.selectPen(it) },
            onSelectColor = { viewModel.selectColor(it) },
            onSelectGradient = { viewModel.selectGradient(it) },
            onSetStrokeWidth = { viewModel.setStrokeWidth(it) },
            onOpenBgPicker = { viewModel.toggleBgPicker(true) }
        )
    }
}

// =====================================================================
// 大画面（Galaxy Z Fold7 を開いた内側ディスプレイ・タブレット）：
//   左 = 大きなキャンバス + タイムライン
//   右 = 操作パネル（スクロール可。ペンはグリッド、色は折り返し表示）
// =====================================================================
@Composable
private fun ExpandedLayout(
    state: LiveMessageUiState,
    viewModel: LiveMessageViewModel,
    activeStroke: LiveStroke?,
    panelWidth: Dp
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            // 横向きで端にカメラの切り欠きがある端末でも、描画エリアが隠れないように
            .windowInsetsPadding(WindowInsets.displayCutout)
    ) {
        // ---- 左：キャンバス領域 ----
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 高さを少しでもキャンバスに回すため、サブタイトルは省略
            AppHeader(
                onHistory = { viewModel.toggleEdgePanel() },
                showSubtitle = false
            )

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                DrawingCanvas(
                    state = state,
                    viewModel = viewModel,
                    activeStroke = activeStroke,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            TimelineSection(
                state = state,
                viewModel = viewModel,
                modifier = Modifier.padding(horizontal = 0.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))
        }

        // ---- 右：操作パネル ----
        Column(
            modifier = Modifier
                .width(panelWidth)
                .fillMaxHeight()
                .padding(top = 8.dp, end = 12.dp, bottom = 12.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(PanelBackground)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 8.dp)
                .testTag("side_panel")
        ) {
            TopActionBar(
                canUndo = state.strokes.isNotEmpty(),
                canRedo = state.redoStack.isNotEmpty(),
                canClear = state.strokes.isNotEmpty(),
                recordingProgress = state.recordingProgress,
                onUndo = { viewModel.undo() },
                onRedo = { viewModel.redo() },
                onClear = { viewModel.clearCanvas() },
                onOpenPreview = { viewModel.openPreview() },
                onToggleEdgePanel = { viewModel.toggleEdgePanel() },
                fadeOut = state.fadeOutEnabled,
                onToggleFadeOut = { viewModel.toggleFadeOut() },
                straightLine = state.straightLineEnabled,
                onToggleStraightLine = { viewModel.toggleStraightLine() },
                snap = state.snapEnabled,
                onToggleSnap = { viewModel.toggleSnap() },
                maxMs = state.maxRecordMs,
                stacked = true,
                modifier = Modifier.padding(top = 8.dp),
                aspectRatio = state.aspectRatio,
                onSelectAspectRatio = { viewModel.setAspectRatio(it) },
                mediaSize = state.mediaSize
            )

            Spacer(modifier = Modifier.height(8.dp))

            DrawingToolBar(
                activePen = state.activePenType,
                presetColors = viewModel.presetColors,
                activeColor = state.activeColor,
                gradientPresets = viewModel.gradientPresets,
                activeGradientIndex = state.activeGradientIndex,
                activeStrokeWidth = state.activeStrokeWidth,
                onSelectPen = { viewModel.selectPen(it) },
                onSelectColor = { viewModel.selectColor(it) },
                onSelectGradient = { viewModel.selectGradient(it) },
                onSetStrokeWidth = { viewModel.setStrokeWidth(it) },
                onOpenBgPicker = { viewModel.toggleBgPicker(true) },
                panelStyle = true
            )
        }
    }
}