package com.example.ui

import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.widget.VideoView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.abs

/**
 * 「タイムラインの位置」にぴったり合わせて動く動画背景。
 *
 *  positionMs … 使う範囲の先頭を 0 とした、いま見せたい時刻（編集のタイムライン / プレビューの再生位置）
 *  playing    … true の間は動画を再生（線を描いている間・再生中）。false のときは止めて、その位置の絵を出す
 *
 * 動画が勝手にループして線とズレることがないように、動画は常に positionMs に追従させる。
 * 止めているときは SEEK_CLOSEST で「その時刻ちょうど」のコマを出すので、
 * タイムラインを動かしながら「この瞬間に線を出したい」を探せる。
 */
@Composable
fun SyncedVideoBackground(
    uriString: String,
    clipStartMs: Long,
    clipLengthMs: Long,
    positionMs: Long,
    playing: Boolean,
    modifier: Modifier = Modifier,
    speed: Float = 1f   // 再生速度（プレビューの 0.5x〜2x に合わせる）
) {
    val holder = remember(uriString) { VideoSyncHolder() }
    // 準備完了のたびに +1（アプリを閉じて戻したときなど、プレーヤーが作り直されても再同期できるように）
    var preparedCount by remember(uriString) { mutableStateOf(0) }

    AndroidView(
        factory = { ctx ->
            VideoView(ctx).apply {
                holder.view = this
                setVideoURI(Uri.parse(uriString))
                setOnPreparedListener { mp ->
                    mp.isLooping = false
                    mp.setVolume(0f, 0f) // 音は出さない
                    mp.setOnSeekCompleteListener { holder.onSeekDone() }
                    holder.attach(mp)
                    preparedCount += 1
                }
                setOnErrorListener { _, _, _ -> true }
            }
        },
        modifier = modifier
    )

    DisposableEffect(holder) {
        onDispose {
            holder.release()
        }
    }

    val endAbsMs = clipStartMs + clipLengthMs
    val desiredAbsMs = clipStartMs + positionMs.coerceIn(0L, clipLengthMs)
    LaunchedEffect(preparedCount, playing, desiredAbsMs, endAbsMs, speed) {
        if (preparedCount > 0) holder.sync(playing, desiredAbsMs, endAbsMs, speed)
    }
}

private class VideoSyncHolder {
    var view: VideoView? = null
    var mp: MediaPlayer? = null
    private var seeking = false
    private var pendingMs = -1L
    private var released = false

    /** シーク中に次のシークが来たら、最新の 1 件だけ覚えておいて、終わってから実行する */
    fun seek(targetMs: Long) {
        val player = mp ?: return
        if (released) return
        if (seeking) {
            pendingMs = targetMs
            return
        }
        seeking = true
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                player.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST)
            } else {
                player.seekTo(targetMs.toInt())
            }
        } catch (e: Exception) {
            seeking = false
        }
    }

    /** プレーヤーが（作り直されて）新しくなったとき、古い状態を捨てる */
    fun attach(player: MediaPlayer) {
        mp = player
        seeking = false
        pendingMs = -1L
        appliedSpeed = 1f
    }

    fun onSeekDone() {
        seeking = false
        val p = pendingMs
        if (p >= 0L) {
            pendingMs = -1L
            seek(p)
        }
    }

    private var appliedSpeed = 1f

    /** 再生中だけ速度を変える（止まっているプレーヤーに速度を設定すると勝手に再生が始まる端末があるため） */
    private fun applySpeed(speed: Float) {
        val player = mp ?: return
        if (abs(speed - appliedSpeed) < 0.01f) return
        try {
            player.playbackParams = player.playbackParams.setSpeed(speed)
            appliedSpeed = speed
        } catch (e: Exception) {
            // 速度変更に対応していない動画。等速のまま、ズレたら合わせ直す
        }
    }

    fun sync(playing: Boolean, desiredAbsMs: Long, endAbsMs: Long, speed: Float) {
        val v = view ?: return
        if (released || mp == null) return
        try {
            if (!playing || desiredAbsMs >= endAbsMs) {
                // 止める：その時刻のコマを出す（範囲の終わりでは最後のコマで止める）
                if (v.isPlaying) v.pause()
                seek(desiredAbsMs.coerceAtMost(endAbsMs - 1L).coerceAtLeast(0L))
            } else {
                if (!v.isPlaying) {
                    seek(desiredAbsMs)
                    v.start()
                    applySpeed(speed)
                } else if (abs(v.currentPosition - desiredAbsMs) > DRIFT_LIMIT_MS) {
                    seek(desiredAbsMs) // ズレたら、タイムラインの位置に合わせ直す
                } else {
                    applySpeed(speed)
                }
            }
        } catch (e: Exception) {
            // 動画が準備できていない・破棄された直後など。次の同期でやり直す
        }
    }

    fun release() {
        released = true
        try { view?.stopPlayback() } catch (_: Exception) { }
        mp = null
        view = null
    }

    private companion object {
        const val DRIFT_LIMIT_MS = 450L
    }
}
