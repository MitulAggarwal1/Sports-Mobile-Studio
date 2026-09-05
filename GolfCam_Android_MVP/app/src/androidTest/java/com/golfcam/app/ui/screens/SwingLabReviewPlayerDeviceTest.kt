package com.golfcam.app.ui.screens

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.golfcam.app.data.swing.SwingLabPreview
import com.golfcam.app.data.swing.SwingLabReviewCameraRole
import com.golfcam.app.data.swing.SwingLabReviewPreviewMode
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwingLabReviewPlayerDeviceTest {
    @Test
    fun sameSourceDifferentCandidateReloadsClipAndReachesReady() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val configuredPath = InstrumentationRegistry.getArguments()
            .getString("golfcamSourcePath")
        val source = configuredPath?.let(::File) ?: newestCapture(context.filesDir)
        require(source?.isFile == true) {
            "Provide -e golfcamSourcePath <face.mp4>, or download a GolfCam capture first"
        }
        val controller = onMain {
            SwingLabReviewPlayerController(
                context,
                SwingLabReviewCameraRole.FACE_ON
            ) { }
        }

        try {
            onMain {
                controller.loadCandidate(request(source, 0, 0.0, 1.0))
            }
            assertTrue(waitUntilReady(controller))
            val firstPlayer = onMain { controller.player }
            assertEquals(0L, onMain {
                controller.player!!.currentMediaItem!!.clippingConfiguration.startPositionMs
            })

            onMain {
                controller.loadCandidate(request(source, 1, 2.0, 3.0))
            }
            assertTrue(waitUntilReady(controller))
            val secondPlayer = onMain { controller.player }

            assertNotSame(firstPlayer, secondPlayer)
            assertEquals(2_000L, onMain {
                controller.player!!.currentMediaItem!!.clippingConfiguration.startPositionMs
            })
            assertTrue(onMain { controller.player!!.currentPosition < 1_100L })
        } finally {
            onMain { controller.release("instrumentation_test_complete") }
        }
    }

    private fun request(
        source: File,
        candidateIndex: Int,
        startSeconds: Double,
        endSeconds: Double
    ) = SwingLabPlayerRequest(
        captureId = "physical-test",
        preview = SwingLabPreview(
            candidateIndex = candidateIndex,
            localPath = source.absolutePath,
            startSeconds = startSeconds,
            endSeconds = endSeconds,
            stableId = "physical-test|$candidateIndex|$startSeconds|$endSeconds",
            available = true
        ),
        identity = "physical-test|$candidateIndex|$startSeconds|$endSeconds|FACE_ON",
        mode = SwingLabReviewPreviewMode.FACE_ON,
        role = SwingLabReviewCameraRole.FACE_ON
    )

    private fun waitUntilReady(controller: SwingLabReviewPlayerController): Boolean {
        repeat(100) {
            if (onMain { controller.player?.playbackState == Player.STATE_READY }) return true
            SystemClock.sleep(50)
        }
        return false
    }

    private fun newestCapture(filesDir: File): File? =
        File(filesDir, "captures").listFiles().orEmpty()
            .map { File(it, "face.mp4") }
            .filter(File::isFile)
            .maxByOrNull(File::lastModified)

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            result.set(runCatching(block))
        }
        return result.get().getOrThrow()
    }
}
