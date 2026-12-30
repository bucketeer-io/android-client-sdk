package io.bucketeer.sdk.android.internal.remote

import com.google.common.truth.Truth.assertThat
import com.squareup.moshi.Moshi
import io.bucketeer.sdk.android.BuildConfig
import io.bucketeer.sdk.android.internal.di.DataModule
import io.bucketeer.sdk.android.internal.model.SourceId
import io.bucketeer.sdk.android.internal.model.response.GetEvaluationsResponse
import io.bucketeer.sdk.android.internal.model.response.RegisterEventsResponse
import io.bucketeer.sdk.android.mocks.evaluationEvent1
import io.bucketeer.sdk.android.mocks.user1
import io.bucketeer.sdk.android.mocks.user1Evaluations
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

/**
 * Each request must release its connection when it ends. If it doesn't, OkHttp logs
 * "A connection to ... was leaked. Did you forget to close a response body?".
 *
 * The responses have no Content-Length: with one, OkHttp can release the connection
 * without the response being closed, and the tests would pass even with the leak.
 */
@RunWith(RobolectricTestRunner::class)
internal class ApiClientImplConnectionReleaseTest {
  private lateinit var server: MockWebServer
  private lateinit var client: ApiClientImpl
  private lateinit var moshi: Moshi

  @Before
  fun setup() {
    server = MockWebServer()
    moshi = DataModule.createMoshi()
    client =
      ApiClientImpl(
        apiEndpoint = server.url("").toString(),
        apiKey = "api_key_value",
        featureTag = "feature_tag_value",
        moshi = moshi,
        sourceId = SourceId.ANDROID,
        sdkVersion = BuildConfig.SDK_VERSION,
      )
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  @Test
  fun `getEvaluations - releases the connection after a success`() {
    enqueueTwice(
      moshi
        .adapter(GetEvaluationsResponse::class.java)
        .toJson(GetEvaluationsResponse(evaluations = user1Evaluations, userEvaluationsId = "user_evaluation_id")),
    )

    assertThat(getEvaluations()).isInstanceOf(GetEvaluationsResult.Success::class.java)
    getEvaluations()

    assertSecondRequestReusedConnection()
  }

  @Test
  fun `getEvaluations - releases the connection when the body is not valid JSON`() {
    enqueueTwice("<html></html>")

    assertThat(getEvaluations()).isInstanceOf(GetEvaluationsResult.Failure::class.java)
    getEvaluations()

    assertSecondRequestReusedConnection()
  }

  @Test
  fun `registerEvents - releases the connection after a success`() {
    enqueueTwice(
      moshi
        .adapter(RegisterEventsResponse::class.java)
        .toJson(RegisterEventsResponse(errors = emptyMap())),
    )

    assertThat(registerEvents()).isInstanceOf(RegisterEventsResult.Success::class.java)
    registerEvents()

    assertSecondRequestReusedConnection()
  }

  @Test
  fun `registerEvents - releases the connection when the body is not valid JSON`() {
    enqueueTwice("<html></html>")

    assertThat(registerEvents()).isInstanceOf(RegisterEventsResult.Failure::class.java)
    registerEvents()

    assertSecondRequestReusedConnection()
  }

  private fun getEvaluations(): GetEvaluationsResult =
    client.getEvaluations(
      user = user1,
      userEvaluationsId = "user_evaluation_id",
      condition =
        UserEvaluationCondition(
          evaluatedAt = "1690799200",
          userAttributesUpdated = true,
        ),
    )

  private fun registerEvents(): RegisterEventsResult = client.registerEvents(events = listOf(evaluationEvent1))

  // A chunked body is sent without a Content-Length header.
  private fun enqueueTwice(body: String) {
    repeat(2) {
      server.enqueue(MockResponse().setResponseCode(200).setChunkedBody(body, 1024))
    }
  }

  // sequenceNumber is the position of the request on its connection. 0 for the second request
  // means it needed a new connection, because the first one was not released.
  private fun assertSecondRequestReusedConnection() {
    assertThat(server.takeRequest(2, TimeUnit.SECONDS)!!.sequenceNumber).isEqualTo(0)
    assertThat(server.takeRequest(2, TimeUnit.SECONDS)!!.sequenceNumber).isEqualTo(1)
  }
}
