package com.example.drawing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.example.model.LiveStroke
import com.example.model.LiveTiming
import com.example.model.PenType
import com.example.model.StrokePoint
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * ストロークの描画エンジン。
 *
 * ・座標は 0..1 の相対座標で保存されているので、描画時にキャンバスの実サイズへ拡大する
 *   （編集画面 / プレビュー / GIF のどこでも同じ位置・同じ太さの比率で描ける）
 * ・パーティクル系エフェクトは「その点が描かれた時刻からの経過時間」で動きが決まる
 *   （誕生 → 成長 → 漂う/落ちる → 消える）
 * ・live = true は編集画面用。粒が時間差でループして常にキラキラ動く
 * ・グローは「光の層」と「芯」を別々に描けるようにしてあり、光の層だけ明滅させられる
 */
object StrokeRenderer {

    private const val TWO_PI = 6.2831855f

    /** ハートの縁のにじみ幅の上限（幅380pxのキャンバス基準のpx）。小さくするほど縁がくっきりする */
    private const val EDGE_SOFT_MAX_PX = 5f

    // ------------------------------------------------------------------
    // GIF 書き出し用：1フレームを Bitmap に描く
    // ------------------------------------------------------------------
    fun renderFrame(
        bitmap: Bitmap,
        strokes: List<LiveStroke>,
        cutoffTimeMs: Long,
        animationTimeMs: Long,
        bgBitmap: Bitmap? = null,
        bgSolidColor: Int? = null,
        bgGradient: List<Int>? = null,
        fadeOut: Boolean = false   // 以前の名残（未使用）。「消える/残る」は線ごと（stroke.fadeOut）で決まる
    ) {
        val canvas = Canvas(bitmap)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        if (bgBitmap != null) {
            val bW = bgBitmap.width.toFloat()
            val bH = bgBitmap.height.toFloat()
            val scale = maxOf(w / bW, h / bH)
            val scaledW = bW * scale
            val scaledH = bH * scale
            val left = (w - scaledW) / 2f
            val top = (h - scaledH) / 2f
            val dstRect = RectF(left, top, left + scaledW, top + scaledH)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(bgBitmap, null, dstRect, paint)
        } else if (bgGradient != null && bgGradient.size >= 2) {
            val paint = Paint().apply {
                isAntiAlias = true
                shader = LinearGradient(
                    0f, 0f, w, h,
                    bgGradient.toIntArray(),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w, h, paint)
        } else if (bgSolidColor != null) {
            canvas.drawColor(bgSolidColor)
        } else {
            canvas.drawColor(Color.parseColor("#12131C"))
        }

        val items = ArrayList<StrokeItem>(strokes.size)
        for (stroke in strokes) {
            val visible = stroke.points.filter { it.timestampMs <= cutoffTimeMs }
            if (visible.isEmpty()) continue
            val fade = if (stroke.fadeOut) fadeAlphaFor(stroke, animationTimeMs) else 1f
            items.add(StrokeItem(stroke, visible, fade, !stroke.fadeOut))
        }
        drawStrokes(canvas, items, animationTimeMs, w, h, false)
    }

    /**
     * 「時間で消える」設定：描き終わって FADE_HOLD_MS 経ったら、FADE_MS かけてゆっくり透明になる。
     * ageMs = 描き終わってからの経過時間（描いている最中・描く前は負 → 1.0）
     */
    fun fadeAlpha(ageMs: Long): Float {
        if (ageMs <= LiveTiming.FADE_HOLD_MS) return 1f
        val k = (ageMs - LiveTiming.FADE_HOLD_MS).toFloat() / LiveTiming.FADE_MS
        return (1f - k).coerceIn(0f, 1f)
    }

    /** 再生時刻 nowMs におけるストロークの透明度（その線の最後の点からの経過時間で決まる） */
    fun fadeAlphaFor(stroke: LiveStroke, nowMs: Long): Float {
        val end = stroke.points.lastOrNull()?.timestampMs ?: return 1f
        return fadeAlpha(nowMs - end)
    }

    /**
     * 完成後は「形」が変わらないペン。
     * 編集画面ではこれらを画像にキャッシュして、毎フレームの描き直しを省く（カクつき対策）。
     * グローは形は変わらないが光の層だけ明滅するので、光の層（halo）と芯（core）を別の画像にして
     * 光の層だけ毎フレーム透明度を変えて貼る（→ canvas 側）。
     */
    fun isStaticPen(type: PenType): Boolean = when (type) {
        PenType.NEON, PenType.GRADIENT, PenType.PUFFY, PenType.GAL_NEON, PenType.NIKUKYU -> true
        else -> false
    }

    /** グローの呼吸（明滅）の強さ 0.76〜1.0。halo 画像の透明度にそのまま掛ける */
    fun neonPulse(nowMs: Long): Float = 0.88f + 0.12f * sin(nowMs / 140.0).toFloat()

    /**
     * グローを「光の層(halo=true)」か「芯(halo=false)」だけ描く。キャッシュ画像の作成用。
     * halo は明滅の最大値(=1.0)で描いておき、表示するたびに neonPulse() を透明度として掛ける。
     */
    fun drawNeonLayer(
        canvas: Canvas,
        stroke: LiveStroke,
        points: List<StrokePoint>,
        canvasW: Float,
        canvasH: Float,
        halo: Boolean
    ) {
        if (points.isEmpty()) return
        val ctx = buildCtx(canvas, stroke, points, 0L, canvasW, canvasH, true)
        drawNeon(ctx, if (halo) NEON_HALO else NEON_CORE)
    }

    // ------------------------------------------------------------------
    // 1ストロークを描く
    //   points   : 表示してよい点（相対座標）
    //   nowMs    : 再生中の現在時刻（編集画面では自走する時計）
    //   canvasW/H: 描画先のピクセルサイズ
    //   live     : 編集画面用のループ表示かどうか
    // ------------------------------------------------------------------
    @Suppress("DEPRECATION")
    fun drawStrokeOnCanvas(
        canvas: Canvas,
        stroke: LiveStroke,
        points: List<StrokePoint>,
        nowMs: Long,
        canvasW: Float,
        canvasH: Float,
        live: Boolean = false,
        fade: Float = 1f,   // 1.0 = そのまま / 0 に近いほど透明（時間で消える設定用）
        repeatFireworks: Boolean = false   // true = 花火が消えたら、また同じ場所に打ち上げ直す（「時間で消える」がオフのとき）
    ) {
        if (points.isEmpty() || fade <= 0.01f) return
        val ctx = buildCtx(canvas, stroke, points, nowMs, canvasW, canvasH, live, repeatFireworks)

        // 「消える」線：書き始めの方から順に消していく（線が短すぎるときだけ全体を薄くする）
        //   消し方は「帯で抜く」ではなく「線に沿った位置で切る」：書き始めから cut までの
        //   区間の線・粒を描かない。だから線が自分と交差して重なっても、残る側は消えない。
        val faded = fade < 0.999f
        val totalLen = if (faded) polylineLength(ctx.pts) else 0f
        val erasing = faded && totalLen >= 2f
        if (erasing) {
            ctx.cut = ((1f - fade) / 0.99f * totalLen).coerceAtLeast(0f)
            ctx.linePts = tailPoints(ctx.pts, ctx.cut)
        } else if (faded) {
            canvas.saveLayerAlpha(0f, 0f, ctx.cw, ctx.ch, (fade * 255f).toInt().coerceIn(0, 255))
        }

        when (stroke.penType) {
            PenType.NEON -> drawNeon(ctx, NEON_ALL)
            PenType.GRADIENT -> drawGradient(ctx)
            PenType.SPARKLE -> drawSparkle(ctx)
            PenType.PUFFY -> drawPuffy(ctx)
            PenType.GAL_NEON -> drawGalNeon(ctx)
            PenType.NIKUKYU -> drawNikukyu(ctx)
            PenType.PARTICLE -> drawParticle(ctx)
            PenType.HEARTS -> drawHearts(ctx)
            PenType.SNOW -> drawSnow(ctx)
            PenType.FIREWORKS -> drawFireworks(ctx)
            PenType.BUBBLES -> drawBubbles(ctx)
            PenType.FIREFLY -> drawFireflies(ctx)
        }

        if (faded && !erasing) canvas.restore()
    }

    /** 点列を直線でつないだときの長さ */
    private fun polylineLength(pts: List<StrokePoint>): Float {
        var total = 0f
        for (i in 1 until pts.size) {
            total += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        }
        return total
    }

    /** 書き始めから距離 from より先の点列を返す（切れ目の点は線分上で補間）。全長以上なら空 */
    private fun tailPoints(pts: List<StrokePoint>, from: Float): List<StrokePoint> {
        if (from <= 0f || pts.size < 2) return pts
        var acc = 0f
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            val seg = hypot(b.x - a.x, b.y - a.y)
            if (seg <= 0f) continue
            if (acc + seg > from) {
                val k = ((from - acc) / seg).coerceIn(0f, 1f)
                val out = ArrayList<StrokePoint>(pts.size - i + 1)
                out.add(
                    StrokePoint(
                        a.x + (b.x - a.x) * k,
                        a.y + (b.y - a.y) * k,
                        a.timestampMs + ((b.timestampMs - a.timestampMs) * k).toLong(),
                        a.pressure
                    )
                )
                for (j in i until pts.size) out.add(pts[j])
                return out
            }
            acc += seg
        }
        return emptyList()
    }

    /** 相対座標の点列をキャンバスのピクセル座標に直して、描画コンテキストを作る */
    private fun buildCtx(
        canvas: Canvas,
        stroke: LiveStroke,
        points: List<StrokePoint>,
        nowMs: Long,
        canvasW: Float,
        canvasH: Float,
        live: Boolean,
        repeatLaunch: Boolean = false
    ): Ctx {
        val cw = max(canvasW, 1f)
        val ch = max(canvasH, 1f)
        val px = ArrayList<StrokePoint>(points.size)
        for (p in points) {
            px.add(StrokePoint(p.x * cw, p.y * ch, p.timestampMs, p.pressure))
        }
        val scale = cw / LiveTiming.REF_WIDTH_PX
        return Ctx(canvas, stroke, px, nowMs, live, stroke.strokeWidth * scale, scale, cw, ch, repeatLaunch)
    }

    // ------------------------------------------------------------------
    // 内部：描画コンテキスト（Paint はスレッド競合を避けるため毎回生成）
    // ------------------------------------------------------------------
    private class Ctx(
        val canvas: Canvas,
        val stroke: LiveStroke,
        val pts: List<StrokePoint>,
        val nowMs: Long,
        val live: Boolean,
        val w: Float,      // ペンの太さ(px)
        val s: Float,      // キャンバス幅 / 380
        val cw: Float,
        val ch: Float,
        val repeatLaunch: Boolean = false   // 花火を打ち上げ直す（再生・書き出し用）
    ) {
        /** 「消える」線：書き始めからこの距離(px)までは描かない。0 = 全部描く */
        var cut: Float = 0f
        /** 線（パス）を描くペンが使う点列。cut より先の分だけ */
        var linePts: List<StrokePoint> = pts
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        val shape = Path()
        val seedBase: Int = stroke.id.hashCode()
        val nowSec: Double = nowMs / 1000.0
    }

