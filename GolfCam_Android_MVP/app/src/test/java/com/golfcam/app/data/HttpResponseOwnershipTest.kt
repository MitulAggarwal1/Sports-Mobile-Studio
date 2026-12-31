package com.golfcam.app.data

import com.golfcam.app.data.settings.GolfCamSettings
import com.golfcam.app.domain.CameraRole
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory

class HttpResponseOwnershipTest {
    @Test
    fun latestSupportsLegacyAndCurrentKeysAndClosesTheBody() = runTest {
        for ((json, expected) in listOf(
            """{"available":true}""" to true,
            """{"latestAvailable":true}""" to true,
            """{"latestAvailable":false,"available":true}""" to false,
            """{"latestAvailable":null,"available":true}""" to true,
            """{"available":false}""" to false,
            "{}" to false
        )) {
            val body = TrackingBody(json.encodeToByteArray())
            val result = cameraClient(responseClient(200, body)).latest()
            assertTrue(result.successful && result.body?.latestAvailable == expected)
            assertTrue(body.closed)
        }
    }

    @Test
    fun latestPreservesMissingFileStatus() = runTest {
        val body = TrackingBody("""{"available":false}""".encodeToByteArray())
        val result = cameraClient(responseClient(404, body)).latest()
        assertTrue(result.code == 404 && result.body == null && body.closed)
    }

    @Test
    fun successfulJsonResponseBodyIsClosed() = runTest {
        val body = TrackingBody(
            """{"apiVersion":"1.0","hostname":"golfcam1","ok":true,"role":"face"}"""
                .encodeToByteArray()
        )
        val client = cameraClient(responseClient(200, body))

        val result = client.health()

        assertTrue(result.body?.ok == true)
        assertTrue(body.closed)
    }

    @Test
    fun nonSuccessfulJsonErrorBodyIsClosed() = runTest {
        val body = TrackingBody("service unavailable".encodeToByteArray())
        val client = cameraClient(responseClient(503, body))

        val result = client.status()

        assertTrue(result.code == 503)
        assertTrue(result.errorBody == "service unavailable")
        assertTrue(body.closed)
    }

    @Test
    fun downloadResponseBodyIsClosedAfterSuccess() = runTest {
        val body = TrackingBody(ByteArray(120_000))
        val client = cameraClient(responseClient(200, body))
        val target = File(createTempDirectory("golfcam-close-success").toFile(), "face.part")

        val result = client.downloadLatest(target, CameraRole.FACE, 1)

        assertTrue(result.bytesWritten == 120_000L)
        assertTrue(body.closed)
    }

    @Test
    fun downloadResponseBodyIsClosedAfterReadException() = runTest {
        val body = TrackingBody(ByteArray(120_000), failDuringRead = true)
        val client = cameraClient(responseClient(200, body))
        val target = File(createTempDirectory("golfcam-close-failure").toFile(), "face.part")

        val error = runCatching {
            client.downloadLatest(target, CameraRole.FACE, 1)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IOException)
        assertTrue(body.closed)
    }

    @Test
    fun transientIOExceptionRetriesCloseEveryResponseAndSuccessIsNotRepeated() = runBlocking {
        val (faceClient, faceDownloads) = routingClient("face", transientFailures = 3)
        val (dtlClient, dtlDownloads) = routingClient("dtl", transientFailures = 0)
        val repository = RestCameraRepository(
            capturesRoot = createTempDirectory("golfcam-real-retry").toFile(),
            settings = GolfCamSettings(),
            clientFactory = RestCameraClientFactory { baseUrl ->
                when (baseUrl) {
                    GolfCamSettings.DEFAULT_FACE_URL -> faceClient
                    GolfCamSettings.DEFAULT_DTL_URL -> dtlClient
                    else -> error("Unexpected test camera endpoint")
                }
            },
            pollIntervalMs = 1,
            delayFunction = {},
            captureIdProvider = { "ownership-retry" },
            logger = NOOP_LOGGER
        )

        repository.startRecording()
        repository.stopRecording()

        assertTrue(faceDownloads.size == 4)
        assertTrue(faceDownloads.all { it.closed })
        assertTrue(dtlDownloads.size == 1)
        assertTrue(dtlDownloads.single().closed)
    }

    private fun cameraClient(okHttpClient: OkHttpClient): RetrofitCameraClient {
        val baseUrl = "http://192.168.1.21:8080"
        val api = Retrofit.Builder()
            .baseUrl("$baseUrl/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(golfCamMoshi))
            .build()
            .create(CameraApi::class.java)
        return RetrofitCameraClient(api, okHttpClient, baseUrl, NOOP_LOGGER)
    }

    private fun responseClient(code: Int, body: ResponseBody): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "Error")
                    .body(body)
                    .build()
            })
            .build()
    }

    private fun routingClient(
        role: String,
        transientFailures: Int
    ): Pair<RetrofitCameraClient, MutableList<TrackingBody>> {
        val downloadBodies = mutableListOf<TrackingBody>()
        var downloadCount = 0
        var cameraState = "ready"
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val path = chain.request().url.encodedPath
                val code: Int
                val body: TrackingBody
                when (path) {
                    "/health" -> {
                        code = 200
                        body = TrackingBody(
                            """{"apiVersion":"1.0","hostname":"golfcam","ok":true,"role":"$role"}"""
                                .encodeToByteArray()
                        )
                    }
                    "/status" -> {
                        code = 200
                        body = TrackingBody(
                            """{"role":"$role","state":"$cameraState","latestAvailable":${cameraState == "ready"},"recordingStartedAt":1000.0}"""
                                .encodeToByteArray()
                        )
                    }
                    "/record/start" -> {
                        cameraState = "recording"
                        code = 202
                        body = TrackingBody("""{"accepted":true}""".encodeToByteArray())
                    }
                    "/record/stop" -> {
                        cameraState = "ready"
                        code = 202
                        body = TrackingBody("""{"accepted":true}""".encodeToByteArray())
                    }
                    "/download/latest" -> {
                        code = 200
                        downloadCount++
                        body = TrackingBody(
                            ByteArray(120_000),
                            failDuringRead = downloadCount <= transientFailures
                        )
                        downloadBodies += body
                    }
                    else -> error("Unexpected test path $path")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("test")
                    .body(body)
                    .build()
            })
            .build()
        return cameraClient(okHttpClient) to downloadBodies
    }

    private class TrackingBody(
        bytes: ByteArray,
        private val failDuringRead: Boolean = false
    ) : ResponseBody() {
        @Volatile var closed = false
        private val expectedLength = bytes.size.toLong()
        private val bufferedSource: BufferedSource

        init {
            val delegate: Source = Buffer().write(bytes)
            bufferedSource = object : ForwardingSource(delegate) {
                private var failed = false

                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (failDuringRead && !failed) {
                        failed = true
                        throw IOException("connection reset")
                    }
                    return super.read(sink, byteCount)
                }

                override fun close() {
                    closed = true
                    super.close()
                }
            }.buffer()
        }

        override fun contentType(): MediaType? = null
        override fun contentLength(): Long = expectedLength
        override fun source(): BufferedSource = bufferedSource
    }

    private companion object {
        val NOOP_LOGGER = object : CameraLogger {
            override fun debug(message: String) = Unit
            override fun error(message: String, error: Throwable) = Unit
        }
    }
}
