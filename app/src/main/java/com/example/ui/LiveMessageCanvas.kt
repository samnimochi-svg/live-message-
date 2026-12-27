package com.example.ui

import androidx.compose.ui.res.stringResource
import com.example.R
import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.Paint
import android.net.Uri
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.drawing.StrokeRenderer
import com.example.model.BackgroundOption
import com.example.model.CanvasAspectRatio
import com.example.model.LiveStroke
import com.example.model.PenType
import com.example.model.StrokePoint
import com.example.model.visibleUpTo

/**
 * 完成済みの「形が変わらないペン」を貼り付けておく画像キャッシュ。
 *  bitmap     … グラデーション・しずく・グローの芯
 *  haloBitmap … グローの光の層だけ（ここだけ毎フレーム透明度を変えて、呼吸するような明滅を出す）
 */
private class StaticLayerCache {
    var bitmap: Bitmap? = null
    var haloBitmap: Bitmap? = null
    val haloPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    var width = 0
    var height = 0
    var source: List<LiveStroke>? = null
    var ids: List<String> = emptyList()
}

/**
 * 手書きキャンバス。
 * タッチ座標はキャンバスサイズで割った 0..1 の相対座標にして ViewModel へ渡す
 * （プレビュー・GIF でも同じ位置に表示するため）。
 */
