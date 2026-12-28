package com.example.viewmodel

import androidx.annotation.StringRes
import android.app.Application
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.gif.GifGenerator
import com.example.gif.GifQuality
import com.example.model.BackgroundOption
import com.example.model.CanvasAspectRatio
import com.example.model.GradientPreset
import com.example.model.GradientPresets
import com.example.model.LiveStroke
import com.example.model.LiveTiming
import com.example.model.PendingVideo
import com.example.model.PenType
import com.example.model.SavedMessage
import com.example.model.StrokePoint
import com.example.model.maxRecordMs
import com.example.model.minTotalMs
import com.example.model.recordedDurationMs
import com.example.model.totalDurationMs
import com.example.video.BackgroundMediaHelper
import com.example.video.ExportFormat
import com.example.video.Mp4Generator
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class LiveMessageUiState(
    val strokes: List<LiveStroke> = emptyList(),
    val redoStack: List<LiveStroke> = emptyList(),
    val currentPoints: List<StrokePoint> = emptyList(),
    val activePenType: PenType = PenType.NEON,
    val activeColor: Int = Color.parseColor("#FF69B4"), // Hot Pink（初期カラー）
    val activeGradientIndex: Int = 0,
    val activeStrokeWidth: Float = 3f,
    val background: BackgroundOption = BackgroundOption.Solid(
        colorInt = Color.parseColor("#12131C"),
        nameRes = R.string.bg_dark
    ),
    val aspectRatio: CanvasAspectRatio = CanvasAspectRatio.SQUARE_1_1,
    val mediaSize: Pair<Int, Int>? = null, // 写真・動画を背景にしたときの、その幅×高さ（向き補正済み）
    val recordingProgress: Float = 0f, // 0f..1f  録画時間 / 設定秒数
    val recordedMs: Long = 0L,
    val selectedRecordLimitMs: Long = LiveTiming.DEFAULT_VIDEO_CLIP_MS, // 動画以外の背景で使う自動停止の秒数（初期15秒）
    val maxRecordMs: Long = LiveTiming.DEFAULT_VIDEO_CLIP_MS, // 録画の上限（動画背景なら「使う範囲の長さ」、それ以外は selectedRecordLimitMs）

    // --- 編集タイムライン ---
    val editTimeMs: Long = 0L,          // 編集中の現在位置（タイムラインの再生ヘッド）
    val isDrawing: Boolean = false,     // 指で線を描いている最中
    val isEditPlaying: Boolean = false, // 編集画面でタイムラインを再生中（描かずに動画と線を流している）
    val isTimelineView: Boolean = false, // true = 「editTimeMs 時点」の線だけを表示（途中に戻って描くとき）
    val pendingVideo: PendingVideo? = null, // 取り込んだ動画の「秒数 → 範囲」を選ぶ画面
    val isPreviewOpen: Boolean = false,
    val isPlaying: Boolean = true,
    val playbackProgress: Float = 0f,
    val playbackTotalMs: Long = LiveTiming.MIN_TOTAL_MS,
    val playbackSpeed: Float = 1.0f,
    val loopPlayback: Boolean = true,
    val straightLineEnabled: Boolean = false, // 定規：オンのあいだは、指を置いた点から離した点までの「まっすぐな線」になる
    val snapEnabled: Boolean = true,          // 磁石：定規オンのとき、45度刻みの角度に近づくと吸い付く
    val fadeOutEnabled: Boolean = false, // 「次に描く線」を、時間が経つと消える線にする（線ごとに stroke.fadeOut として保存される）
    val isExporting: Boolean = false,
    val exportProgress: Float = 0f,
    val lastExportedFile: File? = null,
    val isSavedToGallery: Boolean = false,
    val exportFormat: ExportFormat = ExportFormat.GIF,
    val gifQuality: GifQuality = GifQuality.BALANCED,
    val savedMessages: List<SavedMessage> = emptyList(),
    val isEdgePanelOpen: Boolean = false,
    val isColorPickerOpen: Boolean = false,
    val isBgPickerOpen: Boolean = false,
    val toastMessage: String? = null
) {
    /** キャンバスの縦横比（幅/高さ）。写真・動画の背景のときはそのサイズ、それ以外は選んだ比率 */
    val canvasRatio: Float
        get() = mediaSize?.let { (w, h) -> (w.toFloat() / h).coerceIn(0.25f, 4f) } ?: aspectRatio.ratio
}

class LiveMessageViewModel(application: Application) : AndroidViewModel(application) {

    private companion object {
        /** 前の点からの距離（キャンバス比）がこれ未満なら記録しない（0.3% 相当） */
        const val MIN_POINT_DIST_SQ = 0.003f * 0.003f
        const val HOLD_POINT_INTERVAL_MS = 90L
        const val TICK_MS = 16L
        /** 磁石：45度刻みの角度からこの範囲（ラジアン。約7度）に入ったら吸い付く */
        const val SNAP_RANGE_RAD = 0.1222f
        const val STRAIGHT_POINT_SPACING = 0.012f
        const val STRAIGHT_MAX_POINTS = 300
    }

