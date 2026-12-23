package dev.updraft.android.account

import dev.updraft.android.BuildConfig
import dev.updraft.core.account.AccountConfig

/**
 * What this build was configured with (docs/ACCOUNTS-SPEC.md 6.3, 10.1): the five `BuildConfig.ACCOUNT_*` fields that `app/build.gradle.kts` writes from
 * `config/accounts.json` through `scripts/accounts-config.mjs`. All empty in a build with no configuration, and then [config] answers null: no account
 * UI, no account string, no request to a sign-in host, no entry in any list (AC4).
 */
object AccountBuild {
    fun config(): AccountConfig? = AccountConfig.fromFields(
        BuildConfig.ACCOUNT_PROJECT_ID, BuildConfig.ACCOUNT_API_KEY, BuildConfig.ACCOUNT_GOOGLE_SERVER_CLIENT_ID,
        BuildConfig.ACCOUNT_REQUIRE_SIGN_IN, BuildConfig.ACCOUNT_SECOND_FACTOR,
    )
}
