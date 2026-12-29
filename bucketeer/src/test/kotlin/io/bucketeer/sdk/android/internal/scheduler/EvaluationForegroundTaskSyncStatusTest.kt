package io.bucketeer.sdk.android.internal.scheduler

import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.bucketeer.sdk.android.BKTConfig
import io.bucketeer.sdk.android.BKTEvaluationSyncStatus
import io.bucketeer.sdk.android.BKTEvaluationSyncStatus.State.FAILING
import io.bucketeer.sdk.android.BKTEvaluationSyncStatus.State.INITIALIZING
import io.bucketeer.sdk.android.BKTEvaluationSyncStatus.State.SYNCED
import io.bucketeer.sdk.android.BKTException
import io.bucketeer.sdk.android.createTestBKTConfig
import io.bucketeer.sdk.android.internal.di.Component
import io.bucketeer.sdk.android.internal.di.ComponentImpl
import io.bucketeer.sdk.android.internal.di.DataModule
import io.bucketeer.sdk.android.internal.di.InteractorModule
import io.bucketeer.sdk.android.internal.evaluation.EvaluationInteractor
import io.bucketeer.sdk.android.internal.evaluation.EvaluationSyncReporter
import io.bucketeer.sdk.android.internal.evaluation.storage.EvaluationStorage
import io.bucketeer.sdk.android.internal.evaluation.storage.EvaluationWriteResult
import io.bucketeer.sdk.android.internal.model.Evaluation
import io.bucketeer.sdk.android.internal.model.Event
import io.bucketeer.sdk.android.internal.model.User
import io.bucketeer.sdk.android.internal.model.response.GetEvaluationsResponse
import io.bucketeer.sdk.android.internal.remote.ApiClient
import io.bucketeer.sdk.android.internal.remote.GetEvaluationsResult
import io.bucketeer.sdk.android.internal.remote.RegisterEventsResult
import io.bucketeer.sdk.android.internal.remote.UserEvaluationCondition
import io.bucketeer.sdk.android.mocks.user1
import io.bucketeer.sdk.android.mocks.user1Evaluations
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * What foreground polling (also the streaming fallback) reports to the sync status: a success at
 * once, after the values are saved, and a failure only when no retry is left.
 *
 * No timing: the fake ApiClient records the status at the start of each poll, which is what the
 * poll before it left.
 */
@RunWith(RobolectricTestRunner::class)
class EvaluationForegroundTaskSyncStatusTest {
  private lateinit var executor: ScheduledExecutorService
  private lateinit var component: ComponentImpl
  private lateinit var task: EvaluationForegroundTask

  private val error1 = BKTException.ServiceUnavailableException("1")
  private val error2 = BKTException.ServiceUnavailableException("2")
  private val error3 = BKTException.ServiceUnavailableException("3")
  private val error4 = BKTException.ServiceUnavailableException("4")

  @Before
  fun setup() {
    executor = Executors.newSingleThreadScheduledExecutor()
  }

  @After
  fun tearDown() {
    task.stop()
    executor.submit { component.dataModule.destroy() }.get(5, TimeUnit.SECONDS)
    executor.shutdownNow()
    component.dataModule.sharedPreferences
      .edit()
      .clear()
      .commit()
  }

  @Test
  fun `a failed poll is reported only when the retries are used up`() {
    val statuses = pollWithTwoRetries(failure(error1), failure(error2), failure(error3), failure(error4))

    // The first poll and its first retry: nothing is reported while a retry is left.
    assertThat(statuses[1]).isEqualTo(statuses[0])
    assertThat(statuses[2]).isEqualTo(statuses[0])
    assertThat(statuses[0].state).isEqualTo(INITIALIZING)
    // The last retry.
    assertThat(statuses[3].state).isEqualTo(FAILING)
    assertThat(statuses[3].lastError?.cause).isSameInstanceAs(error3)
    // The retries start again, so the next failed poll is not reported either.
    assertThat(statuses[4]).isEqualTo(statuses[3])
  }

