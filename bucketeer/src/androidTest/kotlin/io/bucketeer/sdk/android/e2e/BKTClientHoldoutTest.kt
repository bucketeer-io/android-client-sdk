package io.bucketeer.sdk.android.e2e

import android.content.Context
import androidx.test.annotation.UiThreadTest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import io.bucketeer.sdk.android.BKTClient
import io.bucketeer.sdk.android.BKTClientImpl
import io.bucketeer.sdk.android.BKTConfig
import io.bucketeer.sdk.android.BKTEvaluationDetails
import io.bucketeer.sdk.android.BKTUser
import io.bucketeer.sdk.android.internal.Constants
import io.bucketeer.sdk.android.internal.database.OpenHelperCallback
import io.bucketeer.sdk.android.internal.di.ComponentImpl
import io.bucketeer.sdk.android.internal.model.EventData
import io.bucketeer.sdk.android.internal.model.Reason
import io.bucketeer.sdk.android.internal.model.ReasonType
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BKTClientHoldoutTest {
  private lateinit var context: Context
  private lateinit var config: BKTConfig
  private lateinit var user: BKTUser

  @Before
  @UiThreadTest
  fun setup() {
    context = ApplicationProvider.getApplicationContext()

    config =
      BKTConfig
        .builder()
        .apiKey(E2EArguments.apiKey)
        .apiEndpoint(E2EArguments.apiEndpoint)
        .featureTag(FEATURE_TAG)
        .appVersion("1.2.3")
        .build()

    user =
      BKTUser
        .builder()
        .id(HOLDOUT_USER_ID)
        .build()

    val result = BKTClient.initialize(context, config, user).get()
    assertThat(result).isNull()
  }

  @After
  @UiThreadTest
  fun tearDown() {
    BKTClient.destroy()
    context.deleteDatabase(OpenHelperCallback.FILE_NAME)
    context
      .getSharedPreferences(Constants.PREFERENCES_NAME, Context.MODE_PRIVATE)
      .edit()
      .clear()
      .commit()
  }

  @Test
  fun stringVariationDetails_holdout() {
    val client = BKTClient.getInstance() as BKTClientImpl

    assertThat(client.stringVariationDetails(FEATURE_ID_HOLDOUT, defaultValue = "default"))
      .isEqualTo(
        BKTEvaluationDetails(
          featureId = FEATURE_ID_HOLDOUT,
          featureVersion = 3,
          userId = HOLDOUT_USER_ID,
          variationId = "d4814587-1b20-4dee-b156-ce1582c9001a",
          variationName = "Variation 2",
          variationValue = "variation-2",
          reason = BKTEvaluationDetails.Reason.HOLDOUT,
        ),
      )

    val eventDao = (client.component as ComponentImpl).dataModule.eventSQLDao

    Thread.sleep(2000)
    val evaluationEvents = eventDao.getEvents().mapNotNull { it.event as? EventData.EvaluationEvent }
    assertThat(evaluationEvents).hasSize(1)
    assertThat(evaluationEvents[0].reason)
      .isEqualTo(Reason(type = ReasonType.HOLDOUT, ruleId = "", holdoutGroupId = HOLDOUT_GROUP_ID))

    val result = client.flush().get()
    assertThat(result).isNull()
    assertThat(eventDao.getEvents()).isEmpty()
  }
}
