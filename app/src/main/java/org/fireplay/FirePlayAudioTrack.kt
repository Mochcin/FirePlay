package org.fireplay

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.util.Log

/** Blocking PCM output used on Android versions before AAudio (API 26). */
object FirePlayAudioTrack {
    private const val TAG = "FirePlay-audio"
    private var track: AudioTrack? = null

    @JvmStatic
    fun required(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O

    @JvmStatic
    @Synchronized
    fun initialize(): Boolean {
        if (!required()) return false
        if (track?.state == AudioTrack.STATE_INITIALIZED) return true

        val minBytes = AudioTrack.getMinBufferSize(
            44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBytes <= 0) {
            Log.e(TAG, "AudioTrack min buffer query failed: $minBytes")
            return false
        }
        val bufferBytes = maxOf(minBytes * 4, 44100 / 2 * 2 * 2)
        val output = AudioTrack(
            AudioManager.STREAM_MUSIC,
            44100,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes,
            AudioTrack.MODE_STREAM
        )
        if (output.state != AudioTrack.STATE_INITIALIZED) {
            Log.e(TAG, "AudioTrack initialization failed, state=${output.state}")
            output.release()
            return false
        }
        output.play()
        track = output
        Log.i(TAG, "AudioTrack opened: 44100 Hz stereo, buffer=$bufferBytes")
        return true
    }

    @JvmStatic
    @Synchronized
    fun write(pcm: ByteArray, length: Int): Int {
        val output = track ?: return AudioTrack.ERROR_INVALID_OPERATION
        return output.write(pcm, 0, length)
    }

    @JvmStatic
    @Synchronized
    fun shutdown() {
        track?.let {
            try {
                it.pause()
                it.flush()
                it.stop()
            } catch (_: IllegalStateException) {
            }
            it.release()
        }
        track = null
    }
}