    private val _uiState = MutableStateFlow(LiveMessageUiState())
    val uiState: StateFlow<LiveMessageUiState> = _uiState.asStateFlow()

    // --- 録画タイムライン ---
    // 実時間そのままではなく「描いている時間 + 短い待ち時間」だけを録画時間として数える。
    // （考え込んで止まっていた時間まで再生されてしまうのを防ぐ）
    private var strokeRealStart: Long = 0L
    private var strokeVirtualStart: Long = 0L
    private var lastRealEnd: Long = 0L
    private var limitToastShown: Boolean = false

    // 描いている最中にタイムラインの位置を進める時計 / 編集画面での再生
    private var drawTickJob: Job? = null
    private var editPlayJob: Job? = null
    private var cachedStrokesEnd: Long = 0L      // strokes の最後の時刻（毎回計算しないよう保持）
    private var manualCursor: Boolean = false    // ユーザーが位置を動かした → 次の線は正確にその位置から描く
    private var drawRewound: Boolean = false     // 今の線は、既にある線より前の時刻から描き始めた

    private var playbackJob: Job? = null

    // カラーパレット
    val presetColors = listOf(
        Color.parseColor("#FF69B4"), // Hot Pink（初期カラー）
        Color.parseColor("#00F0FF"), // Electric Cyan
        Color.parseColor("#FF2A85"), // Neon Magenta
        Color.parseColor("#FFD600"), // Glowing Gold
        Color.parseColor("#00FF66"), // Cyber Lime
        Color.parseColor("#9D00FF"), // Vivid Purple
        Color.parseColor("#FF6600"), // Radiant Orange
        Color.parseColor("#FFFFFF"), // Pure White
        Color.parseColor("#38BDF8"), // Sky Blue
        Color.parseColor("#F43F5E"), // Rose Red
        Color.parseColor("#A855F7")  // Lavender
    )

    val gradientPresets: List<GradientPreset> = GradientPresets.all

    // Standard preset backgrounds
    val presetGradients = listOf(
        BackgroundOption.Gradient(
            colorsInt = listOf(Color.parseColor("#180A2E"), Color.parseColor("#3B0764")),
            nameRes = R.string.name_midnight
        ),
        BackgroundOption.Gradient(
            colorsInt = listOf(Color.parseColor("#0F172A"), Color.parseColor("#1E293B")),
            nameRes = R.string.bg_slate
        ),
        BackgroundOption.Gradient(
            colorsInt = listOf(Color.parseColor("#31103F"), Color.parseColor("#701A75")),
            nameRes = R.string.bg_cyberpunk
        ),
        BackgroundOption.Gradient(
            colorsInt = listOf(Color.parseColor("#064E3B"), Color.parseColor("#047857")),
            nameRes = R.string.name_aurora
        ),
        BackgroundOption.Gradient(
            colorsInt = listOf(Color.parseColor("#7C2D12"), Color.parseColor("#BE185D")),
            nameRes = R.string.name_sunset
        )
    )

    val presetDrawables = listOf(
        BackgroundOption.PresetDrawable(
            resId = R.drawable.bg_night_city,
            nameRes = R.string.bg_night_city
        ),
        BackgroundOption.PresetDrawable(
            resId = R.drawable.bg_sunset_ocean,
            nameRes = R.string.bg_sunset_beach
        )
    )

    val presetSolids = listOf(
        BackgroundOption.Solid(Color.parseColor("#12131C"), R.string.bg_amoled_black),
        BackgroundOption.Solid(Color.parseColor("#1E1B4B"), R.string.bg_indigo),
        BackgroundOption.Solid(Color.parseColor("#172554"), R.string.bg_deep_blue),
        BackgroundOption.Solid(Color.parseColor("#2E1065"), R.string.bg_dark_violet),
        BackgroundOption.Solid(Color.parseColor("#F8FAFC"), R.string.bg_clean_white)
    )

    init {
        loadSavedMessages()
    }

    fun selectPen(penType: PenType) {
        _uiState.update { it.copy(activePenType = penType) }
    }

    fun selectColor(color: Int) {
        _uiState.update { it.copy(activeColor = color) }
    }

    fun selectGradient(index: Int) {
        _uiState.update {
            it.copy(activeGradientIndex = index.coerceIn(0, gradientPresets.size - 1))
        }
    }

    fun setStrokeWidth(width: Float) {
        _uiState.update { it.copy(activeStrokeWidth = width) }
    }

    fun setBackground(option: BackgroundOption) {
        stopEditPlayback()
        _uiState.update {
            val max = if (option is BackgroundOption.UserVideo) {
                option.effectiveClipLengthMs
            } else {
                it.selectedRecordLimitMs
            }
            if (cachedStrokesEnd < max) limitToastShown = false
            it.copy(
                background = option,
                mediaSize = null,
                isBgPickerOpen = false,
                maxRecordMs = max,
                editTimeMs = it.editTimeMs.coerceAtMost(max),
                isTimelineView = it.editTimeMs.coerceAtMost(max) < cachedStrokesEnd,
                recordingProgress = progressOf(cachedStrokesEnd, max)
            )
        }
    }