    private class Sample(
        val x: Float, val y: Float, val t: Long, val seed: Int,
        val idx: Int = 0,        // 書き始めからの粒の通し番号（消えても変わらない）
        val dist: Float = 0f     // 書き始めからの距離(px)
    )

    // ------------------------------------------------------------------
    // ユーティリティ
    // ------------------------------------------------------------------
    private fun hash01(seed: Int, salt: Int): Float {
        var h = seed * -1640531535 + salt * 374761393
        h = h xor (h ushr 15)
        h *= -2048144789
        h = h xor (h ushr 13)
        h *= -1028477387
        h = h xor (h ushr 16)
        return (h and 0x7FFFFFFF) / 2147483647f
    }

    private fun mixSeed(base: Int, idx: Int): Int = (base * 1000003) xor (idx * 2654435)

    private fun withAlpha(color: Int, factor: Float): Int {
        val a = (Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun shade(color: Int, delta: Int): Int {
        val r = (Color.red(color) + delta).coerceIn(0, 255)
        val g = (Color.green(color) + delta).coerceIn(0, 255)
        val b = (Color.blue(color) + delta).coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }

    private fun lerpColor(a: Int, b: Int, f: Float): Int {
        val t = f.coerceIn(0f, 1f)
        val al = (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt()
        val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt()
        val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt()
        val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
        return Color.argb(al, r, g, bl)
    }

    private fun alphaInt(color: Int, a: Float): Int =
        Color.argb(
            Math.round(Color.alpha(color) * a.coerceIn(0f, 1f)).coerceIn(0, 255),
            Color.red(color), Color.green(color), Color.blue(color)
        )

    /**
     * 線の外側のにじみ（グロー）を、幅の違う半透明の層を重ねて描く。
     * 線の中心から外へ「(1-t)^2」でなだらかに薄くなるように、層ごとの透明度を逆算してある。
     * 3〜4層だけだと層の縁が輪郭線のように見えるので、層を細かく（段差を1〜2%に）する。
     *   innerW/outerW = 光の内側/外側の線幅(px)、peak = 内側での濃さ(0..1)
     */
    private fun drawSoftHaloPath(
        canvas: Canvas, path: Path, paint: Paint, color: Int,
        innerW: Float, outerW: Float, peak: Float, layers: Int = 28
    ) {
        if (peak <= 0.001f || outerW <= innerW) return
        // 外側（大きい層）から内側へ。cum[k] = k番目の層以降が重なった合計の濃さ
        for (i in 0 until layers) {
            val t = (i + 1).toFloat() / layers          // 0(内)→1(外)。i が大きいほど外側の層
            val tOut = t
            val tIn = i.toFloat() / layers
            // この層の縁の位置での累積濃さ A(t) = peak * (1 - t)^2
            val aOuter = peak * (1f - tOut) * (1f - tOut)
            val aInner = peak * (1f - tIn) * (1f - tIn)
            // 内側へ向かって (1-a_i) = (1-A_in) / (1-A_out)
            val a = 1f - (1f - aInner) / (1f - aOuter)
            paint.strokeWidth = innerW + (outerW - innerW) * tOut
            paint.color = alphaInt(color, a)
            canvas.drawPath(path, paint)
        }
    }

    /** やわらかい光の玉：中心から外へなめらかに薄くなる（円の縁が見えない） */
    private fun softGlow(ctx: Ctx, cx: Float, cy: Float, r: Float, color: Int, alpha: Float) {
        if (r <= 0.3f || alpha <= 0.005f) return
        val k = floatArrayOf(1f, 0.78f, 0.42f, 0.14f, 0f)
        val cols = IntArray(5) { alphaInt(color, alpha * k[it]) }
        val pos = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        val f = ctx.fill
        f.shader = android.graphics.RadialGradient(cx, cy, r, cols, pos, Shader.TileMode.CLAMP)
        ctx.canvas.drawCircle(cx, cy, r, f)
        f.shader = null
    }

    /** 点列を一定間隔で再サンプリング。止まったまま押し続けた場合も holdIntervalMs ごとに粒を出す */
    private fun resample(ctx: Ctx, spacing: Float, holdIntervalMs: Long): List<Sample> {
        val pts = ctx.pts
        val out = ArrayList<Sample>()
        if (pts.isEmpty()) return out
        val step = max(spacing, 3f)
        val cut = ctx.cut      // 「消える」線：ここまでの粒は出さない（粒の番号＝乱数の種は変えない）
        var idx = 0
        if (0f >= cut) out.add(Sample(pts[0].x, pts[0].y, pts[0].timestampMs, mixSeed(ctx.seedBase, idx), idx, 0f))
        idx++
        var lastEmitT = pts[0].timestampMs
        var acc = 0f
        var base = 0f          // この線分の手前までの、書き始めからの長さ
        for (k in 1 until pts.size) {
            val a = pts[k - 1]
            val b = pts[k]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val seg = hypot(dx, dy)
            if (seg < 0.01f) {
                if (b.timestampMs - lastEmitT >= holdIntervalMs) {
                    if (base >= cut) out.add(Sample(b.x, b.y, b.timestampMs, mixSeed(ctx.seedBase, idx), idx, base))
                    idx++
                    lastEmitT = b.timestampMs
                }
                continue
            }
            val dt = (b.timestampMs - a.timestampMs).toFloat()
            var d = step - acc
            while (d <= seg) {
                val f = d / seg
                val t = a.timestampMs + (dt * f).toLong()
                if (base + d >= cut) out.add(Sample(a.x + dx * f, a.y + dy * f, t, mixSeed(ctx.seedBase, idx), idx, base + d))
                idx++
                lastEmitT = t
                d += step
            }
            acc = seg - (d - step)
            base += seg
        }
        return out
    }

    /** 消えていく粒の年齢(秒)。生きていなければ -1。編集画面では位相をずらしてループ */
    private fun particleAge(ctx: Ctx, seed: Int, t: Long, lifeMs: Float, relaunch: Boolean = false): Float {
        if (ctx.live) {
            val phase = hash01(seed, 91) * lifeMs
            return ((ctx.nowMs.toFloat() + phase) % lifeMs) / 1000f
        }
        val a = (ctx.nowMs - t).toFloat()
        if (a < 0f) return -1f
        if (a > lifeMs) {
            // 消えたあと：relaunch が有効なら、同じ場所でもう一度打ち上げる（これをくり返す）
            if (!(relaunch && ctx.repeatLaunch)) return -1f
            return (a % lifeMs) / 1000f
        }
        return a / 1000f
    }

    /** 残り続ける軌跡レイヤーの年齢(秒) */
    private fun baseAge(ctx: Ctx, t: Long): Float {
        if (ctx.live) return 5f
        return max(0f, (ctx.nowMs - t) / 1000f)
    }

    private fun buildSmoothPath(path: Path, pts: List<StrokePoint>) {
        path.reset()
        if (pts.isEmpty()) return
        path.moveTo(pts[0].x, pts[0].y)
        if (pts.size == 1) {
            path.lineTo(pts[0].x + 0.01f, pts[0].y)
            return
        }
        for (i in 1 until pts.size) {
            val prev = pts[i - 1]
            val cur = pts[i]
            path.quadTo(prev.x, prev.y, (prev.x + cur.x) / 2f, (prev.y + cur.y) / 2f)
        }
        val last = pts[pts.size - 1]
        path.lineTo(last.x, last.y)
    }

    // ------------------------------------------------------------------
    // 図形パーツ
    // ------------------------------------------------------------------
    private fun drawGlowDot(ctx: Ctx, cx: Float, cy: Float, r: Float, color: Int, alpha: Float) {
        if (r <= 0.2f || alpha <= 0.01f) return
        softGlow(ctx, cx, cy, r * 2.3f, color, alpha * 0.5f)
        ctx.fill.color = withAlpha(color, alpha)
        ctx.canvas.drawCircle(cx, cy, r, ctx.fill)
        ctx.fill.color = withAlpha(Color.WHITE, alpha * 0.9f)
        ctx.canvas.drawCircle(cx, cy, r * 0.45f, ctx.fill)
    }

    private fun draw4Star(ctx: Ctx, cx: Float, cy: Float, size: Float, rotDeg: Float, color: Int, alpha: Float) {
        if (size <= 0.3f || alpha <= 0.01f) return
        ctx.fill.color = withAlpha(color, alpha)
        val c = ctx.canvas
        c.save()
        c.rotate(rotDeg, cx, cy)
        val p = ctx.shape
        p.reset()
        p.moveTo(cx, cy - size)
        p.quadTo(cx, cy, cx + size, cy)
        p.quadTo(cx, cy, cx, cy + size)
        p.quadTo(cx, cy, cx - size, cy)
        p.quadTo(cx, cy, cx, cy - size)
        p.close()
        c.drawPath(p, ctx.fill)
        c.restore()
    }

    private fun drawCross(ctx: Ctx, cx: Float, cy: Float, size: Float, rotDeg: Float, color: Int, alpha: Float) {
        if (size <= 0.3f || alpha <= 0.01f) return
        ctx.line.color = withAlpha(color, alpha)
        ctx.line.strokeWidth = max(1f, size * 0.22f)
        val c = ctx.canvas
        c.save()
        c.rotate(rotDeg, cx, cy)
        c.drawLine(cx - size, cy, cx + size, cy, ctx.line)
        c.drawLine(cx, cy - size, cx, cy + size, ctx.line)
        c.restore()
    }

    /**
     * ふっくら丸みのあるハート形。
     * size = ハートの半幅(px)。中心(cx, cy)を基準に描く。
     */
    private fun drawHeartShape(ctx: Ctx, cx: Float, cy: Float, size: Float, rotDeg: Float, color: Int) {
        if (size <= 0.3f || Color.alpha(color) <= 2) return
        ctx.fill.color = color
        val c = ctx.canvas
        c.save()
        if (rotDeg != 0f) c.rotate(rotDeg, cx, cy)
        val r = size
        val p = ctx.shape
        p.reset()
        p.moveTo(cx, cy + r * 0.98f)
        p.cubicTo(cx - r * 0.32f, cy + r * 0.74f, cx - r * 1.02f, cy + r * 0.26f, cx - r * 1.02f, cy - r * 0.34f)
        p.cubicTo(cx - r * 1.02f, cy - r * 0.80f, cx - r * 0.68f, cy - r * 1.00f, cx - r * 0.36f, cy - r * 1.00f)
        p.cubicTo(cx - r * 0.16f, cy - r * 1.00f, cx, cy - r * 0.86f, cx, cy - r * 0.62f)
        p.cubicTo(cx, cy - r * 0.86f, cx + r * 0.16f, cy - r * 1.00f, cx + r * 0.36f, cy - r * 1.00f)
        p.cubicTo(cx + r * 0.68f, cy - r * 1.00f, cx + r * 1.02f, cy - r * 0.80f, cx + r * 1.02f, cy - r * 0.34f)
        p.cubicTo(cx + r * 1.02f, cy + r * 0.26f, cx + r * 0.32f, cy + r * 0.74f, cx, cy + r * 0.98f)
        p.close()
        c.drawPath(p, ctx.fill)
        c.restore()
    }

    /**
     * 縁がふわっとにじむハート。
     *
     * にじみ幅は「ピクセル単位の上限つき」。
     * 以前はハートの大きさに比例してにじんでいたため、大きいハートほど縁がぼやけていた。
     * 今は小さいハートでは従来どおり、大きいハートでは一定幅（EDGE_SOFT_MAX_PX × キャンバス倍率）までしかにじまない。
     */
    private fun drawSoftHeart(ctx: Ctx, cx: Float, cy: Float, size: Float, rotDeg: Float, color: Int, alpha: Float) {
        if (alpha <= 0.01f || size <= 0.3f) return
        // 4枚だけ重ねると縁が段になるので、細かい層を重ねて「中は濃く、縁へなだらかに薄く」する。
        // 層ごとの透明度は、重なった合計の濃さが滑らかな曲線（smoothstep）になるように逆算。
        val bandPx = min(size * 0.62f, EDGE_SOFT_MAX_PX * ctx.s)   // にじむ帯の幅(px)
        val innerPx = bandPx * 0.19f                               // 縁より内側へ食い込む分(px)
        val inner = 1f - innerPx / size    // ここまでは alpha のまま（size に対する倍率）
        val outer = inner + bandPx / size  // ここで完全に透明
        // 帯が細いときは層を減らして軽くする（細かく刻んでも見た目は変わらない）
        val layers = (bandPx / 1.2f).toInt().coerceIn(6, 16)
        fun cum(i: Int): Float {   // i 番目の層の縁での合計の濃さ（i=0 が最も外側）
            val u = ((outer - (outer - inner) * (i.toFloat() / layers)) - inner) / (outer - inner)  // 1(外)→0(内)
            val sm = u * u * (3f - 2f * u)
            return alpha * (1f - sm).coerceIn(0f, 0.999f)   // 外側 0 → 内側 alpha
        }
        for (i in 0 until layers) {
            val aOut = cum(i)           // この層の外縁より外側
            val aIn = cum(i + 1)        // この層まで重ねた内側の濃さ
            val a = (1f - (1f - aIn) / (1f - aOut)).coerceIn(0f, 1f)
            val k = outer - (outer - inner) * ((i + 1).toFloat() / layers)
            drawHeartShape(ctx, cx, cy, size * (k + (outer - inner) / layers), rotDeg, alphaInt(color, a))
        }
    }

    /**
     * ハート1個ごとの色。選んだ色の「近い色」をランダムに作る。
     * 明るさを立方分布でずらす（ほとんどは近い色、まれに大きくずれる）
     * ＋ 色相・彩度を少しだけ揺らす。
     */
    private fun heartVariantColor(base: Int, seed: Int): Int {
        val r = hash01(seed, 4) - 0.5f
        val nr = r * r * r * 4f + 0.5f          // 0..1（中央に集まる分布）
        val v = ((nr * 200f - 100f) * 1.15f).toInt()
        val hsv = FloatArray(3)
        Color.colorToHSV(base, hsv)
        hsv[0] = (hsv[0] + (hash01(seed, 41) - 0.5f) * 18f + 360f) % 360f
        hsv[1] = (hsv[1] * (0.86f + 0.22f * hash01(seed, 42))).coerceIn(0f, 1f)
        val tinted = Color.HSVToColor(Color.alpha(base), hsv)
        return shade(tinted, v)
    }

    /** ハートの大きさ倍率：小(30%) / 中(50%) / 大(20%) をランダムに混ぜる */
    private fun heartSizeMul(seed: Int): Float {
        val r = hash01(seed, 2)
        return when {
            r < 0.30f -> 0.42f + 0.38f * hash01(seed, 12)
            r < 0.80f -> 0.85f + 0.45f * hash01(seed, 13)
            else -> 1.45f + 0.85f * hash01(seed, 14)
        }
    }

    private fun drawSnowflakeGlyph(ctx: Ctx, cx: Float, cy: Float, size: Float, rotDeg: Float, color: Int, alpha: Float) {
        if (size <= 0.5f || alpha <= 0.01f) return
        ctx.line.color = withAlpha(color, alpha)
        ctx.line.strokeWidth = max(1f, size * 0.16f)
        val c = ctx.canvas
        c.save()
        c.rotate(rotDeg, cx, cy)
        val rad = (PI / 180.0).toFloat()
        for (i in 0 until 6) {
            val ang = i * 60f * rad
            val ex = cx + cos(ang) * size
            val ey = cy + sin(ang) * size
            c.drawLine(cx, cy, ex, ey, ctx.line)
            val mx = cx + cos(ang) * size * 0.55f
            val my = cy + sin(ang) * size * 0.55f
            val b1 = ang + 45f * rad
            val b2 = ang - 45f * rad
            c.drawLine(mx, my, mx + cos(b1) * size * 0.26f, my + sin(b1) * size * 0.26f, ctx.line)
            c.drawLine(mx, my, mx + cos(b2) * size * 0.26f, my + sin(b2) * size * 0.26f, ctx.line)
        }
        c.restore()
    }

    // ------------------------------------------------------------------
    // グロー（ネオン）
    // ------------------------------------------------------------------
    private const val NEON_ALL = 0   // 光の層 + 芯（書き出し・描いている最中）
    private const val NEON_HALO = 1  // 光の層だけ（キャッシュ用。明滅の最大値で描く）
    private const val NEON_CORE = 2  // 芯だけ（キャッシュ用）

    private fun drawNeon(ctx: Ctx, part: Int) {
        buildSmoothPath(ctx.path, ctx.linePts)
        val pulse = if (part == NEON_HALO) 1f else neonPulse(ctx.nowMs)
        neonOnPath(ctx.canvas, ctx.path, ctx.line, ctx.stroke.color, ctx.w, part, pulse)
    }

    /** 1本の（またはまとめた）パスにグローを描く。光の層(HALO)・芯(CORE)・両方(ALL) */
    private fun neonOnPath(
        c: Canvas, path: Path, p: Paint, base: Int, w: Float, part: Int, pulse: Float
    ) {
        if (part != NEON_CORE) {
            // 幅の違う薄い層を細かく重ね、外へなだらかに消える光にする（縁の輪郭を出さない）
            drawSoftHaloPath(c, path, p, base, w * 0.9f, w * 4.4f, 0.62f * pulse)
        }
        if (part != NEON_HALO) {
            p.strokeWidth = w * 0.75f
            p.color = base
            c.drawPath(path, p)

            p.strokeWidth = w * 0.32f
            p.color = Color.WHITE
            c.drawPath(path, p)
        }
    }

    /**
     * 複数のグローの線を「つなげて」描く（3D・ネオンと同じ考え方）。
     *  ・光の層は全部の線ぶんを先に描き、芯は全部の線の光の上に描く
     *    → 後から描いた線の光が、前の線の白い芯を曇らせない
     *  ・同じ色・同じ太さの線は 1 つのパスにまとめて描く
     *    → 交わるところで光が二重に濃くならず、ひとつながりの光になる
     */
    private fun drawNeonMerged(ctxs: List<Ctx>, part: Int) {
        if (ctxs.isEmpty()) return
        val c = ctxs[0].canvas
        val p = ctxs[0].line
        val groups = LinkedHashMap<String, Path>()
        val firstOf = LinkedHashMap<String, Ctx>()
        val tmp = Path()
        for (ctx in ctxs) {
            val key = "${ctx.stroke.color}_${ctx.w}"
            val gp = groups.getOrPut(key) { firstOf[key] = ctx; Path() }
            buildSmoothPath(tmp, ctx.linePts)
            gp.addPath(tmp)
        }
        val pulse = if (part == NEON_HALO) 1f else neonPulse(ctxs[0].nowMs)
        if (part != NEON_CORE) {
            for ((key, gp) in groups) {
                val f = firstOf[key]!!
                neonOnPath(c, gp, p, f.stroke.color, f.w, NEON_HALO, pulse)
            }
        }
        if (part != NEON_HALO) {
            for ((key, gp) in groups) {
                val f = firstOf[key]!!
                neonOnPath(c, gp, p, f.stroke.color, f.w, NEON_CORE, 1f)
            }
        }
    }

    /** キャッシュ画像用：連続するグローの線をまとめて、光の層(halo=true)か芯(halo=false)だけ描く */
    fun drawNeonRunLayer(canvas: Canvas, items: List<StrokeItem>, canvasW: Float, canvasH: Float, halo: Boolean) {
        val ctxs = ArrayList<Ctx>(items.size)
        for (it in items) {
            if (it.points.isEmpty()) continue
            ctxs.add(buildCtx(canvas, it.stroke, it.points, 0L, canvasW, canvasH, true))
        }
        drawNeonMerged(ctxs, if (halo) NEON_HALO else NEON_CORE)
    }

    // ------------------------------------------------------------------
    // グラデーション：位置に応じて色が移り変わる。描いた直後に太さがふわっと脈打つ
    // ------------------------------------------------------------------
    private fun thicknessFactor(ageSec: Float): Float {
        return when {
            ageSec < 0f -> 0.8f
            ageSec < 0.065f -> 0.8f - 2.3f * ageSec
            ageSec < 0.815f -> 0.65f + (sin(4f * ageSec - (PI / 2.0).toFloat()) + 1f) * 0.175f
            else -> 1f
        }
    }

    private fun drawGradient(ctx: Ctx) {
        val pts = ctx.pts
        val stroke = ctx.stroke
        val cols: List<Int> =
            if (stroke.gradientColors.size >= 2) stroke.gradientColors
            else listOf(stroke.color, stroke.color)
        val n = cols.size - 1
        val span = ctx.cw * 0.8f
        val w = ctx.w
        val c = ctx.canvas
        val p = ctx.line

        fun colorAt(u: Float): Int {
            val x = u.coerceIn(0f, 1f) * n
            val i = min(x.toInt(), n - 1)
            return lerpColor(cols[i], cols[i + 1], x - i)
        }

        // 下地のやわらかい光
        buildSmoothPath(ctx.path, ctx.linePts)
        //   1本の太い半透明線だと縁がくっきり出るので、幅の違う薄い層を何枚も重ねて
        //   外側へなだらかに薄くなるようにする（層1枚あたりの段差は約3%で目立たない）
        drawSoftHaloPath(c, ctx.path, p, colorAt(0.5f), w * 0.9f, w * 2.9f, 0.34f)

        if (pts.size < 2) {
            ctx.fill.color = colorAt(0f)
            c.drawCircle(pts[0].x, pts[0].y, w * 0.5f, ctx.fill)
            return
        }

        // 色の境目がくっきり出ないように、線を「細かい円のスタンプ」で描く。
        //   以前：点と点の間を1色の太い線分で描いていた → 区間ごとに色が段になり、
        //         太くすると丸いキャップの縁が階段状に見えていた。
        //   今　：線を細かい間隔で補間し、位置ごとの色・太さで円を重ねる。
        //         間隔は太さに比例（太いほど粗くてよい）なので、色の変化は1歩あたりごくわずか。
        val spacing = max(1f, w * 0.1f)
        var cum = 0f
        var stamped = false
        if (ctx.cut <= 0f) {
            // 始点の丸み
            val age0 = if (ctx.live) 5f else (ctx.nowMs - pts[0].timestampMs) / 1000f
            ctx.fill.color = colorAt(0f)
            c.drawCircle(pts[0].x, pts[0].y, w * thicknessFactor(age0) * 0.5f, ctx.fill)
            stamped = true
        }
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            val seg = hypot(b.x - a.x, b.y - a.y)
            if (seg <= 0f) continue
            val steps = max(1, kotlin.math.ceil(seg / spacing).toInt())
            for (k in 1..steps) {
                val f = k.toFloat() / steps
                val d = cum + seg * f                    // 書き始めからの距離
                if (d < ctx.cut) continue                // 「消える」線：消えた区間は描かない（色の位置はそのまま）
                val x = a.x + (b.x - a.x) * f
                val y = a.y + (b.y - a.y) * f
                val t = a.timestampMs + ((b.timestampMs - a.timestampMs) * f).toLong()
                val age = if (ctx.live) 5f else (ctx.nowMs - t) / 1000f
                ctx.fill.color = colorAt(d / span)
                c.drawCircle(x, y, w * thicknessFactor(age) * 0.5f, ctx.fill)
                stamped = true
            }
            cum += seg
        }
        if (!stamped) {
            // 点がほぼ動いていない（長さ0）ときも、点として見えるようにする
            ctx.fill.color = colorAt(0f)
            c.drawCircle(pts[0].x, pts[0].y, w * 0.5f, ctx.fill)
        }
    }

    // ------------------------------------------------------------------
    // ぷっくり3D（プリクラの「ぷっくり文字」）
    //   ・風船のようにふくらんだ太い線。パステルの明るい面 + ふちは選んだ色のまま濃いめ
    //   ・右下に濃い影の三日月、左上にくっきりした白いツヤ（大）と点のハイライト
    //   ・いちばん外側は白いやわらかいふち。影は選んだ色の濃い色でふんわり
    //   形は変わらないのでキャッシュされる
    // ------------------------------------------------------------------
    private class PuffyLayer(val k: Float, val color: Int, val dx: Float, val dy: Float)

    /** ぷっくり3Dの重ね順（下から上へ）。k = 太さの倍率、dx/dy = 左上・右下へのずらし（太さに対する割合） */
    private fun puffyShadowLayers(base: Int): List<PuffyLayer> {
        val n = 12
        val dark = shade(base, -110)
        return List(n) { i ->
            val t = (i + 1).toFloat() / n                 // 1に近いほど外側
            val tIn = i.toFloat() / n
            val aOut = 0.30f * (1f - t) * (1f - t)
            val aIn = 0.30f * (1f - tIn) * (1f - tIn)
            val a = 1f - (1f - aIn) / (1f - aOut)
            PuffyLayer(1.0f + 0.42f * t, alphaInt(dark, a), 0.05f * t + 0.015f, 0.115f * t + 0.03f)
        }.sortedByDescending { it.k }   // 大きい層（外側）から先に描く
    }

    /** 外側のうすい色のふち：白に近い色から本体の色へ、少しずつ変わる */
    private fun puffyEdgeLayers(base: Int): List<PuffyLayer> {
        val n = 10
        return List(n) { i ->
            val t = i.toFloat() / (n - 1)                  // 0 = 外側 → 1 = 内側
            PuffyLayer(1.12f - 0.12f * t, lerpColor(base, Color.WHITE, 0.88f - 0.26f * t), 0f, 0f)
        }
    }

    private fun puffyLayers(base: Int): List<PuffyLayer> =
        // 影（右下にふんわり）→ 外側のうすい色のふち：どちらも細かい層でなだらかに
        puffyShadowLayers(base) + puffyEdgeLayers(base) + listOf(
        // 色のふち（選んだ色のまま）
        PuffyLayer(0.90f, shade(base, -8), 0f, 0f),
        // 右下の濃い影の三日月
        PuffyLayer(0.78f, shade(base, -70), 0.045f, 0.075f),
        // 本体 → 明るい面 → ほぼ白い中心：左上へずらしながらふくらみを出す
        PuffyLayer(0.72f, lerpColor(base, Color.WHITE, 0.22f), -0.02f, -0.035f),
        PuffyLayer(0.54f, lerpColor(base, Color.WHITE, 0.45f), -0.05f, -0.09f),
        PuffyLayer(0.36f, lerpColor(base, Color.WHITE, 0.68f), -0.075f, -0.13f),
        PuffyLayer(0.18f, lerpColor(base, Color.WHITE, 0.88f), -0.09f, -0.15f),
        // 右下の照り返し
        PuffyLayer(0.08f, withAlpha(lerpColor(base, Color.WHITE, 0.7f), 0.55f), 0.12f, 0.20f),
        // ツヤ：広いぼんやりした光 + くっきりした白い線
        PuffyLayer(0.20f, withAlpha(Color.WHITE, 0.32f), -0.13f, -0.21f),
        PuffyLayer(0.09f, withAlpha(Color.WHITE, 0.97f), -0.13f, -0.21f)
    )

    /**
     * 3D ペンを「層ごと」にまとめて描く。
     * 複数の線を渡すと、同じ層を全部の線で描いてから次の層へ進むので、線が交わるところは
     * ふちが途切れず、ひとつながりのぷっくりした形になる（文字の画のつながり）。
     */
    private fun drawPuffyCtxs(ctxs: List<Ctx>) {
        if (ctxs.isEmpty()) return
        val layerSets = ArrayList<List<PuffyLayer>>(ctxs.size)
        for (ctx in ctxs) {
            buildSmoothPath(ctx.path, ctx.linePts)
            layerSets.add(puffyLayers(ctx.stroke.color))
        }
        val layerCount = layerSets[0].size
        for (li in 0 until layerCount) {
            for (ci in ctxs.indices) {
                val ctx = ctxs[ci]
                val layer = layerSets[ci][li]
                val w = ctx.w * 1.9f
                val c = ctx.canvas
                val p = ctx.line
                p.strokeWidth = w * layer.k
                p.color = layer.color
                if (layer.dx == 0f && layer.dy == 0f) {
                    c.drawPath(ctx.path, p)
                } else {
                    c.save()
                    c.translate(w * layer.dx, w * layer.dy)
                    c.drawPath(ctx.path, p)
                    c.restore()
                }
            }
        }
        // ところどころに丸いハイライト
        for (ctx in ctxs) {
            val w = ctx.w * 1.9f
            val c = ctx.canvas
            val fill = ctx.fill
            val samples = resample(ctx, max(w * 1.7f, 16f * ctx.s), 150L)
            for (sm in samples) {
                if (hash01(sm.seed, 21) > 0.55f) continue
                val cx = sm.x - w * 0.13f
                val cy = sm.y - w * 0.21f
                fill.color = Color.WHITE
                c.drawCircle(cx, cy, w * (0.075f + 0.035f * hash01(sm.seed, 22)), fill)
                fill.color = withAlpha(Color.WHITE, 0.85f)
                c.drawCircle(cx + w * 0.17f, cy + w * 0.03f, w * 0.032f, fill)
            }
        }
    }

    private fun drawPuffy(ctx: Ctx) = drawPuffyCtxs(listOf(ctx))

    /** 連続して描いたとき、交わるところをつなげて描くペン（3D・ネオン） */
    fun isMergePen(type: PenType): Boolean =
        type == PenType.PUFFY || type == PenType.GAL_NEON || type == PenType.NEON || type == PenType.SPARKLE

    /** 1本分の線：描く点・透明度などをまとめたもの（複数の線をまとめて描くときに使う） */
    class StrokeItem(
        val stroke: LiveStroke,
        val points: List<StrokePoint>,
        val fade: Float = 1f,
        val repeatFireworks: Boolean = false
    )

    /**
     * 線のリストを順番どおりに描く。連続して並んだ 3D・ネオンの線は、層ごとにまとめて描いて
     * 交わるところをつなげる。それ以外のペンは今までどおり 1 本ずつ描く。
     */
    fun drawStrokes(
        canvas: Canvas,
        items: List<StrokeItem>,
        nowMs: Long,
        canvasW: Float,
        canvasH: Float,
        live: Boolean = false
    ) {
        fun mergeable(it: StrokeItem) =
            isMergePen(it.stroke.penType) && it.fade >= 0.999f && it.points.isNotEmpty()
        var i = 0
        while (i < items.size) {
            val item = items[i]
            if (mergeable(item)) {
                var j = i
                val ctxs = ArrayList<Ctx>()
                while (j < items.size && mergeable(items[j]) &&
                    items[j].stroke.penType == item.stroke.penType
                ) {
                    val it = items[j]
                    ctxs.add(buildCtx(canvas, it.stroke, it.points, nowMs, canvasW, canvasH, live))
                    j++
                }
                when (item.stroke.penType) {
                    PenType.GAL_NEON -> drawGalNeonCtxs(ctxs)
                    PenType.NEON -> drawNeonMerged(ctxs, NEON_ALL)
                    PenType.SPARKLE -> drawSparkleCtxs(ctxs)
                    else -> drawPuffyCtxs(ctxs)
                }
                i = j
            } else {
                drawStrokeOnCanvas(
                    canvas, item.stroke, item.points, nowMs, canvasW, canvasH,
                    live, item.fade, item.repeatFireworks
                )
                i++
            }
        }
    }

    // ------------------------------------------------------------------
    // ネオン（中抜きの角丸ネオン）
    //   ・太い線の「外側のふち」だけをネオン管にして、中は透明に抜く（角は丸い）
    //   ・ネオン管は、選んだ色のふち + 白い芯。外側が淡くふんわり光る
    //   ・連続して描いた線は、まとめて 1 つの形として抜くので、交わるところはつながる
    //   動かないので、3D ペンと同じくキャッシュされる
    // ------------------------------------------------------------------

    /** 0 → 1 へ、少し行き過ぎてから戻る（ぽんっと弾む）動き（にくきゅうで使用） */
    private fun popScale(ageSec: Float): Float {
        val t = (ageSec / 0.32f).coerceIn(0f, 1f)
        if (t >= 1f) return 1f
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val u = t - 1f
        return (1f + c3 * u * u * u + c1 * u * u).coerceAtLeast(0f)
    }

    private fun drawGalNeonCtxs(ctxs: List<Ctx>) {
        if (ctxs.isEmpty()) return
        val c = ctxs[0].canvas
        for (ctx in ctxs) buildSmoothPath(ctx.path, ctx.linePts)

        fun pass(widthOf: (Float) -> Float, colorOf: (Int) -> Int) {
            for (ctx in ctxs) {
                ctx.line.strokeWidth = widthOf(ctx.w)
                ctx.line.color = colorOf(ctx.stroke.color)
                c.drawPath(ctx.path, ctx.line)
            }
        }

        // 半径（線の中心から外へ）：rIn より内側が中抜き、rIn〜rOut がネオン管
        fun rIn(u: Float) = u * 1.2f
        fun tube(u: Float) = u * 0.7f
        fun rOut(u: Float) = rIn(u) + tube(u)
        fun edge(u: Float) = tube(u) * 0.22f

        c.saveLayer(null, null)

        // 外側の淡い光：薄い層を細かく重ねて、遠くへ行くほどなだらかに消えるようにする
        //（外側ほど広く・うすい。管のすぐ外の明るさは少し抑えめ）
        val haloLayers = 28
        val haloReach = 3.4f      // 管の外へ広がる距離（u 倍）
        val haloPeak = 0.36f      // 管のすぐ外の濃さ
        for (i in 0 until haloLayers) {
            val tOut = (i + 1).toFloat() / haloLayers
            val tIn = i.toFloat() / haloLayers
            val aOut = haloPeak * (1f - tOut) * (1f - tOut)
            val aIn = haloPeak * (1f - tIn) * (1f - tIn)
            val a = 1f - (1f - aIn) / (1f - aOut)
            pass({ u -> (rOut(u) + u * haloReach * tOut) * 2f }, { col -> alphaInt(col, a) })
        }
        // ネオン管：色のふち → 白い芯 → 色のふち
        pass({ u -> rOut(u) * 2f }, { col -> col })
        pass({ u -> (rOut(u) - edge(u)) * 2f }, { col -> lerpColor(col, Color.WHITE, 0.9f) })
        pass({ u -> (rIn(u) + edge(u)) * 2f }, { col -> col })

        // 中を透明に抜く（全部の線をまとめて抜くので、交わるところはつながる）
        val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        for (ctx in ctxs) {
            clear.strokeWidth = rIn(ctx.w) * 2f
            c.drawPath(ctx.path, clear)
        }

        c.restore()
    }

    private fun drawGalNeon(ctx: Ctx) = drawGalNeonCtxs(listOf(ctx))

    // ------------------------------------------------------------------
    // にくきゅう：進む向きに合わせて、肉球スタンプが左右交互にてくてく並ぶ
    //   ・大きな手のひらパッド（下に3つの丸み）+ 4つの指のパッド
    //   ・パッドの上に小さなツヤ。描いた順にぽんっと弾んで現れる
    // ------------------------------------------------------------------
    private fun drawPawShapes(ctx: Ctx, sc: Float, color: Int, gloss: Boolean) {
        val c = ctx.canvas
        val f = ctx.fill
        val oval = RectF()
        f.color = color

        // 手のひらのパッド
        oval.set(-0.56f * sc, (0.34f - 0.44f) * sc, 0.56f * sc, (0.34f + 0.44f) * sc)
        c.drawOval(oval, f)
        c.drawCircle(-0.36f * sc, 0.58f * sc, 0.25f * sc, f)
        c.drawCircle(0f, 0.70f * sc, 0.26f * sc, f)
        c.drawCircle(0.36f * sc, 0.58f * sc, 0.25f * sc, f)

        // 指のパッド（外側ほど外へ傾ける）
        val toeX = floatArrayOf(-0.80f, -0.30f, 0.30f, 0.80f)
        val toeY = floatArrayOf(0.00f, -0.52f, -0.52f, 0.00f)
        val toeRot = floatArrayOf(-25f, -8f, 8f, 25f)
        for (i in 0 until 4) {
            val tx = toeX[i] * sc
            val ty = toeY[i] * sc
            c.save()
            c.rotate(toeRot[i], tx, ty)
            oval.set(tx - 0.20f * sc, ty - 0.27f * sc, tx + 0.20f * sc, ty + 0.27f * sc)
            c.drawOval(oval, f)
            c.restore()
        }

        if (gloss) {
            f.color = Color.argb(115, 255, 255, 255)
            oval.set(-0.36f * sc, 0.16f * sc, -0.04f * sc, 0.30f * sc)
            c.drawOval(oval, f)
            for (i in 0 until 4) {
                val tx = toeX[i] * sc - 0.05f * sc
                val ty = toeY[i] * sc - 0.12f * sc
                c.drawCircle(tx, ty, 0.065f * sc, f)
            }
        }
    }

    private fun drawNikukyu(ctx: Ctx) {
        val base = ctx.stroke.color
        val u = ctx.w * 1.25f
        val c = ctx.canvas
        // 「消える」線でも肉球の位置・左右・向きが変わらないよう、まず全部の肉球を求めて、
        // 消えた区間（cut より手前）のものだけ描かない
        val cut = ctx.cut
        ctx.cut = 0f
        val samples = resample(ctx, max(u * 5.0f, 36f * ctx.s), 700L)   // 猫の歩幅くらいの間隔
        ctx.cut = cut
        if (samples.isEmpty()) return

        var dirX = 0f
        var dirY = -1f
        for (i in samples.indices) {
            val sm = samples[i]
            val prev = samples[max(i - 1, 0)]
            val next = samples[min(i + 1, samples.size - 1)]
            val dx = next.x - prev.x
            val dy = next.y - prev.y
            val len = hypot(dx, dy)
            if (len > 0.5f) {
                dirX = dx / len
                dirY = dy / len
            }

            if (sm.dist < cut) continue   // 消えた区間の肉球は描かない

            val age = if (ctx.live) 5f else max(0f, (ctx.nowMs - sm.t) / 1000f)
            val pop = popScale(age)
            if (pop <= 0.02f) continue

            // 左右交互に、進行方向の横へ少しずらす（通し番号で決めるので、消えても入れ替わらない）
            val side = if (sm.idx % 2 == 0) 1f else -1f
            val cx = sm.x - dirY * side * u * 0.6f
            val cy = sm.y + dirX * side * u * 0.6f
            val rot = (atan2(dirY, dirX) * 180f / PI.toFloat()) + 90f + side * 8f
            val sc = u * pop

            c.save()
            c.translate(cx, cy)
            c.rotate(rot)
            // 影
            c.save()
            c.translate(sc * 0.05f, sc * 0.08f)
            drawPawShapes(ctx, sc, Color.argb(40, 0, 0, 0), false)
            c.restore()
            // 少し濃いふち → 本体 → ツヤ
            drawPawShapes(ctx, sc * 1.08f, shade(base, -40), false)
            drawPawShapes(ctx, sc, base, true)
            c.restore()
        }
    }

    // ------------------------------------------------------------------
    // スパークル
    //   ・タッチ1回ごとに粒を SP_PER_SAMPLE 個ずつ出す。重力なし
    //   ・粒は光の玉（中心に白い芯）。加算合成で描く
    //   ・経過 SP_FADE_START 秒を過ぎたら、光の玉は薄くなり、白い芯は粒の色に戻りながら消える
    //   ・線は残り、粒がそのまわりに飛び散ってゆっくり消える
    // ------------------------------------------------------------------
    private const val SP_TIME_SCALE = 0.75f        // 時間の進む速さ（小さいほど粒がゆっくり消える）
    private const val SP_LIFE_MS = 2600f / SP_TIME_SCALE   // 粒が消えるまでの長さ
    private const val SP_SPRITE_PX = 48
    private const val SP_PEAK_ALPHA = 0.60f        // 光の玉の中心の濃さ
    private const val SP_PER_SAMPLE = 4            // 1 か所から出る粒の数
    private const val SP_FADE_START = 0.9f         // 薄くなり始める経過時間（秒）
    private const val SP_SPREAD_DEG = 120f         // 粒の飛ぶ向きのばらつき（度）
    private const val SP_SPEED_MIN = 0.25f         // 粒の速さの下限
    private const val SP_SPEED_RANGE = 0.35f       // 粒の速さのばらつき幅
    private const val SP_SWAY_MIN = 8f             // 初期のずれの下限
    private const val SP_SWAY_RANGE = 36f          // 初期のずれの幅
    private const val SP_SWAY_DIV = 110f           // 初期のずれを移動量に直す割り算の値
    private const val SP_DIA_MIN = 5f              // 粒の直径の下限
    private const val SP_DIA_RANGE = 11f           // 粒の直径のばらつき幅
    private const val SP_DIA_SCALE = 0.6f          // 粒の直径の全体倍率
    private const val SP_CORE_RATIO = 0.18f        // 白い芯の半径（粒の大きさに対する割合）

    /** 光の玉の中心から縁までの濃さ（半径 0%,10%,…,90%,100%） */
    private val SP_PROFILE = floatArrayOf(
        150f, 148f, 142f, 132f, 118f, 100f, 78f, 54f, 30f, 10f, 0f
    )

    private val spriteCache = HashMap<Int, Bitmap>()

    /** 光の玉の濃さの分布を持つ、指定色のスプライト画像（色ごとに 1 回だけ作る） */
    private fun sparkleSprite(color: Int): Bitmap {
        val rgb = color and 0x00FFFFFF
        synchronized(spriteCache) {
            spriteCache[rgb]?.let { return it }
            if (spriteCache.size > 24) spriteCache.clear()
            val n = SP_SPRITE_PX
            val px = IntArray(n * n)
            val half = n / 2f
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val d = hypot(x + 0.5f - half, y + 0.5f - half) / half   // 0..1(縁)
                    val a: Float = if (d >= 1f) 0f else {
                        val f = d * 10f
                        val i = f.toInt().coerceIn(0, 9)
                        val k = f - i
                        (SP_PROFILE[i] + (SP_PROFILE[i + 1] - SP_PROFILE[i]) * k) / 255f
                    }
                    px[y * n + x] = (((a * 255f).toInt().coerceIn(0, 255)) shl 24) or rgb
                }
            }
            val bmp = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
            spriteCache[rgb] = bmp
            return bmp
        }
    }