  @Test
  fun `SYNCED stays while a retry is left`() {
    val statuses = pollWithTwoRetries(success(), failure(error1), failure(error2), failure(error3))

    assertThat(statuses[1].state).isEqualTo(SYNCED)
    assertThat(statuses[2]).isEqualTo(statuses[1])
    assertThat(statuses[3]).isEqualTo(statuses[1])
    assertThat(statuses[4].state).isEqualTo(FAILING)
    assertThat(statuses[4].lastError?.cause).isSameInstanceAs(error3)
  }

  @Test
  fun `a retry that works sets SYNCED and leaves no error`() {
    val statuses = pollWithTwoRetries(failure(error1), success())

    assertThat(statuses[2].state).isEqualTo(SYNCED)
    assertThat(statuses[2].lastError).isNull()
  }

  @Test
  fun `with a pollingInterval too short for retries, every failed poll is reported`() {
    val statuses = pollWithNoRetries(failure(error1), failure(error2))

    assertThat(statuses[1].state).isEqualTo(FAILING)
    assertThat(statuses[1].lastError?.cause).isSameInstanceAs(error1)
    assertThat(statuses[2].state).isEqualTo(FAILING)
    assertThat(statuses[2].lastError?.cause).isSameInstanceAs(error2)
  }

  @Test
  fun `a successful poll sets SYNCED only after the values are saved`() {
    val statusesDuringSave = CopyOnWriteArrayList<BKTEvaluationSyncStatus>()
    val statuses =
      pollWithNoRetries(success()) { save ->
        statusesDuringSave.add(component.evaluationSyncStatusTracker.getStatus())
        save()
      }

    assertThat(statusesDuringSave.first().state).isEqualTo(INITIALIZING)
    assertThat(statuses[1].state).isEqualTo(SYNCED)
  }

  @Test
  fun `a poll whose save fails counts as a failed poll`() {
    val statuses = pollWithNoRetries(success()) { throw IllegalStateException("storage write failed") }

    assertThat(statuses[1].state).isEqualTo(FAILING)
    assertThat(statuses[1].lastError?.cause).hasMessageThat().contains("storage write failed")
    assertThat(statuses[1].lastSyncedAt).isNull()
  }

  @Test
  fun `a successful poll whose save is skipped as stale still sets SYNCED`() {
    val statuses = pollWithNoRetries(success()) { EvaluationWriteResult.SkippedStale }

    assertThat(statuses[1].state).isEqualTo(SYNCED)
  }

  /** The first poll, then up to 2 retries. */
  private fun pollWithTwoRetries(vararg results: GetEvaluationsResult): List<BKTEvaluationSyncStatus> =
    poll(results.toList(), pollingInterval = 100, retryPollingInterval = 20)

  /** The pollingInterval is not longer than the retry interval, so a failed poll is not retried. */
  private fun pollWithNoRetries(
    vararg results: GetEvaluationsResult,
    onSave: (save: () -> EvaluationWriteResult) -> EvaluationWriteResult = { it() },
  ): List<BKTEvaluationSyncStatus> = poll(results.toList(), pollingInterval = 20, retryPollingInterval = 100, onSave = onSave)

