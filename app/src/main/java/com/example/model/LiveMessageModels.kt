package com.example.model

import androidx.annotation.StringRes
import com.example.R

/**
 * ペンの種類。並び順＝画面の左からの表示順。
 * グロー / グラデーション / スパークル / ハート / 雪 に、
 * パーティクル・花火・シャボン玉・ほたるなどを加えた構成です。
 *
 * tailMs = 描き終わった後もエフェクトが動き続ける（粒が消えるまでの）時間。
 */
enum class PenType(
    @StringRes val nameRes: Int,
    @StringRes val descriptionRes: Int,
    val tailMs: Long
) {
    NEON(R.string.pen_neon_name, R.string.pen_neon_desc, 600L),
    GRADIENT(R.string.pen_gradient_name, R.string.pen_gradient_desc, 900L),
    SPARKLE(R.string.pen_sparkle_name, R.string.pen_sparkle_desc, 3500L),
    PUFFY(R.string.pen_puffy_name, R.string.pen_puffy_desc, 600L),
    GAL_NEON(R.string.pen_gal_neon_name, R.string.pen_gal_neon_desc, 1200L),
    NIKUKYU(R.string.pen_nikukyu_name, R.string.pen_nikukyu_desc, 800L),
    PARTICLE(R.string.pen_particle_name, R.string.pen_particle_desc, 3600L),
    HEARTS(R.string.pen_hearts_name, R.string.pen_hearts_desc, 5000L),
    SNOW(R.string.pen_snow_name, R.string.pen_snow_desc, 3400L),
    FIREWORKS(R.string.pen_fireworks_name, R.string.pen_fireworks_desc, 2000L),
    BUBBLES(R.string.pen_bubbles_name, R.string.pen_bubbles_desc, 4400L),
    FIREFLY(R.string.pen_firefly_name, R.string.pen_firefly_desc, 4700L)
}

/** グラデーションペン用のプリセット（開始・中間・終了の3色） */
data class GradientPreset(
    @StringRes val nameRes: Int,
    val colors: List<Int>
)

object GradientPresets {
    val all: List<GradientPreset> = listOf(
        GradientPreset(R.string.name_sunset, listOf(0xFFFF512F.toInt(), 0xFFF9A03F.toInt(), 0xFFFFE259.toInt())),
        GradientPreset(R.string.name_ocean, listOf(0xFF00C6FF.toInt(), 0xFF0072FF.toInt(), 0xFF7F00FF.toInt())),
        GradientPreset(R.string.name_candy, listOf(0xFFFF2A85.toInt(), 0xFFFF7EB3.toInt(), 0xFFFFC3E0.toInt())),
        GradientPreset(R.string.name_forest, listOf(0xFF11998E.toInt(), 0xFF38EF7D.toInt(), 0xFFD4FC79.toInt())),
        GradientPreset(R.string.name_aurora, listOf(0xFF00F0FF.toInt(), 0xFF9D00FF.toInt(), 0xFFFF2A85.toInt())),
        GradientPreset(R.string.name_gold, listOf(0xFFF7971E.toInt(), 0xFFFFD200.toInt(), 0xFFFFF6B7.toInt())),
        GradientPreset(R.string.name_midnight, listOf(0xFF4776E6.toInt(), 0xFF8E54E9.toInt(), 0xFFE0C3FC.toInt()))
    )
}

data class StrokePoint(
    val x: Float,          // キャンバス幅に対する 0..1 の相対座標
    val y: Float,          // キャンバス高さに対する 0..1 の相対座標
    val timestampMs: Long, // 録画タイムライン上の時刻（無操作の待ち時間は圧縮済み）
    val pressure: Float = 1.0f
)

data class LiveStroke(
    val id: String = java.util.UUID.randomUUID().toString(),
    val penType: PenType,
    val color: Int, // ARGB Int
    val strokeWidth: Float, // 幅380pxのキャンバスを基準にした太さ（実際の描画時にキャンバス幅へ比例拡大）
    val points: List<StrokePoint>,
    val gradientColors: List<Int> = emptyList(),
    /** この線だけ「時間が経つとゆっくり消える」。false = ずっと残る（線ごとに選べる） */
    val fadeOut: Boolean = false
)