    private val SP_ADD = PorterDuffXfermode(PorterDuff.Mode.ADD)

    private fun drawSparkle(ctx: Ctx) = drawSparkleCtxs(listOf(ctx))

    /** スパークルの線をまとめて描く：線（光→芯）を全部描いてから、粒を全部描く（線の交わりをつなげる） */
    private fun drawSparkleCtxs(ctxs: List<Ctx>) {
        // 線（グローの線。明滅はさせず、描いた線はそのまま残る）
        drawNeonMerged(ctxs, NEON_HALO)
        drawNeonMerged(ctxs, NEON_CORE)
        for (ctx in ctxs) drawSparkleParticles(ctx)
    }

    private fun drawSparkleParticles(ctx: Ctx) {
        val base = ctx.stroke.color
        val c = ctx.canvas

        // 線の長さに応じて粒の出る間隔を調整（長い線でも粒が増えすぎて重くならないように）
        var totalLen = 0f
        for (i in 1 until ctx.pts.size) {
            totalLen += hypot(ctx.pts[i].x - ctx.pts[i - 1].x, ctx.pts[i].y - ctx.pts[i - 1].y)
        }
        val spacing = max(3.0f * ctx.s, totalLen / 360f)
        val samples = resample(ctx, spacing, 60L)

        // ペンの太さスライダーでも粒の大きさが少し変わる（太さ 6 のとき等倍）
        val sizeMul = (0.5f + 0.5f * (ctx.w / ctx.s) / 6f).coerceIn(0.55f, 2.4f)
        val sprite = sparkleSprite(base)
        val src = Rect(0, 0, SP_SPRITE_PX, SP_SPRITE_PX)
        val dst = RectF()
        val half = ctx.ch * 0.5f      // 正規化座標（画面の高さ = 2.0）→ px
        val deg = (PI / 180.0).toFloat()

        val spritePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = SP_ADD }
        val spot = ctx.fill
        spot.xfermode = SP_ADD
        val baseR = Color.red(base)
        val baseG = Color.green(base)
        val baseB = Color.blue(base)

