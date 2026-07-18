package com.golfcam.app.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.golfcam.app.domain.CameraRole
import java.net.URI
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

private const val RTSP_PREVIEW_PORT = 8554
private const val RTSP_PREVIEW_PATH = "/preview"
const val DEMO_PREVIEW_URI =
    "https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4"

fun controlUrlToRtspPreviewUrl(controlBaseUrl: String): String {
    val control = URI(controlBaseUrl.trim())
    require(control.scheme.equals("http", true) || control.scheme.equals("https", true)) {
        "Camera control URL must use HTTP"
    }
    require(!control.host.isNullOrBlank()) { "Camera control URL has no host" }
    return URI(
        "rtsp",
        control.userInfo,
        control.host,
        RTSP_PREVIEW_PORT,
        RTSP_PREVIEW_PATH,
        null,
        null
    ).toASCIIString()
}

enum class LivePreviewStatus {
    IDLE,
    CONNECTING,
    BUFFERING,
    LIVE,
    PAUSED,
    STALLED,
    UNAVAILABLE,
    ERROR
}

sealed interface LivePreviewSource {
    data class Rtsp(val url: String) : LivePreviewSource
    data class Demo(val uri: String = DEMO_PREVIEW_URI) : LivePreviewSource
}

fun interface LivePreviewListener {
    fun onState(status: LivePreviewStatus, message: String?)
}

interface LivePreviewSession {
    val player: Player?
    fun start(listener: LivePreviewListener)
    fun release()
}

fun interface LivePreviewSessionFactory {
    fun create(role: CameraRole, source: LivePreviewSource): LivePreviewSession
}

@OptIn(UnstableApi::class)
class Media3LivePreviewSessionFactory(context: Context) : LivePreviewSessionFactory {
    private val appContext = context.applicationContext

    override fun create(role: CameraRole, source: LivePreviewSource): LivePreviewSession =
        Media3LivePreviewSession(appContext, source)
}

@OptIn(UnstableApi::class)
private class Media3LivePreviewSession(
    context: Context,
    private val source: LivePreviewSource
) : LivePreviewSession {
    private val handler = Handler(Looper.getMainLooper())
    private var released = false
    private var listener: LivePreviewListener? = null
    private var lastPosition = C.TIME_UNSET
    private var unchangedChecks = 0
    private var firstFrameRendered = false

    override val player: ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    250,
                    1_000,
                    100,
                    250
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        )
        .build().apply {
            volume = 0f
            playWhenReady = true
            repeatMode = if (source is LivePreviewSource.Demo) {
                Player.REPEAT_MODE_ONE
            } else Player.REPEAT_MODE_OFF
        }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> emit(LivePreviewStatus.BUFFERING, "Buffering...")
                Player.STATE_READY -> {
                    if (firstFrameRendered || source is LivePreviewSource.Demo) {
                        emit(LivePreviewStatus.LIVE, null)
                    }
                }
                Player.STATE_ENDED -> emit(LivePreviewStatus.UNAVAILABLE, "Preview ended")
            }
        }

        override fun onRenderedFirstFrame() {
            firstFrameRendered = true
            lastPosition = player.currentPosition
            unchangedChecks = 0
            emit(LivePreviewStatus.LIVE, null)
        }

        override fun onPlayerError(error: PlaybackException) {
            val unavailable = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            emit(
                if (unavailable) LivePreviewStatus.UNAVAILABLE else LivePreviewStatus.ERROR,
                error.message ?: if (unavailable) "Preview unavailable" else "RTSP playback failed"
            )
        }
    }

    private val stallCheck = object : Runnable {
        override fun run() {
            if (released) return
            if (player.isPlaying && firstFrameRendered) {
                val current = player.currentPosition
                if (current == lastPosition) unchangedChecks++ else unchangedChecks = 0
                lastPosition = current
                if (unchangedChecks >= 5) {
                    emit(LivePreviewStatus.STALLED, "Preview stalled")
                }
            } else {
                unchangedChecks = 0
            }
            handler.postDelayed(this, 1_000)
        }
    }

    override fun start(listener: LivePreviewListener) {
        check(!released) { "A released preview session cannot be restarted" }
        this.listener = listener
        player.addListener(playerListener)
        emit(LivePreviewStatus.CONNECTING, "Connecting...")
        when (source) {
            is LivePreviewSource.Rtsp -> {
                val mediaSource = RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setSocketFactory(MediaMtxSdpSocketFactory())
                    .createMediaSource(MediaItem.fromUri(Uri.parse(source.url)))
                player.setMediaSource(mediaSource)
            }
            is LivePreviewSource.Demo -> player.setMediaItem(MediaItem.fromUri(source.uri))
        }
        player.prepare()
        player.playWhenReady = true
        handler.postDelayed(stallCheck, 1_000)
    }

    override fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        player.removeListener(playerListener)
        player.stop()
        player.clearVideoSurface()
        player.release()
        listener = null
    }

    private fun emit(status: LivePreviewStatus, message: String?) {
        if (!released) listener?.onState(status, message)
    }
}