/** 録画・再生まわりの共通タイミング定義 */
object LiveTiming {
    /** 録画・動画切り取り・書き出しの最大の長さ（30 秒） */
    const val MAX_RECORD_MS = 30000L

    /** 動画切り取り・録画上限の初期の長さ（デフォルト 15 秒） */
    const val DEFAULT_VIDEO_CLIP_MS = 15000L

    /** 録画・動画切り取りの秒数プリセット（自動停止の選択肢） */
    val RECORD_LIMIT_PRESETS_SEC: List<Int> = listOf(3, 5, 10, 15, 20, 30)

    /** ストローク間の待ち時間はこの長さまで圧縮（無駄な空白を再生しない） */
    const val IDLE_GAP_MS = 350L

    /** 太さの基準になるキャンバス幅(px) */
    const val REF_WIDTH_PX = 380f

    /** 最後まで再生したあと、ループする前に止める時間 */
    const val LOOP_HOLD_MS = 800L

    /** 最短の再生時間 */
    const val MIN_TOTAL_MS = 1500L

    /** 「時間で消える」設定がオンのとき：描き終わってから消え始めるまで / 消えきるまでの時間 */
    const val FADE_HOLD_MS = 1500L
    const val FADE_MS = 3000L
}

/**
 * 「ずっと残る」花火は、消えたあとに同じ場所で打ち上げ直す。
 * 花火の寿命（1900ms）の 2 回分を、録画の後ろの余韻として確保する。
 */
const val FIREWORKS_RELAUNCH_TAIL_MS = 3800L

/**
 * 「ずっと残る」シャボン玉は、弾けたあとも同じ場所から泡が出続ける。
 * 泡の寿命（4200ms）の 2 回分を、録画の後ろの余韻として確保する。
 */
const val BUBBLES_RELAUNCH_TAIL_MS = 8400L

/** ストローク全体の録画時間 */
fun List<LiveStroke>.recordedDurationMs(): Long {
    var maxT = 0L
    for (s in this) {
        for (p in s.points) {
            if (p.timestampMs > maxT) maxT = p.timestampMs
        }
    }
    return maxT
}

/**
 * 録画時間 + エフェクトの余韻（粒が消えるまで）を合わせた総再生時間。
 * 「消える」線（stroke.fadeOut）があれば、その線が消えきるまでの時間も余韻に含める。
 * 「残る」花火・シャボン玉は消えたあとも出し直すので、その分の余韻を長めにとる。
 *
 * fadeOut 引数は以前の「全体の設定」の名残で、今は使わない（線ごとの stroke.fadeOut で決まる）。
 */
@Suppress("UNUSED_PARAMETER")
fun List<LiveStroke>.totalDurationMs(fadeOut: Boolean = false, minTotalMs: Long = 0L): Long {
    if (isEmpty()) return maxOf(LiveTiming.MIN_TOTAL_MS, minTotalMs)
    var tail = 0L
    for (s in this) {
        var t = s.penType.tailMs
        if (s.fadeOut) {
            t = maxOf(t, LiveTiming.FADE_HOLD_MS + LiveTiming.FADE_MS)
        } else if (s.penType == PenType.FIREWORKS) {
            t = maxOf(t, FIREWORKS_RELAUNCH_TAIL_MS)
        } else if (s.penType == PenType.BUBBLES) {
            t = maxOf(t, BUBBLES_RELAUNCH_TAIL_MS)
        }
        if (t > tail) tail = t
    }
    return (recordedDurationMs() + tail)
        .coerceAtLeast(LiveTiming.MIN_TOTAL_MS)
        .coerceAtLeast(minTotalMs)
}

/**
 * 時刻 t までに描かれた点だけを返す（点は時刻の昇順に並んでいる前提）。
 * filter { } と違って新しいリストを作らない（subList の view）ので、毎フレーム呼んでも軽い。
 */
