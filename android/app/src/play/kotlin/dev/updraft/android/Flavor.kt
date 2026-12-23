package dev.updraft.android

/** `play`: deterministic control only. The stored mode `drive` is "Do what I say": the person's own commands act, and there is no path from model output to the executor (N6, 7.7). */
object Flavor {
    const val NAME: String = "play"
    const val MODEL_PLANNED_DRIVE: Boolean = false
}
