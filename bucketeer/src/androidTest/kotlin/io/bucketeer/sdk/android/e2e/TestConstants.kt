package io.bucketeer.sdk.android.e2e

const val FEATURE_TAG = "android"
const val USER_ID = "bucketeer-android-user-id-1"

const val FEATURE_ID_BOOLEAN = "feature-android-e2e-boolean"
const val FEATURE_ID_STRING = "feature-android-e2e-string"
const val FEATURE_ID_INT = "feature-android-e2e-int"
const val FEATURE_ID_DOUBLE = "feature-android-e2e-double"
const val FEATURE_ID_JSON = "feature-android-e2e-json"

const val GOAL_ID = "goal-android-e2e-1"
const val GOAL_VALUE = 1.0

// The holdout group "Holdout for E2E tests" in the e2e environment holds out
// HOLDOUT_USER_ID for FEATURE_ID_HOLDOUT. It is set up by hand in the console
// and stops on 2030/03/04.
const val FEATURE_ID_HOLDOUT = "feature-android-server-e2e-holdout"
const val HOLDOUT_USER_ID = "bucketeer-android-holdout-user-id-1"
const val HOLDOUT_GROUP_ID = "887c38d2-6d9b-49a6-af97-2b486893c227"