/**
 * MediaMTX can preserve a publisher SDP containing `s= ` (a blank session name).
 * Media3 rejects that line although other RTSP clients tolerate it. This wrapper
 * changes only the first exact `s= \r\n` sequence to `s=x\r\n`; the byte count is
 * unchanged and all subsequent RTSP/RTP bytes pass through untouched.
 */
internal class MediaMtxSdpSocketFactory(
    private val delegate: SocketFactory = SocketFactory.getDefault()
) : SocketFactory() {
    override fun createSocket(): Socket = SdpNormalizingSocket(delegate.createSocket())
    override fun createSocket(host: String, port: Int): Socket =
        SdpNormalizingSocket(delegate.createSocket(host, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        SdpNormalizingSocket(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress, port: Int): Socket =
        SdpNormalizingSocket(delegate.createSocket(host, port))
    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int
    ): Socket = SdpNormalizingSocket(delegate.createSocket(address, port, localAddress, localPort))
}

private class SdpNormalizingSocket(private val delegate: Socket) : Socket() {
    private val normalizedInput by lazy { MediaMtxSdpInputStream(delegate.getInputStream()) }

    override fun connect(endpoint: SocketAddress?) = delegate.connect(endpoint)
    override fun connect(endpoint: SocketAddress?, timeout: Int) = delegate.connect(endpoint, timeout)
    override fun bind(bindpoint: SocketAddress?) = delegate.bind(bindpoint)
    override fun getInputStream(): InputStream = normalizedInput
    override fun getOutputStream(): OutputStream = delegate.getOutputStream()
    override fun close() = delegate.close()
    override fun shutdownInput() = delegate.shutdownInput()
    override fun shutdownOutput() = delegate.shutdownOutput()
    override fun isConnected(): Boolean = delegate.isConnected
    override fun isBound(): Boolean = delegate.isBound
    override fun isClosed(): Boolean = delegate.isClosed
    override fun isInputShutdown(): Boolean = delegate.isInputShutdown
    override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown
    override fun getInetAddress(): InetAddress? = delegate.inetAddress
    override fun getLocalAddress(): InetAddress = delegate.localAddress
    override fun getPort(): Int = delegate.port
    override fun getLocalPort(): Int = delegate.localPort
    override fun getRemoteSocketAddress(): SocketAddress? = delegate.remoteSocketAddress
    override fun getLocalSocketAddress(): SocketAddress? = delegate.localSocketAddress
    override fun setSoTimeout(timeout: Int) { delegate.soTimeout = timeout }
    override fun getSoTimeout(): Int = delegate.soTimeout
    override fun setTcpNoDelay(on: Boolean) { delegate.tcpNoDelay = on }
    override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay
    override fun setKeepAlive(on: Boolean) { delegate.keepAlive = on }
    override fun getKeepAlive(): Boolean = delegate.keepAlive
    override fun setReuseAddress(on: Boolean) { delegate.reuseAddress = on }
    override fun getReuseAddress(): Boolean = delegate.reuseAddress
    override fun setReceiveBufferSize(size: Int) { delegate.receiveBufferSize = size }
    override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize
    override fun setSendBufferSize(size: Int) { delegate.sendBufferSize = size }
    override fun getSendBufferSize(): Int = delegate.sendBufferSize
    override fun setTrafficClass(tc: Int) { delegate.trafficClass = tc }
    override fun getTrafficClass(): Int = delegate.trafficClass
}

internal class MediaMtxSdpInputStream(input: InputStream) : InputStream() {
    private val source = PushbackInputStream(input, 4)
    private var repaired = false
    private var pending = ByteArray(0)
    private var pendingIndex = 0

    override fun read(): Int {
        if (pendingIndex < pending.size) return pending[pendingIndex++].toInt() and 0xff
        val first = source.read()
        if (repaired || first != 's'.code) return first
        val lookahead = ByteArray(4)
        var count = 0
        while (count < lookahead.size) {
            val next = source.read()
            if (next == -1) break
            lookahead[count++] = next.toByte()
        }
        if (count == 4 && lookahead.contentEquals(byteArrayOf('='.code.toByte(), ' '.code.toByte(), 13, 10))) {
            repaired = true
            pending = byteArrayOf('='.code.toByte(), 'x'.code.toByte(), 13, 10)
            pendingIndex = 0
        } else if (count > 0) {
            source.unread(lookahead, 0, count)
        }
        return first
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val first = read()
        if (first == -1) return -1
        buffer[offset] = first.toByte()
        var written = 1
        while (written < length && (pendingIndex < pending.size || source.available() > 0)) {
            val next = read()
            if (next == -1) break
            buffer[offset + written++] = next.toByte()
        }
        return written
    }

    override fun available(): Int = (pending.size - pendingIndex) + source.available()
    override fun close() = source.close()
}