    /** 動画以外の背景で、指定した秒数（3/5/10/15/20/30秒）で自動停止するよう上限を設定 */
    fun setRecordLimitMs(limitMs: Long) {
        val st = _uiState.value
        if (st.isDrawing || st.background is BackgroundOption.UserVideo) return
        val target = limitMs.coerceIn(1000L, LiveTiming.MAX_RECORD_MS)
        if (target < cachedStrokesEnd) {
            showToast(R.string.clip_min_note, String.format("%.1f", cachedStrokesEnd / 1000f))
            return
        }
        stopEditPlayback()
        val newCursor = st.editTimeMs.coerceAtMost(target)
        if (cachedStrokesEnd < target) limitToastShown = false
        _uiState.update {
            it.copy(
                selectedRecordLimitMs = target,
                maxRecordMs = target,
                editTimeMs = newCursor,
                isTimelineView = newCursor < cachedStrokesEnd,
                recordingProgress = progressOf(cachedStrokesEnd, target)
            )
        }
        showToast(R.string.toast_record_limit_set, target / 1000L)
    }

    fun setAspectRatio(ratio: CanvasAspectRatio) {
        _uiState.update { it.copy(aspectRatio = ratio) }
    }

    fun toggleEdgePanel() {
        _uiState.update { it.copy(isEdgePanelOpen = !it.isEdgePanelOpen) }
    }

    fun closeEdgePanel() {
        _uiState.update { it.copy(isEdgePanelOpen = false) }
    }

    fun toggleBgPicker(open: Boolean) {
        _uiState.update { it.copy(isBgPickerOpen = open) }
    }

    fun toggleColorPicker(open: Boolean) {
        _uiState.update { it.copy(isColorPickerOpen = open) }
    }

    fun onUserPhotoSelected(uri: Uri) {
        viewModelScope.launch {
            val size = BackgroundMediaHelper.getPhotoSize(getApplication(), uri)
            val photoOption = BackgroundOption.UserPhoto(uri.toString())
            stopEditPlayback()
            _uiState.update {
                val max = it.selectedRecordLimitMs
                if (cachedStrokesEnd < max) limitToastShown = false
                it.copy(
                    background = photoOption,
                    mediaSize = size,
                    isBgPickerOpen = false,
                    maxRecordMs = max,
                    recordingProgress = progressOf(cachedStrokesEnd, max)
                )
            }
            showToast(R.string.toast_photo_applied)
        }
    }

    /**
     * 動画が選ばれたら、すぐには背景にせず「秒数 → 範囲」を選ぶ画面を出す。
     * （長い動画でも、使う部分だけを切り出して編集を始められる）
     */
    fun onUserVideoSelected(uri: Uri) {
        viewModelScope.launch {
            val duration = BackgroundMediaHelper.getVideoDurationMs(getApplication(), uri)
            val size = BackgroundMediaHelper.getVideoSize(getApplication(), uri)
            val maxLen = minOf(duration, LiveTiming.MAX_RECORD_MS).coerceAtLeast(500L)
            val minLen = minOf(cachedStrokesEnd, maxLen).coerceAtLeast(500L)
            val initialLen = minOf(LiveTiming.DEFAULT_VIDEO_CLIP_MS, maxLen).coerceAtLeast(minLen)
            _uiState.update {
                it.copy(
                    isBgPickerOpen = false,
                    pendingVideo = PendingVideo(
                        uriString = uri.toString(),
                        durationMs = duration,
                        size = size,
                        initialStartMs = 0L,
                        initialLengthMs = initialLen,
                        minLengthMs = minLen
                    )
                )
            }
        }
    }

    /** 取り込み済みの動画の範囲を選び直す */
    fun reopenVideoClip() {
        val st = _uiState.value
        val bg = st.background as? BackgroundOption.UserVideo ?: return
        if (st.isDrawing) return
        stopEditPlayback()
        val maxLen = minOf(bg.durationMs, LiveTiming.MAX_RECORD_MS).coerceAtLeast(500L)
        val minLen = minOf(cachedStrokesEnd, maxLen).coerceAtLeast(500L)
        _uiState.update {
            it.copy(
                pendingVideo = PendingVideo(
                    uriString = bg.uriString,
                    durationMs = bg.durationMs,
                    size = it.mediaSize,
                    initialStartMs = bg.clipStartMs,
                    initialLengthMs = bg.effectiveClipLengthMs.coerceIn(minLen, maxLen),
                    minLengthMs = minLen,
                    isReedit = true
                )
            )
        }
    }

    fun cancelVideoClip() {
        _uiState.update { it.copy(pendingVideo = null) }
    }