@Composable
fun LiveMessageCanvas(
    aspectRatio: CanvasAspectRatio,
    background: BackgroundOption,
    strokes: List<LiveStroke>,
    currentPoints: List<StrokePoint>,
    activeStroke: LiveStroke?,
    onStartStroke: (Float, Float) -> Unit,
    onDragStroke: (Float, Float) -> Unit,
    onFinishStroke: () -> Unit,
    modifier: Modifier = Modifier,
    canvasRatio: Float? = null,   // 写真・動画の背景のとき、そのサイズの縦横比
    // --- 編集タイムライン ---
    editTimeMs: Long = 0L,          // タイムラインの現在位置
    timelineMode: Boolean = false,  // true = 現在位置の時点の線だけを見せる（途中に戻って描くとき・再生中）
    timeAdvancing: Boolean = false  // 描いている / 再生している間 true（動画を一緒に再生する）
) {
    // エフェクトをキラキラ動かし続けるための自走する時計（ミリ秒）
    val infiniteTransition = rememberInfiniteTransition(label = "canvas_anim")
    val animTimeMs by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 100000f,
        animationSpec = infiniteRepeatable(
            animation = tween(100000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "time_ticker"
    )

    // グロー・グラデーション・しずくは、描き終わると形が変わらないので画像にまとめる。
    // グローの明滅は、光の層の画像の透明度を毎フレーム変えるだけで再現する（線の描き直しは不要）。
    // 動くペン（スパークル・レインボー・花火・ハート等）だけを毎フレーム描き直す。
    // 「消える」線（stroke.fadeOut）は透明度が変わるので、キャッシュ画像には入れず別に描く。
    val staticStrokes = remember(strokes) { strokes.filter { !it.fadeOut && StrokeRenderer.isStaticPen(it.penType) } }
    val animatedStrokes = remember(strokes) { strokes.filter { !it.fadeOut && !StrokeRenderer.isStaticPen(it.penType) } }
    val fadingStrokes = remember(strokes) { strokes.filter { it.fadeOut } }
    val staticCache = remember { StaticLayerCache() }
    // 「消える」線用：各ストロークが画面に現れた時刻（自走する時計の値）
    val fadeSeen = remember { HashMap<String, Long>() }
    // 取り消し等で無くなった線の記録は捨てる
    remember(fadingStrokes) { fadeSeen.keys.retainAll(fadingStrokes.map { it.id }.toSet()); 0 }

    Box(
        // 幅いっぱいに固定せず、親の「幅・高さ」の両方に収まる最大サイズで比率を保つ
        // （9:16 など縦長のとき、画面の高さをはみ出して上のボタンに重ならないように）
        modifier = modifier
            .aspectRatio(canvasRatio ?: aspectRatio.ratio)
            .shadow(16.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .testTag("live_canvas_box"),
        contentAlignment = Alignment.Center
    ) {
        // 1. Background Layer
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
                    contentDescription = "User Photo Background",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            is BackgroundOption.UserVideo -> {
                // 動画は常にタイムラインの現在位置に合わせる。線を描いている間・再生中だけ動画も動く
                SyncedVideoBackground(
                    uriString = background.uriString,
                    clipStartMs = background.clipStartMs,
                    clipLengthMs = background.effectiveClipLengthMs,
                    positionMs = editTimeMs,
                    playing = timeAdvancing,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // 2. Interactive Drawing Layer
        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxSize()
                .testTag("drawing_touch_surface")
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        onStartStroke(
                            (down.position.x / w).coerceIn(0f, 1f),
                            (down.position.y / h).coerceIn(0f, 1f)
                        )
                        down.consume()
                        drag(down.id) { change ->
                            onDragStroke(
                                (change.position.x / w).coerceIn(0f, 1f),
                                (change.position.y / h).coerceIn(0f, 1f)
                            )
                            change.consume()
                        }
                        onFinishStroke()
                    }
                }
        ) {
            val cw = size.width
            val ch = size.height
            drawIntoCanvas { composeCanvas ->
                val nativeCanvas = composeCanvas.nativeCanvas
                val timeNow = animTimeMs.toLong()

                if (timelineMode) {
                    // タイムラインを途中に戻している間：現在位置（editTimeMs）の時点で見える線だけを、
                    // プレビューと同じ時間の進み方で描く。元の線はそのまま残り、そこへ新しい線が重なる。
                    val items = ArrayList<StrokeRenderer.StrokeItem>(strokes.size)
                    for (stroke in strokes) {
                        val visible = stroke.points.visibleUpTo(editTimeMs)
                        if (visible.isEmpty()) continue
                        items.add(
                            StrokeRenderer.StrokeItem(
                                stroke, visible,
                                if (stroke.fadeOut) StrokeRenderer.fadeAlphaFor(stroke, editTimeMs) else 1f,
                                !stroke.fadeOut
                            )
                        )
                    }
                    // 3D・ネオンの線が交わるところは、ひとつながりにして描く
                    StrokeRenderer.drawStrokes(nativeCanvas, items, editTimeMs, cw, ch, false)
                    if (activeStroke != null && currentPoints.isNotEmpty()) {
                        // 描いている最中の線は、最新の点まで全部見せる（時計の更新より点のほうが少し先に進むため）
                        val nowT = maxOf(editTimeMs, currentPoints.last().timestampMs)
                        StrokeRenderer.drawStrokeOnCanvas(
                            nativeCanvas, activeStroke, currentPoints, nowT, cw, ch, false
                        )
                    }
                    return@drawIntoCanvas
                }

                // 1) 動かないペン：キャッシュ画像をそのまま貼る（ストロークが変わったときだけ更新）
                if (staticStrokes.isNotEmpty()) {
                    val iw = cw.toInt().coerceAtLeast(1)
                    val ih = ch.toInt().coerceAtLeast(1)
                    if (staticCache.source !== staticStrokes || staticCache.width != iw || staticCache.height != ih) {
                        val newIds = staticStrokes.map { it.id }
                        val old = staticCache.bitmap
                        val sameSize = old != null && staticCache.width == iw && staticCache.height == ih
                        val oldIds = staticCache.ids
                        // 3D・ネオンの続きを足すときは、前の線とつなげるために最初から描き直す
                        val startsPuffyRun = oldIds.isNotEmpty() && newIds.size > oldIds.size &&
                            StrokeRenderer.isMergePen(staticStrokes[oldIds.size].penType) &&
                            staticStrokes[oldIds.size - 1].penType == staticStrokes[oldIds.size].penType
                        val canAppend = sameSize && newIds.size >= oldIds.size &&
                            newIds.subList(0, oldIds.size) == oldIds && !startsPuffyRun

                        val bmp: Bitmap
                        val haloBmp: Bitmap
                        val startIndex: Int
                        val oldHalo = staticCache.haloBitmap
                        if (canAppend && old != null && oldHalo != null) {
                            bmp = old               // 新しく増えた分だけ描き足す
                            haloBmp = oldHalo
                            startIndex = oldIds.size
                        } else {
                            bmp = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
                            haloBmp = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
                            startIndex = 0
                        }
                        val bmpCanvas = NativeCanvas(bmp)
                        val haloCanvas = NativeCanvas(haloBmp)
                        var k = startIndex
                        while (k < staticStrokes.size) {
                            val st = staticStrokes[k]
                            if (st.points.isEmpty()) { k++; continue }
                            if (st.penType == PenType.NEON) {
                                // グロー：連続するグローの線をまとめて、光の層と芯を別の画像に描く（交わるところをつなげる）
                                val run = ArrayList<StrokeRenderer.StrokeItem>()
                                while (k < staticStrokes.size && staticStrokes[k].penType == PenType.NEON) {
                                    val ps = staticStrokes[k]
                                    if (ps.points.isNotEmpty()) run.add(StrokeRenderer.StrokeItem(ps, ps.points))
                                    k++
                                }
                                StrokeRenderer.drawNeonRunLayer(haloCanvas, run, iw.toFloat(), ih.toFloat(), true)
                                StrokeRenderer.drawNeonRunLayer(bmpCanvas, run, iw.toFloat(), ih.toFloat(), false)
                            } else if (StrokeRenderer.isMergePen(st.penType)) {
                                // 3D・ネオン：連続する同じペンの線をまとめて描いて、交わるところをつなげる
                                val run = ArrayList<StrokeRenderer.StrokeItem>()
                                while (k < staticStrokes.size && staticStrokes[k].penType == st.penType) {
                                    val ps = staticStrokes[k]
                                    if (ps.points.isNotEmpty()) run.add(StrokeRenderer.StrokeItem(ps, ps.points))
                                    k++
                                }
                                StrokeRenderer.drawStrokes(bmpCanvas, run, 0L, iw.toFloat(), ih.toFloat(), true)
                            } else {
                                StrokeRenderer.drawStrokeOnCanvas(bmpCanvas, st, st.points, 0L, iw.toFloat(), ih.toFloat(), true)
                                k++
                            }
                        }
                        staticCache.bitmap = bmp
                        staticCache.haloBitmap = haloBmp
                        staticCache.width = iw
                        staticCache.height = ih
                        staticCache.source = staticStrokes
                        staticCache.ids = newIds
                    }
                    // 光の層（グロー）：呼吸するように透明度だけを毎フレーム変えて貼る
                    staticCache.haloBitmap?.let {
                        staticCache.haloPaint.alpha = (StrokeRenderer.neonPulse(timeNow) * 255f).toInt().coerceIn(0, 255)
                        nativeCanvas.drawBitmap(it, 0f, 0f, staticCache.haloPaint)
                    }
                    // 芯・グラデーション・しずく
                    staticCache.bitmap?.let { nativeCanvas.drawBitmap(it, 0f, 0f, null) }
                } else {
                    staticCache.source = null
                    staticCache.ids = emptyList()
                    staticCache.bitmap = null
                    staticCache.haloBitmap = null
                }

                // 2) 動くペン：毎フレーム描く
                //   スパークルの線が交わるところはつなげるため、まとめて渡す（連続するスパークルを1つの形として描く）
                val animatedItems = ArrayList<StrokeRenderer.StrokeItem>(animatedStrokes.size)
                for (stroke in animatedStrokes) {
                    if (stroke.points.isNotEmpty()) animatedItems.add(StrokeRenderer.StrokeItem(stroke, stroke.points))
                }
                StrokeRenderer.drawStrokes(nativeCanvas, animatedItems, timeNow, cw, ch, true)

                // 3) 「消える」線：描き終わってしばらくすると、ゆっくり透明になる
                for (stroke in fadingStrokes) {
                    if (stroke.points.isEmpty()) continue
                    val seen = fadeSeen.getOrPut(stroke.id) { timeNow }
                    val age = (timeNow - seen + 100000L) % 100000L   // 時計は 100 秒で一周する
                    StrokeRenderer.drawStrokeOnCanvas(
                        nativeCanvas, stroke, stroke.points, timeNow, cw, ch, true,
                        StrokeRenderer.fadeAlpha(age)
                    )
                }

                // Render currently active drawing stroke
                if (activeStroke != null && currentPoints.isNotEmpty()) {
                    StrokeRenderer.drawStrokeOnCanvas(nativeCanvas, activeStroke, currentPoints, timeNow, cw, ch, true)
                }
            }
        }
    }
}