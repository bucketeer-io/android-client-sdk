package io.bucketeer.sdk.android

/**
 * Whether updating flag values from the server works right now.
 *
 * All times are milliseconds since 1970-01-01 (UTC).
 *
 * @property state one of the 4 states.
 * @property changedAt when [state] last changed.
 * @property lastSyncedAt the last time the SDK confirmed its flag values are current. null if it
 * never worked yet.
 * @property lastError the last error that set or kept [State.FAILING]. Kept after recovery. null if
 * there was none yet.
 */
data class BKTEvaluationSyncStatus(
  val state: State,
  val changedAt: Long,
  val lastSyncedAt: Long?,
  val lastError: BKTEvaluationSyncError?,
) {
  enum class State {
    /**
     * No update has worked yet, and polling has not failed yet. A failed initialize does not change
     * this: polling goes on.
     */
    INITIALIZING,

    /** The last update from the server worked. In polling mode, values can be up to one polling interval old. */
    SYNCED,

    /** Polling failed, retries included. The SDK keeps the last known values and keeps polling. */
    FAILING,

    /** The client was destroyed. This is the last status a listener gets. */
    DESTROYED,
  }
}

/**
 * @property cause the error, using the same type that [BKTClient.fetchEvaluations] returns.
 * @property occurredAt when the error happened.
 */
data class BKTEvaluationSyncError(
  val cause: BKTException,
  val occurredAt: Long,
)
