package dev.updraft.android.voice

import android.content.Context
import android.os.PowerManager
import dev.updraft.android.service.AndroidScreenState
import dev.updraft.core.wake.WakeEnv
import dev.updraft.core.wake.WakeModelSet
import dev.updraft.core.wake.WakeModelSource
import dev.updraft.core.wake.WakeWordEngine
import java.io.IOException

/** The phone's state the wake-word policy reads (spec 4.7): the display, the keyguard and battery saver. No permission is needed for any of them. */
class AndroidWakeEnv(context: Context) : WakeEnv {
    private val power = context.getSystemService(PowerManager::class.java)
    private val state = AndroidScreenState(context)

    override fun screenOn(): Boolean = state.awake
    override fun locked(): Boolean = state.locked

    // A phone that cannot say is treated as in battery saver: the wake word stays off.
    override fun batterySaver(): Boolean = power?.isPowerSaveMode != false
}

/**
 * `models.lock.json` and the model files, from the app's assets. The lock file is `android/app/models.lock.json` (copied into the assets by the
 * build); a model file is listed there only when the owner has supplied it, and is then read from the assets under the name the lock gives.
 * Hashes are checked by the core before anything is loaded.
 */
class AssetWakeModels(private val context: Context) : WakeModelSource {
    override fun lock(): String? = try { context.assets.open(LOCK).use { String(it.readBytes(), Charsets.UTF_8) } } catch (_: IOException) { null }

    override fun read(file: String): ByteArray? = try { context.assets.open(file).use { it.readBytes() } } catch (_: IOException) { null }

    companion object {
        const val LOCK = "models.lock.json"
    }
}

/**
 * The engines this build can run. There is none: the openWakeWord pipeline needs ONNX Runtime and a model, and neither exists yet (the ready-made phrase
 * models are CC BY-NC-SA and must not ship; "Hey Updraft" is trained by the owner, spec 4.7). Until one is added here on purpose, the wake-word setting is
 * absent from the screens whatever the lock file says, and `WakeEnginesTest` fails the day this changes without the dependency list and the spec.
 */
object WakeEngines {
    const val AVAILABLE = false

    @Suppress("UNUSED_PARAMETER")
    fun create(set: WakeModelSet): WakeWordEngine? = null
}
