package cn.edu.usst.livemedia.api

import android.content.Context
import cn.edu.usst.livemedia.asr.AsrEngine
import cn.edu.usst.livemedia.model.AsrSettings
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Optional SPI for on-device offline ASR implementations (e.g., future :live-media-sherpa).
 * Keeps :live-media free of native .so dependencies by default.
 */
interface LocalAsrEngineProvider {
    val id: String
    val displayName: String
    fun isAvailable(context: Context): Boolean
    fun createEngine(context: Context, settings: AsrSettings): AsrEngine
}

object LiveMediaAsrRegistry {
    private val providers = CopyOnWriteArrayList<LocalAsrEngineProvider>()

    fun register(provider: LocalAsrEngineProvider) {
        if (providers.none { it.id == provider.id }) {
            providers.add(provider)
        }
    }

    fun unregister(id: String) {
        providers.removeAll { it.id == id }
    }

    fun availableProviders(context: Context): List<LocalAsrEngineProvider> =
        providers.filter { it.isAvailable(context) }

    fun allProviders(): List<LocalAsrEngineProvider> = providers.toList()
}