    /** 「この範囲で編集を始める」：選んだ範囲を背景にして、タイムラインを 0 秒に戻す */
    fun confirmVideoClip(startMs: Long, lengthMs: Long) {
        val p = _uiState.value.pendingVideo ?: return
        val whole = p.durationMs.coerceAtLeast(500L)
        val len = lengthMs.coerceIn(500L, minOf(whole, LiveTiming.MAX_RECORD_MS))
        val start = startMs.coerceIn(0L, (p.durationMs - len).coerceAtLeast(0L))
        val option = BackgroundOption.UserVideo(
            uriString = p.uriString,
            durationMs = p.durationMs,
            clipStartMs = start,
            clipLengthMs = len
        )
        stopEditPlayback()
        val newCursor = if (p.isReedit) _uiState.value.editTimeMs.coerceAtMost(len) else 0L
        if (cachedStrokesEnd < len) limitToastShown = false
        _uiState.update {
            it.copy(
                background = option,
                mediaSize = p.size ?: it.mediaSize,
                pendingVideo = null,
                isBgPickerOpen = false,
                maxRecordMs = len,
                editTimeMs = newCursor,
                isTimelineView = newCursor < cachedStrokesEnd,
                recordingProgress = progressOf(cachedStrokesEnd, len)
            )
        }
        val s1 = start / 1000f
        showToast(R.string.toast_video_range, s1, s1 + len / 1000f, len / 1000f)
    }

    // ------------------------------------------------------------------
    // 手書き入力（座標は呼び出し側で 0..1 の相対座標にして渡す）
    //
    // 線は「タイムラインの現在位置（editTimeMs）」から描き始める。
    // タイムラインを途中に戻してから描くと、元の線はそのまま残り、同じ時間帯に別の線が重なる。
    // 描いている間は、指を置いている時間ぶんだけ現在位置が進む（動画背景なら動画も一緒に再生される）。
    // ------------------------------------------------------------------
    private fun progressOf(ms: Long, max: Long): Float =
        (ms.toFloat() / max.coerceAtLeast(1L)).coerceIn(0f, 1f)

    private fun refreshStrokesEnd(strokes: List<LiveStroke>) {
        cachedStrokesEnd = strokes.recordedDurationMs()
    }

    fun startStroke(x: Float, y: Float) {
        val state = _uiState.value
        if (state.isDrawing) return
        val max = state.maxRecordMs
        stopEditPlayback()

        val now = System.currentTimeMillis()
        var startMs = state.editTimeMs
        // 動画ではない背景で、録画の末尾から続けて描くときだけ、考え込んでいた待ち時間を圧縮する。
        // （タイムラインを自分で動かしたとき・動画背景のときは、指定した位置からそのまま描く）
        val appendingAtEnd = !manualCursor &&
            state.background !is BackgroundOption.UserVideo &&
            state.strokes.isNotEmpty() &&
            startMs >= cachedStrokesEnd
        if (appendingAtEnd) {
            val gap = (now - lastRealEnd).coerceIn(0L, LiveTiming.IDLE_GAP_MS)
            startMs = cachedStrokesEnd + gap
        }
        if (startMs >= max) {
            if (!limitToastShown) {
                limitToastShown = true
                showToast(R.string.toast_end_reached, max / 1000)
            }
            return
        }

        strokeVirtualStart = startMs
        strokeRealStart = now
        drawRewound = startMs < cachedStrokesEnd

        val initialPoint = StrokePoint(x, y, startMs)
        _uiState.update {
            it.copy(
                currentPoints = listOf(initialPoint),
                redoStack = emptyList(), // 新しく描いたら「やり直し」は破棄
                isDrawing = true,
                isEditPlaying = false,
                editTimeMs = startMs,
                isTimelineView = drawRewound
            )
        }
        startDrawTicker()
    }

    /** 指を置いている間、タイムラインの現在位置を実時間どおりに進める（指が止まっていても進む） */
    private fun startDrawTicker() {
        drawTickJob?.cancel()
        drawTickJob = viewModelScope.launch {
            while (isActive) {
                delay(TICK_MS)
                val st = _uiState.value
                if (!st.isDrawing) break
                val t = strokeVirtualStart + (System.currentTimeMillis() - strokeRealStart).coerceAtLeast(0L)
                val max = st.maxRecordMs
                if (t >= max) {
                    if (!limitToastShown) {
                        limitToastShown = true
                        showToast(R.string.toast_record_limit, max / 1000)
                    }
                    _uiState.update { it.copy(editTimeMs = max) }
                    finishStroke()
                    break
                } else {
                    _uiState.update { it.copy(editTimeMs = t) }
                }
            }
        }
    }