  /**
   * Polls once per result. Returns the status before the first poll at index 0, and the status the
   * n-th poll left at index n.
   */
  private fun poll(
    results: List<GetEvaluationsResult>,
    pollingInterval: Long,
    retryPollingInterval: Long,
    onSave: (save: () -> EvaluationWriteResult) -> EvaluationWriteResult = { it() },
  ): List<BKTEvaluationSyncStatus> {
    val config =
      createTestBKTConfig(
        apiKey = "api_key_value",
        apiEndpoint = "https://example.invalid",
        featureTag = "feature_tag_value",
        pollingInterval = pollingInterval,
      )
    val apiClient = ScriptedApiClient(results) { component.evaluationSyncStatusTracker.getStatus() }
    component =
      ComponentImpl(
        dataModule = ApiClientDataModule(config, apiClient),
        interactorModule = InteractorModule(mainHandler = Handler(Looper.getMainLooper())),
      )
    task =
      EvaluationForegroundTask(
        component.withStorage(SaveHookStorage(component.dataModule.evaluationStorage, onSave)),
        executor,
        retryPollingInterval = retryPollingInterval,
        maxRetryCount = 2,
      )

    task.start()

    assertThat(apiClient.awaitAllResultsHandled()).isTrue()
    return apiClient.statuses.take(results.size + 1)
  }

  /** The same component, but its evaluation interactor saves to [storage]. */
  private fun ComponentImpl.withStorage(storage: EvaluationStorage): Component {
    val interactor =
      EvaluationInteractor(
        apiClient = dataModule.apiClient,
        evaluationStorage = storage,
        idGenerator = dataModule.idGenerator,
        featureTag = config.featureTag,
        mainHandler = Handler(Looper.getMainLooper()),
        syncReporter = evaluationSyncStatusTracker as EvaluationSyncReporter,
      )
    return object : Component by this {
      override val evaluationInteractor = interactor
    }
  }

  private fun failure(error: BKTException) = GetEvaluationsResult.Failure(error, featureTag = "feature_tag_value")

  private fun success() =
    GetEvaluationsResult.Success(
      value =
        GetEvaluationsResponse(
          evaluations = user1Evaluations,
          userEvaluationsId = "user_evaluations_id_value",
        ),
      seconds = 0.1,
      sizeByte = 1,
      featureTag = "feature_tag_value",
    )
}

/**
 * Answers the n-th poll with the n-th result, then repeats the last one. Records the status at the
 * start of each poll. The poll after the last result shows what that result left.
 */
private class ScriptedApiClient(
  private val results: List<GetEvaluationsResult>,
  private val readStatus: () -> BKTEvaluationSyncStatus,
) : ApiClient {
  val statuses = CopyOnWriteArrayList<BKTEvaluationSyncStatus>()
  private val allResultsHandled = CountDownLatch(results.size + 1)

  override fun getEvaluations(
    user: User,
    userEvaluationsId: String,
    timeoutMillis: Long?,
    condition: UserEvaluationCondition,
  ): GetEvaluationsResult {
    statuses.add(readStatus())
    allResultsHandled.countDown()
    return results.getOrElse(statuses.size - 1) { results.last() }
  }

  override fun registerEvents(events: List<Event>): RegisterEventsResult =
    RegisterEventsResult.Failure(BKTException.ServiceUnavailableException("not used in this test"))

  fun awaitAllResultsHandled(): Boolean = allResultsHandled.await(5, TimeUnit.SECONDS)
}

private class ApiClientDataModule(
  config: BKTConfig,
  override val apiClient: ApiClient,
) : DataModule(ApplicationProvider.getApplicationContext(), user1, config, inMemoryDB = true)

/** The real storage, but each save goes through [onSave]. */
private class SaveHookStorage(
  private val delegate: EvaluationStorage,
  private val onSave: (save: () -> EvaluationWriteResult) -> EvaluationWriteResult,
) : EvaluationStorage by delegate {
  override fun deleteAllAndInsert(
    evaluationsId: String,
    evaluations: List<Evaluation>,
    evaluatedAt: String,
  ): EvaluationWriteResult = onSave { delegate.deleteAllAndInsert(evaluationsId, evaluations, evaluatedAt) }

  override fun update(
    evaluationsId: String,
    evaluations: List<Evaluation>,
    archivedFeatureIds: List<String>,
    evaluatedAt: String,
  ): EvaluationWriteResult = onSave { delegate.update(evaluationsId, evaluations, archivedFeatureIds, evaluatedAt) }
}
