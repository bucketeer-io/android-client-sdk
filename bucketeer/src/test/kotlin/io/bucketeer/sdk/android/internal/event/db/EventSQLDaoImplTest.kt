package io.bucketeer.sdk.android.internal.event.db

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.squareup.moshi.Moshi
import io.bucketeer.sdk.android.internal.Constants
import io.bucketeer.sdk.android.internal.database.OpenHelperCallback
import io.bucketeer.sdk.android.internal.database.createDatabase
import io.bucketeer.sdk.android.internal.di.DataModule
import io.bucketeer.sdk.android.internal.event.EventEntity
import io.bucketeer.sdk.android.internal.model.Event
import io.bucketeer.sdk.android.internal.model.EventData
import io.bucketeer.sdk.android.internal.model.EventType
import io.bucketeer.sdk.android.internal.model.Reason
import io.bucketeer.sdk.android.internal.model.ReasonType
import io.bucketeer.sdk.android.internal.model.SourceId
import io.bucketeer.sdk.android.internal.model.User
import io.bucketeer.sdk.android.mocks.evaluationEvent1
import io.bucketeer.sdk.android.mocks.evaluationEvent2
import io.bucketeer.sdk.android.mocks.goalEvent1
import io.bucketeer.sdk.android.mocks.latencyMetricsEvent1
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EventSQLDaoImplTest {
  private lateinit var dao: EventSQLDaoImpl
  private lateinit var openHelper: SupportSQLiteOpenHelper
  private lateinit var moshi: Moshi
  private lateinit var sharedPreferences: SharedPreferences

  @Before
  fun setup() {
    moshi = DataModule.createMoshi()
    val context: Context = ApplicationProvider.getApplicationContext()
    sharedPreferences =
      context.getSharedPreferences(
        Constants.PREFERENCES_NAME,
        Context.MODE_PRIVATE,
      )
    openHelper = createDatabase(context, OpenHelperCallback.FILE_NAME, sharedPreferences)

    dao = EventSQLDaoImpl(openHelper, moshi)
  }

  @After
  fun tearDown() {
    openHelper.close()
  }

  @Test
  fun `addEvent - goal`() {
    dao.addEvent(goalEvent1)

    val actual = dao.getEvents()

    assertThat(actual).hasSize(1)
    assertThat(actual[0]).isEqualTo(goalEvent1)
  }

  @Test
  fun `addEvent - evaluation`() {
    dao.addEvent(evaluationEvent1)

    val actual = dao.getEvents()

    assertThat(actual).hasSize(1)
    assertThat(actual[0]).isEqualTo(evaluationEvent1)
  }

  @Test
  fun `addEvent - metrics`() {
    dao.addEvent(latencyMetricsEvent1)

    val actual = dao.getEvents()

    assertThat(actual).hasSize(1)
    assertThat(actual[0]).isEqualTo(latencyMetricsEvent1)
  }

  @Test
  fun addEvents() {
    dao.addEvents(listOf(evaluationEvent1, goalEvent1, latencyMetricsEvent1, evaluationEvent2))

    val actual = dao.getEvents()

    assertThat(actual).hasSize(4)
    assertThat(actual).containsExactly(
      evaluationEvent1,
      goalEvent1,
      latencyMetricsEvent1,
      evaluationEvent2,
    )
  }

  @Test
  fun `delete - all`() {
    val target = listOf(evaluationEvent1, goalEvent1, latencyMetricsEvent1, evaluationEvent2)
    dao.addEvents(target)

    val ids = target.map { it.id }

    dao.delete(ids)

    val actual = dao.getEvents()

    assertThat(actual).isEmpty()
  }

  @Test
  fun `delete - some items`() {
    val target = listOf(evaluationEvent1, goalEvent1, latencyMetricsEvent1, evaluationEvent2)
    dao.addEvents(target)

    val ids = listOf(evaluationEvent1.id, latencyMetricsEvent1.id)

    dao.delete(ids)

    val actual = dao.getEvents()

    assertThat(actual).hasSize(2)

    assertThat(actual[0]).isEqualTo(goalEvent1)
    assertThat(actual[1]).isEqualTo(evaluationEvent2)
  }

  @Test
  fun `getEvents - evaluation event saved by an older SDK version without holdoutGroupId`() {
    // The JSON an older SDK version saved: its reason had no holdoutGroupId field
    val json =
      """
      {"id":"event_id","type":3,"event":{"timestamp":1660210923777,"featureId":"feature_id_value",
      "featureVersion":2,"userId":"user_id_value","variationId":"variation_id_value",
      "user":{"id":"user_id_value","data":{"gender":"male"}},
      "reason":{"type":"DEFAULT","ruleId":""},"tag":"tag_value","sourceId":1,"sdkVersion":"2.0.1",
      "@type":"type.googleapis.com/bucketeer.event.client.EvaluationEvent"}}
      """.trimIndent()
    openHelper.writableDatabase.insert(
      EventEntity.TABLE_NAME,
      SQLiteDatabase.CONFLICT_REPLACE,
      ContentValues().apply {
        put(EventEntity.COLUMN_ID, "event_id")
        put(EventEntity.COLUMN_EVENT, json)
      },
    )

    val actual = dao.getEvents()

    assertThat(actual).hasSize(1)
    assertThat(actual[0]).isEqualTo(
      Event(
        id = "event_id",
        type = EventType.EVALUATION,
        event =
          EventData.EvaluationEvent(
            timestamp = 1660210923777,
            featureId = "feature_id_value",
            featureVersion = 2,
            userId = "user_id_value",
            variationId = "variation_id_value",
            user = User(id = "user_id_value", data = mapOf("gender" to "male")),
            reason = Reason(type = ReasonType.DEFAULT, ruleId = ""),
            tag = "tag_value",
            sourceId = SourceId.ANDROID,
            sdkVersion = "2.0.1",
          ),
      ),
    )
  }
}