    fun appendStrokePoint(x: Float, y: Float) {
        val st = _uiState.value
        if (!st.isDrawing || st.currentPoints.isEmpty()) return
        val now = System.currentTimeMillis()
        val t = strokeVirtualStart + (now - strokeRealStart).coerceAtLeast(0L)

        if (t > st.maxRecordMs) return // 上限を超えた分は記録しない（通知は時計側で出す）

        // 定規オン：指を置いた点から今の指の位置までを、まっすぐな線にする
        if (st.straightLineEnabled) {
            appendStraightPoint(st, x, y, t)
            return
        }

        // 近すぎる点は間引く（点が多すぎると再描画が重くなりカクつく原因になる）。
        // ただし止まったまま押し続けた場合は、花火などのために一定間隔で点を残す。
        val last = st.currentPoints.last()
        val dx = x - last.x
        val dy = y - last.y
        if (dx * dx + dy * dy < MIN_POINT_DIST_SQ && (t - last.timestampMs) < HOLD_POINT_INTERVAL_MS) {
            return
        }

        val point = StrokePoint(x, y, t)
        val endMs = maxOf(cachedStrokesEnd, t)
        _uiState.update {
            it.copy(
                currentPoints = it.currentPoints + point,
                recordingProgress = progressOf(endMs, it.maxRecordMs),
                recordedMs = endMs
            )
        }
    }

    /**
     * 定規：最初の点（指を置いた位置）と今の指の位置を結ぶ直線に作り直す。
     * 磁石オンなら、角度が 45 度刻み（0・45・90…度）に近いとき、その角度にぴったり合わせる。
     * 点は等間隔に補間し、時刻も開始から今までを均等に割り振るので、
     * 再生すると「始点から終点へ一定の速さで引いた」線として動く。
     */
    private fun appendStraightPoint(st: LiveMessageUiState, x: Float, y: Float, t: Long) {
        val start = st.currentPoints.first()
        val ratio = st.canvasRatio.coerceAtLeast(0.01f)   // 横/縦。角度は画面上の見た目（ピクセル）で測る
        var dx = (x - start.x) * ratio                      // 縦の長さを1とした単位
        var dy = y - start.y
        val len = hypot(dx, dy)
        if (st.snapEnabled && len > 1e-4f) {
            val step = (Math.PI / 4.0).toFloat()
            val ang = atan2(dy, dx)
            val nearest = (ang / step).roundToInt() * step
            if (abs(ang - nearest) <= SNAP_RANGE_RAD) {
                dx = len * cos(nearest)
                dy = len * sin(nearest)
            }
        }
        // 相対座標（0..1）へ戻し、はみ出すときは角度を保ったまま短くする
        val ddx = dx / ratio
        val ddy = dy
        var k = 1f
        if (ddx > 1e-6f) k = min(k, (1f - start.x) / ddx) else if (ddx < -1e-6f) k = min(k, (0f - start.x) / ddx)
        if (ddy > 1e-6f) k = min(k, (1f - start.y) / ddy) else if (ddy < -1e-6f) k = min(k, (0f - start.y) / ddy)
        k = k.coerceIn(0f, 1f)
        val endX = start.x + ddx * k
        val endY = start.y + ddy * k

        val distRel = hypot(endX - start.x, endY - start.y)
        val byDist = ceil(distRel / STRAIGHT_POINT_SPACING).toInt()
        val byTime = ceil((t - start.timestampMs).toFloat() / HOLD_POINT_INTERVAL_MS).toInt()   // 止まったままでも粒が出る
        val n = maxOf(1, minOf(STRAIGHT_MAX_POINTS, maxOf(byDist, byTime)))
        val pts = ArrayList<StrokePoint>(n + 1)
        pts.add(start)
        for (i in 1..n) {
            val f = i.toFloat() / n
            pts.add(
                StrokePoint(
                    start.x + (endX - start.x) * f,
                    start.y + (endY - start.y) * f,
                    start.timestampMs + ((t - start.timestampMs) * f).toLong()
                )
            )
        }
        val endMs = maxOf(cachedStrokesEnd, t)
        _uiState.update {
            it.copy(
                currentPoints = pts,
                recordingProgress = progressOf(endMs, it.maxRecordMs),
                recordedMs = endMs
            )
        }
    }

    fun finishStroke() {
        val state = _uiState.value
        if (!state.isDrawing && state.currentPoints.isEmpty()) return
        drawTickJob?.cancel()
        val now = System.currentTimeMillis()
        lastRealEnd = now
        val points = state.currentPoints
        if (points.isEmpty()) {
            _uiState.update { it.copy(isDrawing = false) }
            return
        }

        // 指を離した位置 = 現在位置。次はここから続きを描ける
        val cursor = (strokeVirtualStart + (now - strokeRealStart).coerceAtLeast(0L))
            .coerceIn(points.last().timestampMs, state.maxRecordMs)

        val gradientColors =
            if (state.activePenType == PenType.GRADIENT) {
                gradientPresets[state.activeGradientIndex.coerceIn(0, gradientPresets.size - 1)].colors
            } else {
                emptyList()
            }

        val newStroke = LiveStroke(
            penType = state.activePenType,
            color = state.activeColor,
            strokeWidth = state.activeStrokeWidth,
            points = points,
            gradientColors = gradientColors,
            fadeOut = state.fadeOutEnabled   // この線が「消える / 残る」かは、描いた時点の設定で決まる
        )
        val next = state.strokes + newStroke
        refreshStrokesEnd(next)
        manualCursor = false
        drawRewound = false
        _uiState.update {
            it.copy(
                strokes = next,
                currentPoints = emptyList(),
                isDrawing = false,
                editTimeMs = cursor,
                isTimelineView = cursor < cachedStrokesEnd,
                recordingProgress = progressOf(cachedStrokesEnd, it.maxRecordMs),
                recordedMs = cachedStrokesEnd
            )
        }
    }

