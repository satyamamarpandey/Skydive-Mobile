package dev.updraft.android

import android.app.Application

/** Holds the wiring. It starts nothing: no service, no network, no work, until the person opens the app. */
class UpdraftApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
