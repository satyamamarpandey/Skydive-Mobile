package dev.updraft.android.model

import dev.updraft.core.gate.Mode
import dev.updraft.core.i18n.I18n

/**
 * The words for a mode. The stored ids are the same in both flavors, but in `play` the acting mode (`drive`) is the person's own commands only and must
 * not be called "Drive" or described as something that taps for a model: it is "Do what I say" there (docs/NATIVE-APPS-SPEC.md 7.7).
 */
object ModeText {
    fun label(t: I18n, mode: Mode, modelPlannedDrive: Boolean): String =
        t.t(if (!modelPlannedDrive && mode == Mode.DRIVE) "n.mode.play.drive" else "ui.mode.${mode.id}")

    fun detail(t: I18n, mode: Mode, modelPlannedDrive: Boolean): String =
        t.t(if (!modelPlannedDrive && mode == Mode.DRIVE) "n.mode.play.drive.title" else "n.mode.${mode.id}.title")
}