fun List<StrokePoint>.visibleUpTo(t: Long): List<StrokePoint> {
    if (isEmpty() || first().timestampMs > t) return emptyList()
    if (last().timestampMs <= t) return this
    var lo = 0
    var hi = size - 1   // first().ts <= t < last().ts なので答えは 0..size-2
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (this[mid].timestampMs <= t) lo = mid else hi = mid - 1
    }
    return subList(0, lo + 1)
}

enum class CanvasAspectRatio(
    @StringRes val labelRes: Int,
    val shortLabel: String,
    val ratio: Float,
    val widthWeight: Float,
    val heightWeight: Float
) {
    SQUARE_1_1(R.string.ratio_square, "1:1", 1.0f, 1f, 1f),
    PORTRAIT_9_16(R.string.ratio_story, "9:16", 9f / 16f, 9f, 16f),
    LANDSCAPE_16_9(R.string.ratio_landscape, "16:9", 16f / 9f, 16f, 9f),
    STANDARD_4_3(R.string.ratio_standard, "4:3", 4f / 3f, 4f, 3f)
}

sealed interface BackgroundOption {
    @get:StringRes
    val nameRes: Int

    data class Solid(
        val colorInt: Int,
        override val nameRes: Int
    ) : BackgroundOption

    data class Gradient(
        val colorsInt: List<Int>,
        override val nameRes: Int
    ) : BackgroundOption

    data class PresetDrawable(
        val resId: Int,
        override val nameRes: Int
    ) : BackgroundOption

    data class UserPhoto(
        val uriString: String,
        override val nameRes: Int = R.string.bg_my_photo
    ) : BackgroundOption

    /**
     * 動画背景。長い動画から「使う範囲」だけを切り出して使う。
     *  durationMs    … 元の動画の全体の長さ
     *  clipStartMs   … 使う範囲の開始位置（元の動画の中での時刻）
     *  clipLengthMs  … 使う範囲の長さ（0 = 先頭からデフォルト15秒）
     * 編集・プレビュー・書き出しの時刻 0 が、元動画の clipStartMs にあたる。
     */
    data class UserVideo(
        val uriString: String,
        val durationMs: Long = 0L,
        override val nameRes: Int = R.string.bg_my_video,
        val clipStartMs: Long = 0L,
        val clipLengthMs: Long = 0L
    ) : BackgroundOption {
        val effectiveClipLengthMs: Long
            get() {
                val whole = durationMs.coerceAtLeast(1000L)
                val len = if (clipLengthMs > 0L) clipLengthMs else minOf(whole, LiveTiming.DEFAULT_VIDEO_CLIP_MS)
                return len.coerceIn(500L, LiveTiming.MAX_RECORD_MS)
            }
    }
}

data class SavedMessage(
    val id: String,
    val filePath: String,
    val thumbnailPath: String?,
    val createdAt: Long,
    val durationMs: Long,
    val strokeCount: Int
)

/** この背景のときの録画の上限。動画背景なら「使う範囲の長さ」、それ以外は30秒 */
fun BackgroundOption.maxRecordMs(): Long =
    if (this is BackgroundOption.UserVideo) effectiveClipLengthMs else LiveTiming.MAX_RECORD_MS

/** 書き出しの最短の長さ。動画背景なら、選んだ範囲を最後まで使う */
fun BackgroundOption.minTotalMs(): Long =
    if (this is BackgroundOption.UserVideo) effectiveClipLengthMs else 0L

/** 動画を取り込んだ直後に「秒数 → 範囲」を選んでもらうための一時データ */
data class PendingVideo(
    val uriString: String,
    val durationMs: Long,          // 元動画の全体の長さ
    val size: Pair<Int, Int>?,     // 向き補正済みの幅×高さ
    val initialStartMs: Long,
    val initialLengthMs: Long,
    val minLengthMs: Long,         // 既に描いた線があるとき、それより短くはできない
    val isReedit: Boolean = false  // 取り込み済みの動画の範囲を選び直すとき true
)