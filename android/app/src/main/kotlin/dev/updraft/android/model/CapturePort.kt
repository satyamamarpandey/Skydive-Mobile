package dev.updraft.android.model

import dev.updraft.core.capture.Capture
import dev.updraft.core.capture.RecordPhase
import dev.updraft.core.capture.RecordRequest

fun interface CaptureUi { fun changed() }

/**
 * What the screens may ask of screenshots and recordings. [record] takes a [RecordRequest], which only a touch in a screen can make; there is no
 * call that starts a recording any other way, and none that sends a capture anywhere but the share sheet.
 */
interface CapturePort {
    fun setListener(l: CaptureUi?)
    val phase: RecordPhase
    fun pending(): Capture?
    fun record(r: RecordRequest): Boolean
    fun stopRecording()
    fun share(): Boolean
    fun delete()
}
