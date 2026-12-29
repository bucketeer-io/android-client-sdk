package io.bucketeer.sdk.android.internal.scheduler

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.bucketeer.sdk.android.BKTClient
import io.bucketeer.sdk.android.BKTClientImpl
import io.bucketeer.sdk.android.BKTConfig
import io.bucketeer.sdk.android.BKTEvaluationSyncStatus.State.FAILING
import io.bucketeer.sdk.android.BKTEvaluationSyncStatus.State.SYNCED
import io.bucketeer.sdk.android.BKTException
import io.bucketeer.sdk.android.createTestBKTConfig
import io.bucketeer.sdk.android.internal.di.DataModule
import io.bucketeer.sdk.android.internal.model.response.ErrorResponse
import io.bucketeer.sdk.android.internal.model.response.GetEvaluationsResponse
import io.bucketeer.sdk.android.internal.user.toBKTUser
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
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val BACKGROUND_POLL_ACTION = "background_poll"

@RunWith(RobolectricTestRunner::class)
class EvaluationBackgroundTaskTest {
  private lateinit var server: MockWebServer

  private lateinit var config: BKTConfig

  private lateinit var context: Context

  private val fetchCount = AtomicInteger()

  @Before
  fun setup() {
    server = MockWebServer()

    config =
      createTestBKTConfig(
        apiKey = "api_key_value",
        apiEndpoint = server.url("").toString(),
        featureTag = "feature_tag_value",
      )

    context = ApplicationProvider.getApplicationContext()
  }

  @After
  fun tearDown() {
    server.shutdown()
    BKTClient.destroy()
  }

  @Test
  fun start() {
    BKTClient.initialize(context, config, user1.toBKTUser())

    val scheduler = EvaluationBackgroundTask.Scheduler(context, TimeUnit.MINUTES.toMillis(2))
    scheduler.start()

    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val shadow = shadowOf(alarmManager)

    assertThat(shadow.scheduledAlarms).hasSize(1)
    val alarm = shadow.scheduledAlarms.first()

    assertThat(alarm.type).isEqualTo(AlarmManager.ELAPSED_REALTIME)
    assertThat(alarm.interval).isEqualTo(TimeUnit.MINUTES.toMillis(2))
  }

  @Test
  fun `start - should cancel previous task`() {
    BKTClient.initialize(context, config, user1.toBKTUser())

    val scheduler1 = EvaluationBackgroundTask.Scheduler(context, TimeUnit.MINUTES.toMillis(2))
    val scheduler2 = EvaluationBackgroundTask.Scheduler(context, TimeUnit.MINUTES.toMillis(3))

    scheduler1.start()
    scheduler2.start()

    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val shadow = shadowOf(alarmManager)

    assertThat(shadow.scheduledAlarms).hasSize(1)
    val alarm = shadow.scheduledAlarms.first()

    assertThat(alarm.type).isEqualTo(AlarmManager.ELAPSED_REALTIME)
    assertThat(alarm.interval).isEqualTo(TimeUnit.MINUTES.toMillis(3))
  }

  @Test
  fun stop() {
    BKTClient.initialize(context, config, user1.toBKTUser())

    val scheduler = EvaluationBackgroundTask.Scheduler(context, TimeUnit.MINUTES.toMillis(2))
    scheduler.start()

    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val shadow = shadowOf(alarmManager)

    assertThat(shadow.scheduledAlarms).hasSize(1)

    scheduler.stop()

    assertThat(shadow.scheduledAlarms).isEmpty()
  }

  @Test
  fun `every failed background poll gives FAILING with its own error, because it has no retries`() {
    val client = initializeWithSuccess()

    respondToFetches(503)
    pollInBackground(client)
    val first = client.evaluationSyncStatus()
    respondToFetches(500)
    pollInBackground(client)
    val second = client.evaluationSyncStatus()

    assertThat(first.state).isEqualTo(FAILING)
    assertThat(first.lastError?.cause).isInstanceOf(BKTException.ServiceUnavailableException::class.java)
    assertThat(second.state).isEqualTo(FAILING)
    assertThat(second.lastError?.cause).isInstanceOf(BKTException.InternalServerErrorException::class.java)
  }

  @Test
  fun `a successful background poll gives SYNCED`() {
    val client = initializeWithSuccess()
    respondToFetches(503)
    pollInBackground(client)
    assertThat(client.evaluationSyncStatus().state).isEqualTo(FAILING)

    respondToFetches(200)
    pollInBackground(client)

    assertThat(client.evaluationSyncStatus().state).isEqualTo(SYNCED)
  }

  private fun initializeWithSuccess(): BKTClientImpl {
    respondToFetches(200)
    assertThat(BKTClient.initialize(context, config, user1.toBKTUser()).get(5, TimeUnit.SECONDS)).isNull()
    return BKTClient.getInstance() as BKTClientImpl
  }

  /**
   * Runs the receiver that the alarm runs, and waits for the poll it starts.
   *
   * No export flag: it protects from other apps, and a unit test has none.
   */
  @SuppressLint("UnspecifiedRegisterReceiverFlag")
  private fun pollInBackground(client: BKTClientImpl) {
    val fetchesBefore = fetchCount.get()
    val receiver = EvaluationBackgroundTask()
    // Registered here because unit tests do not load the receivers of the SDK manifest.
    context.registerReceiver(receiver, IntentFilter(BACKGROUND_POLL_ACTION))
    context.sendBroadcast(Intent(BACKGROUND_POLL_ACTION))
    shadowOf(Looper.getMainLooper()).idle()
    context.unregisterReceiver(receiver)
    // The SDK executor has one thread, so this runs after the poll.
    client.executor.submit {}.get(5, TimeUnit.SECONDS)
    assertThat(fetchCount.get()).isEqualTo(fetchesBefore + 1)
  }

  /** From now on, every evaluations request gets [code]. Event requests always work. */
  private fun respondToFetches(code: Int) {
    val moshi = DataModule.createMoshi()
    val body =
      if (code == 200) {
        moshi
          .adapter(GetEvaluationsResponse::class.java)
          .toJson(GetEvaluationsResponse(evaluations = user1Evaluations, userEvaluationsId = "user_evaluations_id_value"))
      } else {
        moshi
          .adapter(ErrorResponse::class.java)
          .toJson(ErrorResponse(ErrorResponse.ErrorDetail(code = code, message = "$code error")))
      }
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          if (request.path?.endsWith("get_evaluations") != true) {
            return MockResponse().setResponseCode(200).setBody("{}")
          }
          fetchCount.incrementAndGet()
          return MockResponse().setResponseCode(code).setBody(body)
        }
      }
  }
}
