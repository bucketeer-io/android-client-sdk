package io.bucketeer.sdk.android.internal.scheduler

import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.bucketeer.sdk.android.createTestBKTConfig
import io.bucketeer.sdk.android.internal.di.ComponentImpl
import io.bucketeer.sdk.android.internal.di.DataModule
import io.bucketeer.sdk.android.internal.di.InteractorModule
import io.bucketeer.sdk.android.internal.model.response.ErrorResponse
import io.bucketeer.sdk.android.internal.model.response.GetEvaluationsResponse
import io.bucketeer.sdk.android.internal.remote.measureTimeMillisWithResult
import io.bucketeer.sdk.android.mocks.user1
import io.bucketeer.sdk.android.mocks.user1Evaluations
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app returns while a retry is running. start() (main thread) and the retry's result (executor)
 * then both set the timer. The test forces the bad order:
 *
 * 1. The first poll fails, so a retry is pending.
 * 2. The retry is sent, and the server holds its answer.
 * 3. start() sees the pending retry and picks the retry interval.
 * 4. Right before start() sets the timer, the retry succeeds and sets the normal interval.
 * 5. start() sets its timer.
 *
 * If step 4 can run in the middle of start(), polling stays at the retry interval, or two timers
 * run at once. The test thread plays the main thread.
 */
@RunWith(RobolectricTestRunner::class)
class EvaluationForegroundTaskRaceTest {
  private lateinit var server: MockWebServer
  private lateinit var component: ComponentImpl
  private lateinit var realExecutor: ScheduledExecutorService

  // The server holds its answer to the retry until this opens.
  private val retryMayFinish = CountDownLatch(1)

  @Before
  fun setup() {
    server = MockWebServer()
    val config =
      createTestBKTConfig(
        apiKey = "api_key_value",
        apiEndpoint = server.url("").toString(),
        featureTag = "feature_tag_value",
        pollingInterval = 1000,
        appVersion = "1.2.3",
      )
    component =
      ComponentImpl(
        dataModule =
          DataModule(
            application = ApplicationProvider.getApplicationContext(),
            config = config,
            user = user1,
            inMemoryDB = true,
          ),
        interactorModule = InteractorModule(mainHandler = Handler(Looper.getMainLooper())),
      )
    realExecutor = Executors.newSingleThreadScheduledExecutor()

    val moshi = component.dataModule.moshi
    val error =
      moshi
        .adapter(ErrorResponse::class.java)
        .toJson(ErrorResponse(ErrorResponse.ErrorDetail(500, "500 error")))
    val success =
      moshi
        .adapter(GetEvaluationsResponse::class.java)
        .toJson(GetEvaluationsResponse(evaluations = user1Evaluations, userEvaluationsId = "id"))
    val requests = AtomicInteger()
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val number = requests.incrementAndGet()
          if (number == 1) return MockResponse().setResponseCode(500).setBody(error)
          if (number == 2) retryMayFinish.await(5, TimeUnit.SECONDS)
          return MockResponse().setResponseCode(200).setBody(success)
        }
      }
  }

  @After
  fun tearDown() {
    retryMayFinish.countDown()
    realExecutor.submit { component.dataModule.destroy() }
    // Also ends a timer that the task lost track of.
    realExecutor.shutdown()
    server.shutdown()
  }

  /** Lets the running retry finish right before start() sets the new timer. */
  private inner class PausingExecutor : ScheduledExecutorService by realExecutor {
    private val testThread = Thread.currentThread()

    // Test thread only.
    var pauseNextStart = false

    override fun scheduleWithFixedDelay(
      command: Runnable,
      initialDelay: Long,
      delay: Long,
      unit: TimeUnit,
    ): ScheduledFuture<*> {
      if (Thread.currentThread() === testThread && pauseNextStart) {
        pauseNextStart = false
        retryMayFinish.countDown()
        try {
          // Polls run on this single thread: this returns once the retry has set its own timer.
          realExecutor.submit {}.get(1, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
          // Expected when start() and the retry can't mix: the retry's result waits until start() ends.
        }
      }
      return realExecutor.scheduleWithFixedDelay(command, initialDelay, delay, unit)
    }
  }

  @Test
  fun `retry - should back to normal interval when the running retry succeeds during start`() {
    val executor = PausingExecutor()
    val task = EvaluationForegroundTask(component, executor, retryPollingInterval = 300, maxRetryCount = 3)
    task.start()
    assertThat(server.takeRequest(2, TimeUnit.SECONDS)).isNotNull()
    // The retry is now running: the server has its request and holds the answer.
    assertThat(server.takeRequest(2, TimeUnit.SECONDS)).isNotNull()

    task.stop()
    executor.pauseNextStart = true
    task.start()
    retryMayFinish.countDown()

    // The first poll after the return may still come early.
    assertThat(server.takeRequest(2, TimeUnit.SECONDS)).isNotNull()

    // Then only the normal interval, from one timer.
    repeat(2) {
      val (time, request) = measureTimeMillisWithResult { server.takeRequest(2, TimeUnit.SECONDS) }
      assertThat(request).isNotNull()
      assertThat(time).isAtLeast(990L)
    }
    task.stop()
  }
}