    fun undo() {
        val st = _uiState.value
        if (st.isDrawing) return
        val currentStrokes = st.strokes
        if (currentStrokes.isNotEmpty()) {
            val lastStroke = currentStrokes.last()
            val next = currentStrokes.dropLast(1)
            refreshStrokesEnd(next)
            stopEditPlayback()
            limitToastShown = false
            manualCursor = true
            // 消した線の描き始めに現在位置を戻す → すぐ同じ場所から描き直せる
            val cursor = (lastStroke.points.firstOrNull()?.timestampMs ?: 0L).coerceIn(0L, st.maxRecordMs)
            _uiState.update {
                it.copy(
                    strokes = next,
                    redoStack = it.redoStack + lastStroke,
                    editTimeMs = cursor,
                    isTimelineView = cursor < cachedStrokesEnd,
                    recordingProgress = progressOf(cachedStrokesEnd, it.maxRecordMs),
                    recordedMs = cachedStrokesEnd
                )
            }
        }
    }

    fun redo() {
        val st = _uiState.value
        if (st.isDrawing) return
        val currentRedo = st.redoStack
        if (currentRedo.isNotEmpty()) {
            val strokeToRestore = currentRedo.last()
            val next = st.strokes + strokeToRestore
            refreshStrokesEnd(next)
            stopEditPlayback()
            manualCursor = true
            val cursor = (strokeToRestore.points.lastOrNull()?.timestampMs ?: 0L).coerceIn(0L, st.maxRecordMs)
            _uiState.update {
                it.copy(
                    strokes = next,
                    redoStack = currentRedo.dropLast(1),
                    editTimeMs = cursor,
                    isTimelineView = cursor < cachedStrokesEnd,
                    recordingProgress = progressOf(cachedStrokesEnd, it.maxRecordMs),
                    recordedMs = cachedStrokesEnd
                )
            }
        }
    }

    fun clearCanvas() {
        drawTickJob?.cancel()
        stopEditPlayback()
        _uiState.update {
            it.copy(
                strokes = emptyList(),
                redoStack = emptyList(),
                currentPoints = emptyList(),
                isDrawing = false,
                editTimeMs = 0L,
                isTimelineView = false,
                recordingProgress = 0f,
                recordedMs = 0L
            )
        }
        strokeRealStart = 0L
        strokeVirtualStart = 0L
        lastRealEnd = 0L
        cachedStrokesEnd = 0L
        manualCursor = false
        drawRewound = false
        limitToastShown = false
    }

    // ------------------------------------------------------------------
    // 編集タイムライン（現在位置を動かす / 描かずに再生して確認する）
    // ------------------------------------------------------------------

    /** タイムラインの現在位置を動かす。ここから先に描くと、元の線とは別の線が同じ時間帯に重なる */
    fun seekEdit(ms: Long) {
        val st = _uiState.value
        if (st.isDrawing) return
        val t = ms.coerceIn(0L, st.maxRecordMs)
        manualCursor = true
        limitToastShown = false
        _uiState.update { it.copy(editTimeMs = t, isTimelineView = t < cachedStrokesEnd) }
    }

    fun stepEdit(deltaMs: Long) {
        seekEdit(_uiState.value.editTimeMs + deltaMs)
    }

    /** つまみを触り始めたら、再生中は止める */
    fun onTimelineScrubStart() {
        stopEditPlayback()
    }

    fun stopEditPlayback() {
        editPlayJob?.cancel()
        editPlayJob = null
        if (_uiState.value.isEditPlaying) {
            _uiState.update { it.copy(isEditPlaying = false) }
        }
    }

    /**
     * 現在位置から、描かずに再生する（動画と、これまでに描いた線を一緒に流して確認できる）。
     * 動画背景のときは選んだ範囲の最後まで、それ以外は録画の最後まで。
     */
    fun toggleEditPlay() {
        val st = _uiState.value
        if (st.isDrawing) return
        if (st.isEditPlaying) {
            stopEditPlayback()
            return
        }
        val endMs = if (st.background is BackgroundOption.UserVideo) st.maxRecordMs else cachedStrokesEnd
        if (endMs <= 0L) {
            showToast(R.string.toast_no_strokes_play)
            return
        }
        val from = if (st.editTimeMs >= endMs - 30L) 0L else st.editTimeMs
        manualCursor = true
        _uiState.update { it.copy(editTimeMs = from, isEditPlaying = true, isTimelineView = true) }

        editPlayJob?.cancel()
        editPlayJob = viewModelScope.launch {
            var pos = from.toDouble()
            var last = System.nanoTime()
            while (isActive) {
                delay(TICK_MS)
                val nowNs = System.nanoTime()
                val dtMs = (nowNs - last) / 1_000_000.0
                last = nowNs
                val s = _uiState.value
                if (!s.isEditPlaying || s.isDrawing) break
                if (abs(s.editTimeMs - pos) > 60.0) pos = s.editTimeMs.toDouble() // 外から動かされた
                pos += dtMs
                if (pos >= endMs) {
                    _uiState.update {
                        it.copy(
                            editTimeMs = endMs,
                            isEditPlaying = false,
                            isTimelineView = endMs < cachedStrokesEnd
                        )
                    }
                    break
                }
                _uiState.update { it.copy(editTimeMs = pos.toLong()) }
            }
        }
    }

