package io.bucketeer.sdk.android.internal.evaluation

import io.bucketeer.sdk.android.BKTException

/**
 * Reports the result of a sync flow to the sync status. The caller decides when a failure counts:
 * polling reports one only when no retry is left. Init and a manual fetchEvaluations() report only
 * successes, because their failure is one try and polling goes on.
 */
internal interface EvaluationSyncReporter {
  /** Call after the values are saved. */
  fun reportSuccess()

  fun reportFailure(error: BKTException)
}
