package com.golfcam.app.data

import androidx.media3.common.Player
import com.golfcam.app.data.settings.CameraEndpoint
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CameraAlignmentControllerTest {
    private val endpoints = mapOf(
        CameraRole.FACE to CameraEndpoint("http://192.168.1.21:8080"),
        CameraRole.DTL to CameraEndpoint("http://golfcam2.local:8080/")
    )
    private val rotations = mapOf(CameraRole.FACE to 90, CameraRole.DTL to 270)

    @Test
    fun `Face-On and DTL players start independently`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)
        controller.resume()

        val face = factory.latest(CameraRole.FACE)
        val dtl = factory.latest(CameraRole.DTL)
        face.emit(LivePreviewStatus.ERROR, "face failed")
        dtl.emit(LivePreviewStatus.LIVE)

        assertEquals(LivePreviewStatus.ERROR, controller.state.value.face.status)
        assertEquals(LivePreviewStatus.LIVE, controller.state.value.dtl.status)
        assertFalse(dtl.released)
    }

    @Test
    fun `repeated resume does not create duplicate players`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)

        repeat(5) { controller.resume() }

        assertEquals(1, factory.count(CameraRole.FACE))
        assertEquals(1, factory.count(CameraRole.DTL))
    }

    @Test
    fun `pause releases both players and resume recreates both`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)
        controller.resume()
        val original = factory.sessions.toList()

        controller.pause()

        assertTrue(original.all { it.session.released })
        assertEquals(AlignmentRunState.PREVIEW_PAUSED, controller.state.value.runState)

        controller.resume()
        assertEquals(2, factory.count(CameraRole.FACE))
        assertEquals(2, factory.count(CameraRole.DTL))
    }

    @Test
    fun `navigation away releases players and prevents reconnect`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)
        controller.resume()
        val original = factory.sessions.toList()

        val stopping = async { controller.stopAndAwait() }
        advanceTimeBy(101)
        stopping.await()
        controller.resume()

        assertTrue(original.all { it.session.released })
        assertEquals(2, factory.sessions.size)
        assertEquals(AlignmentRunState.READY_TO_EXIT, controller.state.value.runState)
    }

    @Test
    fun `app background releases and foreground reconnects`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)
        controller.resume()
        val original = factory.sessions.toList()

        controller.setLifecycleActive(false)
        assertTrue(original.all { it.session.released })

        controller.setLifecycleActive(true)
        assertEquals(2, factory.count(CameraRole.FACE))
        assertEquals(2, factory.count(CameraRole.DTL))
    }

    @Test
    fun `user pause prevents foreground automatic reconnect`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)
        controller.resume()
        controller.pause()
        controller.setLifecycleActive(false)
        controller.setLifecycleActive(true)

        assertEquals(1, factory.count(CameraRole.FACE))
        assertEquals(1, factory.count(CameraRole.DTL))
    }

    @Test
    fun `Ready to Record releases both players`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)
        controller.resume()

        val stopping = async { controller.stopAndAwait() }
        advanceTimeBy(101)
        stopping.await()

        assertTrue(factory.sessions.all { it.session.released })
        assertEquals(LivePreviewStatus.IDLE, controller.state.value.face.status)
        assertEquals(LivePreviewStatus.IDLE, controller.state.value.dtl.status)
    }

    @Test
    fun `automatic reconnect is bounded per failed stream`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory)
        controller.resume()

        factory.latest(CameraRole.FACE).emit(LivePreviewStatus.UNAVAILABLE, "offline")
        advanceTimeBy(501)
        runCurrent()
        assertEquals(2, factory.count(CameraRole.FACE))

        factory.latest(CameraRole.FACE).emit(LivePreviewStatus.ERROR, "lost")
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(3, factory.count(CameraRole.FACE))

        factory.latest(CameraRole.FACE).emit(LivePreviewStatus.ERROR, "still lost")
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(3, factory.count(CameraRole.FACE))
        assertEquals(1, factory.count(CameraRole.DTL))
    }

    @Test
    fun `Demo mode creates two non RTSP looping sources`() = runTest {
        val factory = FakeLivePreviewFactory()
        val controller = controller(factory, demoMode = true)
        controller.resume()

        assertTrue(factory.sessions.all { it.source is LivePreviewSource.Demo })
        assertEquals(2, factory.sessions.size)
    }

    @Test
    fun `record preparation waits for release gate`() = runTest {
        var clock = 1_000L
        var waited = 0L
        val gate = PreviewReleaseGate(
            releaseDelayMs = 700,
            monotonicMillis = { clock },
            delayFunction = { waited += it; clock += it }
        )
        gate.markPreviewStopped()
        clock += 100

        gate.awaitReleased()

        assertEquals(600L, waited)
    }

    @Test
    fun `default release gate covers MediaMTX ten second on-demand shutdown`() = runTest {
        var clock = 5_000L
        var waited = 0L
        val gate = PreviewReleaseGate(
            monotonicMillis = { clock },
            delayFunction = { waited += it; clock += it }
        )
        gate.markPreviewStopped()

        gate.awaitReleased()

        assertEquals(11_000L, waited)
    }

    private fun kotlinx.coroutines.test.TestScope.controller(
        factory: FakeLivePreviewFactory,
        demoMode: Boolean = false
    ) = CameraAlignmentController(
        scope = this,
        sessionFactory = factory,
        endpoints = endpoints,
        rotations = rotations,
        demoMode = demoMode,
        releaseGate = PreviewReleaseGate(
            releaseDelayMs = 0,
            monotonicMillis = { testScheduler.currentTime },
            delayFunction = {}
        ),
        delayFunction = { kotlinx.coroutines.delay(it) }
    )
}

private data class CreatedSession(
    val role: CameraRole,
    val source: LivePreviewSource,
    val session: FakeLivePreviewSession
)

private class FakeLivePreviewFactory : LivePreviewSessionFactory {
    val sessions = mutableListOf<CreatedSession>()

    override fun create(role: CameraRole, source: LivePreviewSource): LivePreviewSession {
        return FakeLivePreviewSession().also { sessions += CreatedSession(role, source, it) }
    }

    fun latest(role: CameraRole) = sessions.last { it.role == role }.session
    fun count(role: CameraRole) = sessions.count { it.role == role }
}

private class FakeLivePreviewSession : LivePreviewSession {
    override val player: Player? = null
    private var listener: LivePreviewListener? = null
    var released = false
        private set

    override fun start(listener: LivePreviewListener) {
        this.listener = listener
        listener.onState(LivePreviewStatus.CONNECTING, "Connecting...")
    }

    override fun release() {
        released = true
        listener = null
    }

    fun emit(status: LivePreviewStatus, message: String? = null) {
        listener?.onState(status, message)
    }
}