        for (sm in samples) {
            for (n in 0 until SP_PER_SAMPLE) {
                val sd = mixSeed(sm.seed, n + 1)
                val rawAge = particleAge(ctx, sd, sm.t, SP_LIFE_MS)
                if (rawAge <= 0f) continue
                val age = rawAge * SP_TIME_SCALE
                if (age >= SP_FADE_START + 1.0f) continue

                // --- 向きと速さ ---
                val ex = (hash01(sd, 1) - 0.5f) * SP_SPREAD_DEG * deg
                val ey = (hash01(sd, 2) - 0.5f) * SP_SPREAD_DEG * deg
                val ez = (hash01(sd, 3) - 0.5f) * SP_SPREAD_DEG * deg
                val sx = sin(ex)
                val sy = sin(ey)
                val sz = sin(ez); val cz = cos(ez)
                val sxsy = sx * sy
                val dirX = 0.5f * (-sxsy * cz + sx * sz)
                val dirY = 0.5f * (sxsy * sz + sx * cz)
                val speed = SP_SPEED_MIN + SP_SPEED_RANGE * hash01(sd, 4)
                val sway = SP_SWAY_MIN + floor(hash01(sd, 5) * SP_SWAY_RANGE)
                val travel = sway / SP_SWAY_DIV + age
                val x = sm.x + dirX * speed * travel * half
                val y = sm.y - dirY * speed * travel * half

                // --- 大きさ ---
                val dia = (SP_DIA_MIN + SP_DIA_RANGE * hash01(sd, 6)) * SP_DIA_SCALE * ctx.s * sizeMul

                // --- 消え方（SP_FADE_START 秒を過ぎたら薄くなる）---
                val fade = max(0f, age - SP_FADE_START)

                // 光の玉
                val haloK = ((SP_PEAK_ALPHA - fade) / SP_PEAK_ALPHA).coerceIn(0f, 1f)
                if (haloK > 0.01f) {
                    val r = dia * 0.5f * (0.5f + 0.5f * haloK)
                    spritePaint.alpha = (haloK * 255f).toInt()
                    dst.set(x - r, y - r, x + r, y + r)
                    c.drawBitmap(sprite, src, dst, spritePaint)
                }

                // 白い芯（半径 = 大きさの SP_CORE_RATIO）。薄くなり始めると粒の色に戻りながら消える
                val coreA = (1f - fade).coerceIn(0f, 1f)
                if (coreA > 0.01f) {
                    val cr = if (fade <= 0f) 255 else (max(baseR / 255f, 1f - fade) * 255f).toInt()
                    val cg = if (fade <= 0f) 255 else (max(baseG / 255f, 1f - fade) * 255f).toInt()
                    val cb = if (fade <= 0f) 255 else (max(baseB / 255f, 1f - fade) * 255f).toInt()
                    spot.color = Color.argb((coreA * 255f).toInt(), cr, cg, cb)
                    c.drawCircle(x, y, dia * SP_CORE_RATIO, spot)
                }
            }
        }
        spot.xfermode = null
    }

    // ------------------------------------------------------------------
    // パーティクル（キラキラ）：軌跡の星 + 弾けて舞い落ちる星屑
    //   寿命 3.5 秒 / 2.5 秒を過ぎると薄くなって消える / 1〜2.8 秒の間に白くキラッと光る
    // ------------------------------------------------------------------
    private fun drawParticle(ctx: Ctx) {
        val w = ctx.w
        val base = ctx.stroke.color
        val samples = resample(ctx, max(w * 0.9f, 9f * ctx.s), 70L)

        // 1) 軌跡レイヤー（描いた形を保つ）
        for (sm in samples) {
            val ph = hash01(sm.seed, 1) * TWO_PI
            val age = baseAge(ctx, sm.t)
            val grow = min(1f, 0.35f + age * 1.6f)
            val tw = 0.6f + 0.4f * sin(ctx.nowSec * 5.0 + ph).toFloat()
            val sx = sin(ctx.nowSec * 2.4 + ph).toFloat() * w * 0.22f
            val sy = cos(ctx.nowSec * 2.9 + ph).toFloat() * w * 0.22f
            val r = w * (0.26f + 0.2f * hash01(sm.seed, 2)) * grow
            drawGlowDot(ctx, sm.x + sx, sm.y + sy, r, base, 0.9f * tw)
            if (hash01(sm.seed, 3) < 0.28f) {
                val rot = ph * 30f + (ctx.nowSec * 40.0).toFloat()
                draw4Star(ctx, sm.x + sx, sm.y + sy, w * (0.5f + 0.5f * tw) * grow, rot, Color.WHITE, 0.9f * tw)
            }
        }

        // 2) 弾けて落ちる星屑レイヤー
        for (sm in samples) {
            if (hash01(sm.seed, 11) > 0.6f) continue
            val a = particleAge(ctx, sm.seed, sm.t, 3600f)
            if (a < 0f) continue

            val ang = hash01(sm.seed, 4) * TWO_PI
            val sp = w * (1.0f + 2.4f * hash01(sm.seed, 5))
            val ease = 1f - exp(-1.8f * a)
            val g = w * (1.2f + 1.6f * hash01(sm.seed, 12))
            val x = sm.x + cos(ang) * sp * ease
            val y = sm.y + sin(ang) * sp * ease * 0.6f + 0.5f * g * a * a
            val alpha = if (a < 2.5f) 1f else (1f - (a - 2.5f)).coerceIn(0f, 1f)
            val grow = min(1f, 0.3f + a * 1.5f)
            val size = w * (0.32f + 0.55f * hash01(sm.seed, 7)) * grow
            val rot = hash01(sm.seed, 8) * 360f + a * (30f + 120f * hash01(sm.seed, 9))
            val flash = a > 1.0f && a < 2.8f && hash01(sm.seed, 10) < 0.5f && ((a * 100f).toInt() % 16) < 5
            val col = if (flash) Color.WHITE else base

            when ((hash01(sm.seed, 6) * 4f).toInt()) {
                0 -> drawGlowDot(ctx, x, y, size * 0.55f, col, alpha)
                1 -> draw4Star(ctx, x, y, size * 1.2f, rot, col, alpha)
                2 -> {
                    drawGlowDot(ctx, x, y, size * 0.35f, col, alpha * 0.8f)
                    draw4Star(ctx, x, y, size * 1.5f, rot + 45f, Color.WHITE, alpha * 0.9f)
                }
                else -> drawCross(ctx, x, y, size, rot, col, alpha)
            }
        }
    }

    // ------------------------------------------------------------------
    // ハート
    //   ・形：ふっくらハート。縁はふわっとにじむ
    //   ・大きさ：小〜大がランダム。生まれた直後 70% → 100% にぷくっと膨らみ、最後は縮んで消える
    //   ・色：選んだ色の近い色を1個ずつランダムに生成（赤 → 濃い赤〜ピンクなど）
    // ------------------------------------------------------------------
    private fun drawHearts(ctx: Ctx) {
        val w = ctx.w
        val base = ctx.stroke.color
        val samples = resample(ctx, max(w * 1.5f, 13f * ctx.s), 120L)

        // 1) 軌跡のハート（描いた形を保つ。ゆらゆら揺れて、大きさも少し呼吸する）
        for (sm in samples) {
            val ph = hash01(sm.seed, 1) * TWO_PI
            val age = baseAge(ctx, sm.t)
            val grow = 0.7f + min(1f, age / 0.8f) * 0.3f
            val breathe = 1f + 0.16f * sin(ctx.nowSec * 3.0 + ph).toFloat()
            val size = w * 0.72f * heartSizeMul(sm.seed) * grow * breathe
            val rot = (hash01(sm.seed, 3) - 0.5f) * 56f + sin(ctx.nowSec * 2.0 + ph).toFloat() * 7f
            val swayX = sin(ctx.nowSec * 2.3 + ph).toFloat() * w * 0.14f
            val swayY = cos(ctx.nowSec * 2.7 + ph).toFloat() * w * 0.14f
            val col = heartVariantColor(base, sm.seed)
            drawSoftHeart(ctx, sm.x + swayX, sm.y + swayY, size, rot, col, 1f)
        }

        // 2) ふわっと昇っていくハート（出現 → 膨らむ → しばらく漂う → 縮みながら消える）
        for (sm in samples) {
            if (hash01(sm.seed, 11) > 0.6f) continue
            val beta = hash01(sm.seed, 15) < 0.5f
            val lifeMs = if (beta) 5000f else 4000f
            val a = particleAge(ctx, sm.seed, sm.t, lifeMs)
            if (a < 0f) continue

            val shrinkStart = if (beta) 3.75f else 2.75f
            val sizeF = when {
                a < 0.8f -> 0.7f + 0.375f * a
                a < shrinkStart -> 1f
                else -> (1f - (a - shrinkStart) * 0.8f).coerceIn(0f, 1f)
            }
            val alpha = if (beta) {
                if (a < 3.75f) 1f else (1f - (a - 3.75f) * 0.8f).coerceIn(0f, 1f)
            } else {
                (1f - a * 0.25f).coerceIn(0f, 1f)
            }
            if (sizeF <= 0.01f || alpha <= 0.01f) continue

            val ph = hash01(sm.seed, 1) * TWO_PI
            val rise = a * w * (1.0f + 1.5f * hash01(sm.seed, 5))
            val sideways = (hash01(sm.seed, 6) - 0.5f) * w * 1.6f * min(1f, a)
            val x = sm.x + sin(a * 2.2f + ph) * w * 0.65f + sideways
            val y = sm.y - rise
            val size = w * 0.5f * heartSizeMul(sm.seed + 7) * sizeF
            val rot = (hash01(sm.seed, 3) - 0.5f) * 44f + sin(a * 3f + ph) * 14f
            val col = heartVariantColor(base, sm.seed + 13)
            drawSoftHeart(ctx, x, y, size, rot, col, alpha)
        }
    }

    // ------------------------------------------------------------------
    // スノー：チラチラ瞬く雪の結晶（100ms刻みで不規則に明滅）+ 放物線に漂ってから落ちる粒
    // ------------------------------------------------------------------
    private fun snowOpacity(ctx: Ctx, seed: Int, minVar: Float): Float {
        val step = floor((ctx.nowMs + hash01(seed, 2) * 1000f) / 100f)
        val rf = 0.5f + 0.5f * sin(step * (1.3f + hash01(seed, 3)))
        return minVar + (1f - minVar) * rf
    }

    private fun drawSnow(ctx: Ctx) {
        val w = ctx.w
        val base = ctx.stroke.color
        val tint = lerpColor(base, Color.WHITE, 0.55f)
        val samples = resample(ctx, max(w * 1.7f, 15f * ctx.s), 120L)

        // 1) 軌跡の結晶
        for (sm in samples) {
            val age = baseAge(ctx, sm.t)
            val grow = min(1f, 0.3f + age * 1.3f)
            val op = snowOpacity(ctx, sm.seed, 0.45f)
            val size = w * (0.7f + 0.5f * hash01(sm.seed, 4)) * grow
            val dir = if (hash01(sm.seed, 6) < 0.5f) -1f else 1f
            val rot = hash01(sm.seed, 5) * 360f + (ctx.nowSec * 18.0).toFloat() * dir
            softGlow(ctx, sm.x, sm.y, size * 1.15f, base, 0.34f * op)
            drawSnowflakeGlyph(ctx, sm.x, sm.y, size, rot, tint, op)
        }

        // 2) 漂って落ちる粒
        for (sm in samples) {
            if (hash01(sm.seed, 11) > 0.7f) continue
            val a = particleAge(ctx, sm.seed, sm.t, 3200f)
            if (a < 0f) continue
            val ang = hash01(sm.seed, 4) * TWO_PI
            val k = w * (0.5f + 1.0f * hash01(sm.seed, 7))
            val off = (5f - a) * a * 0.35f
            val x = sm.x + cos(ang) * k * off
            val y = sm.y + sin(ang) * k * off + w * 0.55f * a * a * (0.5f + hash01(sm.seed, 8))
            val sz = when {
                a < 0.5f -> 0.3f + 1.4f * a
                a < 2.1f -> 1f
                else -> ((3.2f - a) / 1.1f).coerceIn(0f, 1f)
            }
            val r = w * (0.2f + 0.28f * hash01(sm.seed, 9)) * sz
            val op = snowOpacity(ctx, sm.seed, 0.3f)
            softGlow(ctx, x, y, r * 2.2f, tint, 0.32f * op)
            ctx.fill.color = withAlpha(Color.WHITE, op)
            ctx.canvas.drawCircle(x, y, r, ctx.fill)
            if (hash01(sm.seed, 10) < 0.25f) {
                drawSnowflakeGlyph(ctx, x, y, r * 3f, a * 60f, tint, op)
            }
        }
    }

    // ------------------------------------------------------------------
    // シャボン玉（オリジナル）：描いた線の位置から、大小さまざまな泡がふわふわ昇っていく。
    //   泡は大きくなりながら昇り、最後にパチンと弾けて小さなしぶきになる（線上には泡を残さない）。
    //   「残る」線では、弾けたあとも同じ場所から泡が出続ける
    // ------------------------------------------------------------------
    private fun drawBubble(ctx: Ctx, x: Float, y: Float, r: Float, base: Int, alpha: Float) {
        if (r < 0.5f || alpha <= 0.01f) return
        val c = ctx.canvas
        val rim = lerpColor(base, Color.WHITE, 0.6f)
        // 薄い膜（ほんのり色づく）
        ctx.fill.color = withAlpha(base, 0.14f * alpha)
        c.drawCircle(x, y, r, ctx.fill)
        ctx.fill.color = withAlpha(base, 0.16f * alpha)
        c.drawCircle(x + r * 0.18f, y + r * 0.22f, r * 0.72f, ctx.fill)
        // ふち
        ctx.line.color = withAlpha(rim, 0.7f * alpha)
        ctx.line.strokeWidth = max(1f, r * 0.1f)
        c.drawCircle(x, y, r * 0.96f, ctx.line)
        // つや（左上の大きな光と、右下の小さな照り返し）
        ctx.fill.color = withAlpha(Color.WHITE, 0.9f * alpha)
        c.drawCircle(x - r * 0.4f, y - r * 0.42f, r * 0.17f, ctx.fill)
        ctx.fill.color = withAlpha(Color.WHITE, 0.45f * alpha)
        c.drawCircle(x + r * 0.42f, y + r * 0.46f, r * 0.08f, ctx.fill)
    }

    /** 弾ける瞬間。p = 0（はじけ始め）→ 1（消える） */
    private fun drawBubblePop(ctx: Ctx, x: Float, y: Float, r: Float, base: Int, p: Float) {
        val a = 1f - p
        if (a <= 0.01f) return
        val rim = lerpColor(base, Color.WHITE, 0.7f)
        ctx.line.color = withAlpha(rim, 0.8f * a)
        ctx.line.strokeWidth = max(1f, r * 0.08f)
        ctx.canvas.drawCircle(x, y, r * (1f + 0.35f * p), ctx.line)
        for (i in 0 until 6) {
            val ang = i * (TWO_PI / 6f) + 0.4f
            val d0 = r * (1.05f + 0.5f * p)
            val d1 = r * (1.25f + 0.9f * p)
            ctx.canvas.drawLine(
                x + cos(ang) * d0, y + sin(ang) * d0,
                x + cos(ang) * d1, y + sin(ang) * d1,
                ctx.line
            )
        }
    }

    private fun drawBubbles(ctx: Ctx) {
        val w = ctx.w
        val base = ctx.stroke.color
        val samples = resample(ctx, max(w * 1.1f, 10f * ctx.s), 120L)

        // 線上には泡を並べず、線の位置から1つずつ昇っていく泡だけを出す（出現 → 膨らむ → 昇る → 弾ける）
        val lifeMs = 4200f
        val popStart = 3.7f
        val popLen = lifeMs / 1000f - popStart
        for (sm in samples) {
            if (hash01(sm.seed, 11) > 0.5f) continue
            // 「残る」線（砂時計がオフ）：弾けたあと、同じ場所からまた泡が出る（これをくり返す）
            // 「消える」線（砂時計がオン）：1回昇って弾けたら、そのまま線ごと消えていく
            val a = particleAge(ctx, sm.seed, sm.t, lifeMs, relaunch = true)
            if (a < 0f) continue
            val ph = hash01(sm.seed, 3) * TWO_PI
            val rise = a * w * (1.1f + 1.5f * hash01(sm.seed, 5))
            val x = sm.x + sin(a * 2.3f + ph) * w * 0.6f +
                (hash01(sm.seed, 6) - 0.5f) * w * 1.2f * min(1f, a)
            val y = sm.y - rise
            val sizeK = hash01(sm.seed, 7)
            val r0 = w * (0.35f + 1.3f * sizeK * sizeK)
            if (a < popStart) {
                val grow = min(1f, 0.3f + a * 1.8f)
                drawBubble(ctx, x, y, r0 * grow, base, 1f)
            } else {
                drawBubblePop(ctx, x, y, r0, base, ((a - popStart) / popLen).coerceIn(0f, 1f))
            }
        }
    }

    // ------------------------------------------------------------------
    // ほたる（オリジナル）：やわらかく光ってゆっくり明滅する光の粒。
    //   線のまわりでふわふわ漂い、一部は夜空へ飛び去っていく
    // ------------------------------------------------------------------
    private fun drawFireflyDot(ctx: Ctx, x: Float, y: Float, r: Float, base: Int, alpha: Float) {
        if (r < 0.5f || alpha <= 0.01f) return
        val c = ctx.canvas
        val core = lerpColor(base, Color.WHITE, 0.55f)
        softGlow(ctx, x, y, r * 3.6f, base, 0.5f * alpha)
        ctx.fill.color = withAlpha(core, 0.95f * alpha)
        c.drawCircle(x, y, r * 0.7f, ctx.fill)
    }

    /** ほたるの明滅 0.15〜1.0。粒ごとに速さと位相が違う */
    private fun fireflyBlink(nowSec: Double, seed: Int): Float {
        val speed = 1.3 + 1.7 * hash01(seed, 31)
        val s = sin(nowSec * speed + hash01(seed, 32) * 6.28).toFloat()
        val k = ((s + 0.35f) / 1.35f).coerceIn(0f, 1f)
        return 0.15f + 0.85f * k * k
    }

    private fun drawFireflies(ctx: Ctx) {
        val w = ctx.w
        val base = ctx.stroke.color
        val samples = resample(ctx, max(w * 1.6f, 14f * ctx.s), 150L)

        // 1) 軌跡のほたる（描いた形を保ち、その場でふわふわ漂いながら明滅）
        for (sm in samples) {
            val ph = hash01(sm.seed, 1) * TWO_PI
            val age = baseAge(ctx, sm.t)
            val grow = min(1f, 0.2f + age * 1.4f)
            val x = sm.x + sin(ctx.nowSec * 0.9 + ph).toFloat() * w * 0.45f
            val y = sm.y + cos(ctx.nowSec * 1.1 + ph * 1.7f).toFloat() * w * 0.45f
            val r = w * (0.22f + 0.2f * hash01(sm.seed, 2)) * grow
            drawFireflyDot(ctx, x, y, r, base, fireflyBlink(ctx.nowSec, sm.seed))
        }

        // 2) 飛び去るほたる（ふわっと現れ → ゆらゆら昇る → すっと消える）
        val lifeMs = 4600f
        val lifeSec = lifeMs / 1000f
        for (sm in samples) {
            if (hash01(sm.seed, 11) > 0.5f) continue
            val a = particleAge(ctx, sm.seed, sm.t, lifeMs)
            if (a < 0f) continue
            val ph = hash01(sm.seed, 3) * TWO_PI
            val ph2 = hash01(sm.seed, 4) * TWO_PI
            val dir = if (hash01(sm.seed, 6) < 0.5f) -1f else 1f
            val x = sm.x + dir * a * w * 0.55f +
                (sin(a * 1.3f + ph) + 0.4f * sin(a * 2.9f + ph2)) * w * 1.1f
            val y = sm.y - a * w * 0.6f + cos(a * 1.1f + ph2) * w * 0.8f
            val fadeIn = min(1f, a / 0.6f)
            val fadeOut = (lifeSec - a).coerceIn(0f, 1f)
            val r = w * (0.26f + 0.2f * hash01(sm.seed, 7))
            drawFireflyDot(ctx, x, y, r, base, fadeIn * fadeOut * fireflyBlink(ctx.nowSec, sm.seed + 5))
        }
    }

    // ------------------------------------------------------------------
    // 花火（オリジナル）：線は描かず、描いた位置で本物の花火のように開く
    //   1) 白い閃光  2) 外側の大きな輪（尾を引いて、重力でしだれる）
    //   3) 内側の小さな輪（別の色）  4) 遅れて垂れ落ちる金色のきらめき
    //   粒は「白熱 → 色づく → きらきら瞬く → 消える」の順に変化する
    // ------------------------------------------------------------------
    private const val FW_LIFE_MS = 1900f

    private fun smooth01(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 選んだ色のまわりの色（同系色 / 少し色相違い / 淡い色）を花火ごとに作る */
    private fun fireworkColor(base: Int, seed: Int, salt: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(base, hsv)
        val pick = hash01(seed, salt)
        when {
            pick < 0.50f -> Unit
            pick < 0.72f -> hsv[0] = (hsv[0] + 26f) % 360f
            pick < 0.90f -> hsv[0] = (hsv[0] + 334f) % 360f
            else -> hsv[1] = hsv[1] * 0.35f
        }
        hsv[2] = 1f
        return Color.HSVToColor(hsv)
    }

    /** 花火の形：0=丸 / 1=ハート / 2=星 / 3=土星 */
    private const val FW_ROUND = 0
    private const val FW_HEART = 1
    private const val FW_STAR = 2
    private const val FW_SATURN = 3

    /** 土星の粒の数（球 14 粒 + 輪 22 粒）。先頭の 14 粒が惑星、残りが輪 */
    private const val FW_SATURN_COUNT = 36
    private const val FW_SATURN_PLANET_N = 14

    /** j番目の粒が向かう方向（形の輪郭上の点）。out[0]=x, out[1]=y（画面座標、上が負） */
    private fun fwShapeDir(shape: Int, j: Int, count: Int, out: FloatArray) {
        val f = j.toFloat() / count
        when (shape) {
            FW_HEART -> {
                val t = f * TWO_PI
                val s3 = sin(t)
                out[0] = 16f * s3 * s3 * s3 / 16f
                out[1] = -(13f * cos(t) - 5f * cos(2f * t) - 2f * cos(3f * t) - cos(4f * t)) / 16f + 0.1f
            }
            FW_STAR -> {
                // 5つ角の星：頂点（外 1.0 / 内 0.42）を10個とり、辺の上を等間隔にたどる
                val pos = f * 10f
                val i = pos.toInt() % 10
                val k = pos - pos.toInt()
                val a0 = (-PI / 2.0 + i * PI / 5.0).toFloat()
                val a1 = (-PI / 2.0 + (i + 1) * PI / 5.0).toFloat()
                val r0 = if (i % 2 == 0) 1f else 0.42f
                val r1 = if (i % 2 == 0) 0.42f else 1f
                val x0 = cos(a0) * r0
                val y0 = sin(a0) * r0
                val x1 = cos(a1) * r1
                val y1 = sin(a1) * r1
                out[0] = x0 + (x1 - x0) * k
                out[1] = y0 + (y1 - y0) * k
            }
            FW_SATURN -> {
                if (j < FW_SATURN_PLANET_N) {
                    // 惑星本体（小さめの円）
                    val a = j.toFloat() / FW_SATURN_PLANET_N * TWO_PI
                    out[0] = cos(a) * 0.46f
                    out[1] = sin(a) * 0.46f
                } else {
                    // 輪：横に長い楕円を、左上がりに傾ける
                    val ringN = count - FW_SATURN_PLANET_N
                    val a = (j - FW_SATURN_PLANET_N).toFloat() / ringN * TWO_PI
                    val ex = cos(a) * 1.0f
                    val ey = sin(a) * 0.26f
                    val tilt = -0.38f
                    out[0] = ex * cos(tilt) - ey * sin(tilt)
                    out[1] = ex * sin(tilt) + ey * cos(tilt)
                }
            }
            else -> {
                val a = f * TWO_PI
                out[0] = cos(a)
                out[1] = sin(a)
            }
        }
    }

    private fun fwDist(reach: Float, t: Float): Float = reach * (1f - exp(-3.6f * t))

    private fun drawFireRing(
        ctx: Ctx, sm: Sample, a: Float, lifeSec: Float,
        count: Int, reach: Float, headR: Float, trailW: Float, drop: Float,
        col: Int, accent: Int, spin: Float, salt: Int, shape: Int = FW_ROUND
    ) {
        val c = ctx.canvas
        val dir = FloatArray(2)
        val fadeStart = lifeSec * 0.42f
        val fade = if (a < fadeStart) 1f
        else (1f - (a - fadeStart) / (lifeSec - fadeStart)).coerceIn(0f, 1f)
        if (fade <= 0.01f) return
        val warm = smooth01(a / 0.35f)
        val steps = 4
        val dt = 0.032f

        for (j in 0 until count) {
            val ca: Float
            val sa: Float
            val rj: Float
            if (shape == FW_ROUND) {
                val ang = spin + j * (TWO_PI / count) + (hash01(sm.seed, salt + j) - 0.5f) * 0.2f
                rj = reach * (0.86f + 0.28f * hash01(sm.seed, salt + 60 + j))
                ca = cos(ang)
                sa = sin(ang)
            } else {
                // 形の輪郭に沿って整列して広がる（粒の長さはほぼ揃える）
                fwShapeDir(shape, j, count, dir)
                rj = reach * (0.97f + 0.06f * hash01(sm.seed, salt + 60 + j))
                ca = dir[0]
                sa = dir[1]
            }
            val pc = if (shape == FW_SATURN) {
                // 土星：惑星は選んだ色、輪は金色
                lerpColor(Color.WHITE, if (j >= FW_SATURN_PLANET_N) accent else col, warm)
            } else {
                lerpColor(Color.WHITE, if (j % 3 == 0) accent else col, warm)
            }

            // 後半はきらきら瞬く
            val twinkle = if (a > lifeSec * 0.45f)
                0.55f + 0.45f * sin(a * 36f + j * 1.9f)
            else 1f
            val alpha = fade * twinkle

            var x0 = sm.x + ca * fwDist(rj, a)
            var y0 = sm.y + sa * fwDist(rj, a) + drop * a * a
            // 尾（だんだん細く薄く）
            for (k in 1..steps) {
                val t1 = max(0f, a - k * dt)
                val x1 = sm.x + ca * fwDist(rj, t1)
                val y1 = sm.y + sa * fwDist(rj, t1) + drop * t1 * t1
                val q = 1f - k / (steps + 1f)
                ctx.line.color = withAlpha(pc, alpha * 0.75f * q)
                ctx.line.strokeWidth = max(0.8f, trailW * q)
                c.drawLine(x0, y0, x1, y1, ctx.line)
                x0 = x1
                y0 = y1
            }
            // 先頭の光
            val hx = sm.x + ca * fwDist(rj, a)
            val hy = sm.y + sa * fwDist(rj, a) + drop * a * a
            val hr = max(0.8f, headR * (1f - 0.35f * a / lifeSec))
            softGlow(ctx, hx, hy, hr * 2.8f, pc, alpha * 0.5f)
            ctx.fill.color = withAlpha(pc, alpha)
            c.drawCircle(hx, hy, hr, ctx.fill)
            ctx.fill.color = withAlpha(Color.WHITE, alpha * 0.8f)
            c.drawCircle(hx, hy, hr * 0.45f, ctx.fill)
        }
    }

    private fun drawFireworks(ctx: Ctx) {
        val w = ctx.w
        val base = ctx.stroke.color
        val samples = resample(ctx, max(w * 3.4f, 30f * ctx.s), 200L)
        val lifeSec = FW_LIFE_MS / 1000f

        for (sm in samples) {
            val a = particleAge(ctx, sm.seed, sm.t, FW_LIFE_MS, relaunch = true)
            if (a < 0f) continue

            val reach = w * (3.4f + 2.0f * hash01(sm.seed, 30))
            val mainCol = fireworkColor(base, sm.seed, 31)
            val subCol = fireworkColor(base, sm.seed, 32)
            val gold = lerpColor(Color.WHITE, 0xFFFFD27A.toInt(), 0.7f)
            val spin = hash01(sm.seed, 33) * TWO_PI
            // ときどき（約7%ずつ）ハート型・星型・土星型の花火になる
            val pickShape = hash01(sm.seed, 34)
            val shape = when {
                pickShape < 0.02f -> FW_HEART
                pickShape < 0.03f -> FW_STAR
                pickShape < 0.04f -> FW_SATURN
                else -> FW_ROUND
            }

            // 1) 開く瞬間の閃光
            if (a < 0.2f) {
                val k = 1f - a / 0.2f
                softGlow(ctx, sm.x, sm.y, w * (1.0f + 2.2f * (1f - k)) * 1.2f, mainCol, k * 0.55f)
                ctx.fill.color = withAlpha(Color.WHITE, k * 0.95f)
                ctx.canvas.drawCircle(sm.x, sm.y, w * (0.35f + 0.9f * (1f - k)), ctx.fill)
            }

            // 2) 外側の大きな輪
            drawFireRing(
                ctx, sm, a, lifeSec,
                count = when (shape) {
                    FW_ROUND -> 16
                    FW_SATURN -> FW_SATURN_COUNT
                    else -> 30
                },
                reach = if (shape == FW_ROUND) reach else reach * 1.1f,
                headR = w * 0.24f, trailW = w * 0.26f,
                drop = when (shape) {
                    FW_ROUND -> w * 1.5f
                    FW_SATURN -> w * 0.3f   // 形をくずさないよう、しだれは控えめ
                    else -> w * 0.5f
                },
                col = mainCol, accent = gold, spin = spin, salt = 100, shape = shape
            )

            // 3) 内側の小さな輪（少し遅れて、別の色）
            val aIn = a - 0.06f
            if (aIn > 0f && shape == FW_ROUND) {
                drawFireRing(
                    ctx, sm, aIn, lifeSec,
                    count = 9, reach = reach * 0.52f, headR = w * 0.19f, trailW = w * 0.2f, drop = w * 1.0f,
                    col = subCol, accent = Color.WHITE, spin = spin + 0.35f, salt = 200
                )
            }

            // 4) 遅れて垂れ落ちる金色のきらめき（しだれ）
            val aG = a - 0.3f
            if (aG > 0f) {
                val gLife = lifeSec - 0.3f
                val gFade = (1f - aG / gLife).coerceIn(0f, 1f)
                for (j in 0 until 6) {
                    val ang = spin + hash01(sm.seed, 300 + j) * TWO_PI
                    val rj = reach * (0.5f + 0.3f * hash01(sm.seed, 320 + j))
                    val x = sm.x + cos(ang) * fwDist(rj, aG + 0.3f)
                    val y = sm.y + sin(ang) * fwDist(rj, aG + 0.3f) + w * 3.4f * aG * aG
                    val tw = 0.35f + 0.65f * (0.5f + 0.5f * sin(aG * 42f + j * 2.3f))
                    val r = w * 0.15f
                    softGlow(ctx, x, y, r * 3f, gold, gFade * tw * 0.5f)
                    ctx.fill.color = withAlpha(gold, gFade * tw)
                    ctx.canvas.drawCircle(x, y, max(0.7f, r), ctx.fill)
                }
            }
        }
    }
}