    // ------------------------------------------------------------------
    // プレビュー再生（実時間どおりに進める。速度は playbackSpeed 倍）
    // ------------------------------------------------------------------
    fun openPreview() {
        val strokes = _uiState.value.strokes
        if (strokes.isEmpty()) {
            showToast(R.string.toast_draw_before_preview)
            return
        }
        if (_uiState.value.isDrawing) return
        stopEditPlayback()
        _uiState.update {
            it.copy(
                isPreviewOpen = true,
                isPlaying = true,
                playbackProgress = 0f,
                playbackTotalMs = strokes.totalDurationMs(minTotalMs = it.background.minTotalMs()),
                isSavedToGallery = false,
                lastExportedFile = null
            )
        }
        startPlayback()
    }

    fun closePreview() {
        playbackJob?.cancel()
        _uiState.update { it.copy(isPreviewOpen = false) }
    }

    fun togglePlayPause() {
        val nextPlaying = !_uiState.value.isPlaying
        if (nextPlaying) {
            if (_uiState.value.playbackProgress >= 0.999f) {
                _uiState.update { it.copy(playbackProgress = 0f) }
            }
            _uiState.update { it.copy(isPlaying = true) }
            startPlayback()
        } else {
            _uiState.update { it.copy(isPlaying = false) }
            playbackJob?.cancel()
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        _uiState.update { it.copy(playbackSpeed = speed) }
    }

    /**
     * 「次に描く線」を、時間が経つと消える線にするかどうか（砂時計ボタン）。
     * すでに描いた線は変わらない。線ごとに切り替えながら描ける。
     */
    fun toggleFadeOut() {
        val next = !_uiState.value.fadeOutEnabled
        _uiState.update { it.copy(fadeOutEnabled = next) }
        showToast(if (next) R.string.next_line_fades else R.string.next_line_stays)
    }

    /** 定規（まっすぐな線）のオン/オフ。オフにしても磁石の設定は覚えておく */
    fun toggleStraightLine() {
        val next = !_uiState.value.straightLineEnabled
        _uiState.update { it.copy(straightLineEnabled = next) }
        showToast(if (next) R.string.ruler_on else R.string.toast_ruler_off)
    }

    /** 磁石（45度刻みで吸い付く）のオン/オフ。定規がオンのときだけ使える */
    fun toggleSnap() {
        val next = !_uiState.value.snapEnabled
        _uiState.update { it.copy(snapEnabled = next) }
        showToast(if (next) R.string.toast_magnet_on else R.string.toast_magnet_off)
    }

    /**
     * すでに描いた線 1 本を「消える / 残る」に切り替える（タイムラインで線を選んだとき）。
     * 描いた線の形・タイミングは変わらない。
     */
    fun setStrokeFadeOut(strokeId: String, fadeOut: Boolean) {
        _uiState.update { st ->
            st.copy(
                strokes = st.strokes.map {
                    if (it.id == strokeId && it.fadeOut != fadeOut) it.copy(fadeOut = fadeOut) else it
                }
            )
        }
    }

    fun toggleLoop() {
        _uiState.update { it.copy(loopPlayback = !it.loopPlayback) }
    }

    fun seekTo(progress: Float) {
        _uiState.update { it.copy(playbackProgress = progress.coerceIn(0f, 1f)) }
    }

    fun restartPlayback() {
        playbackJob?.cancel()
        _uiState.update { it.copy(playbackProgress = 0f, isPlaying = true) }
        startPlayback()
    }

    private fun startPlayback() {
        playbackJob?.cancel()
        playbackJob = viewModelScope.launch {
            var last = System.nanoTime()
            while (isActive) {
                delay(16)
                val nowNs = System.nanoTime()
                val dtMs = (nowNs - last) / 1_000_000f
                last = nowNs

                val st = _uiState.value
                if (!st.isPlaying) continue

                val total = st.playbackTotalMs.coerceAtLeast(1L).toFloat()
                val next = st.playbackProgress + dtMs * st.playbackSpeed / total
                if (next >= 1f) {
                    _uiState.update { it.copy(playbackProgress = 1f) }
                    if (st.loopPlayback) {
                        delay(LiveTiming.LOOP_HOLD_MS)
                        last = System.nanoTime()
                        _uiState.update { it.copy(playbackProgress = 0f) }
                    } else {
                        _uiState.update { it.copy(isPlaying = false) }
                    }
                } else {
                    _uiState.update { it.copy(playbackProgress = next) }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 書き出し（GIF / MP4）
    // ------------------------------------------------------------------
    fun setExportFormat(format: ExportFormat) {
        if (_uiState.value.exportFormat == format) return
        // 形式を変えたら、前に作ったファイルは使わず作り直す
        _uiState.update {
            it.copy(exportFormat = format, lastExportedFile = null, isSavedToGallery = false)
        }
    }

    fun setGifQuality(quality: GifQuality) {
        if (_uiState.value.gifQuality == quality) return
        _uiState.update {
            it.copy(gifQuality = quality, lastExportedFile = null, isSavedToGallery = false)
        }
    }

    fun exportMedia(onSuccess: (File) -> Unit = {}) {
        val strokes = _uiState.value.strokes
        if (strokes.isEmpty()) {
            showToast(R.string.toast_no_strokes_export)
            return
        }
        val format = _uiState.value.exportFormat

        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, exportProgress = 0f) }
            val progress: (Float) -> Unit = { p ->
                _uiState.update { it.copy(exportProgress = p) }
            }
            val result = when (format) {
                ExportFormat.GIF -> GifGenerator.generateGif(
                    context = getApplication(),
                    strokes = strokes,
                    background = _uiState.value.background,
                    aspectRatio = _uiState.value.aspectRatio,
                    canvasRatio = _uiState.value.mediaSize?.let { _uiState.value.canvasRatio },
                    quality = _uiState.value.gifQuality,
                    onProgress = progress
                )
                ExportFormat.MP4 -> Mp4Generator.generateMp4(
                    context = getApplication(),
                    strokes = strokes,
                    background = _uiState.value.background,
                    aspectRatio = _uiState.value.aspectRatio,
                    canvasRatio = _uiState.value.mediaSize?.let { _uiState.value.canvasRatio },
                    onProgress = progress
                )
            }

            _uiState.update { it.copy(isExporting = false) }

            result.onSuccess { file ->
                _uiState.update { it.copy(lastExportedFile = file) }
                if (format == ExportFormat.GIF) {
                    // エッジパネルの履歴は GIF のみ（MP4 はサムネイルを出せないため）
                    saveMessageRecord(file, strokes.totalDurationMs(minTotalMs = _uiState.value.background.minTotalMs()), strokes.size)
                }
                showToast(R.string.toast_export_done, format.label)
                onSuccess(file)
            }.onFailure { err ->
                showToast(R.string.toast_export_failed, format.label, err.message ?: "")
            }
        }
    }

    fun saveToGallery() {
        val file = _uiState.value.lastExportedFile ?: return
        viewModelScope.launch {
            val uri = if (file.extension.equals("mp4", ignoreCase = true)) {
                Mp4Generator.saveToGallery(getApplication(), file)
            } else {
                GifGenerator.saveToGallery(getApplication(), file)
            }
            if (uri != null) {
                _uiState.update { it.copy(isSavedToGallery = true) }
                showToast(
                    if (file.extension.equals("mp4", ignoreCase = true)) R.string.toast_saved_movies
                    else R.string.toast_saved_photos
                )
            } else {
                showToast(R.string.toast_save_failed)
            }
        }
    }

    private fun saveMessageRecord(file: File, durationMs: Long, strokeCount: Int) {
        val record = SavedMessage(
            id = file.nameWithoutExtension,
            filePath = file.absolutePath,
            thumbnailPath = null,
            createdAt = System.currentTimeMillis(),
            durationMs = durationMs,
            strokeCount = strokeCount
        )
        _uiState.update { it.copy(savedMessages = listOf(record) + it.savedMessages) }
    }

    private fun loadSavedMessages() {
        viewModelScope.launch {
            val dir = File(getApplication<Application>().cacheDir, "live_messages")
            if (dir.exists()) {
                val files = dir.listFiles { f -> f.extension == "gif" }?.sortedByDescending { it.lastModified() } ?: emptyList()
                val list = files.map { f ->
                    SavedMessage(
                        id = f.nameWithoutExtension,
                        filePath = f.absolutePath,
                        thumbnailPath = null,
                        createdAt = f.lastModified(),
                        durationMs = 0L,
                        strokeCount = 1
                    )
                }
                _uiState.update { it.copy(savedMessages = list) }
            }
        }
    }

    fun deleteSavedMessage(message: SavedMessage) {
        viewModelScope.launch {
            val file = File(message.filePath)
            if (file.exists()) {
                file.delete()
            }
            _uiState.update { state ->
                state.copy(savedMessages = state.savedMessages.filter { it.id != message.id })
            }
            showToast(R.string.toast_deleted)
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    private fun showToast(@StringRes resId: Int, vararg args: Any) {
        val msg = getApplication<Application>().getString(resId, *args)
        _uiState.update { it.copy(toastMessage = msg) }
    }
}