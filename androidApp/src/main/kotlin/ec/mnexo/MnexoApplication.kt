package ec.mnexo

import android.app.Application
import ec.mnexo.conversation.ConversationStore
import ec.mnexo.data.db.createConversationStore
import ec.mnexo.data.settings.SETTINGS_FILE_NAME
import ec.mnexo.data.settings.SettingsRepository
import ec.mnexo.data.KeystoreSecretStore
import ec.mnexo.data.settings.createSettingsRepository
import ec.mnexo.device.androidDeviceProfile
import ec.mnexo.knowledge.HttpJsonFetcher
import ec.mnexo.knowledge.KnowledgeService
import ec.mnexo.listening.BundledModelStore
import ec.mnexo.listening.HttpModelStore
import ec.mnexo.listening.Listener
import ec.mnexo.listening.OfflineListener
import ec.mnexo.listening.SherpaAndroidListenEngine
import ec.mnexo.listening.SpeechModels
import ec.mnexo.understanding.BasicOnlyAi
import ec.mnexo.understanding.LocalAi
import ec.mnexo.voice.AndroidSpeaker
import ec.mnexo.voice.FallbackSpeaker
import ec.mnexo.voice.SherpaAndroidSpeaker
import ec.mnexo.voice.Speaker
import ec.mnexo.voiceprint.KeystoreVoiceProfileStore
import ec.mnexo.voiceprint.VoiceProfileStore
import java.util.Properties

/**
 * Vive mientras la app está abierta. Aquí se crean una sola vez el almacén de preferencias
 * y el motor de voz: si se crearan en la pantalla, Android los duplicaría al girar el celular.
 */
class MnexoApplication : Application() {
    val settingsRepository: SettingsRepository by lazy {
        // filesDir es la carpeta privada de la app: otras apps no pueden leerla.
        // La clave de Gemini va aparte, cifrada con el Android Keystore como la huella de voz.
        createSettingsRepository(filesDir.resolve(SETTINGS_FILE_NAME).absolutePath, KeystoreSecretStore(this))
    }

    /** Voz natural de MNEXO (viene en el APK); si no, la del celular con español; si no, la básica. */
    val speaker: Speaker by lazy {
        FallbackSpeaker(
            system = AndroidSpeaker(this),
            own = SherpaAndroidSpeaker(this),
            natural = if (SherpaAndroidSpeaker.hasNaturalVoice(this)) SherpaAndroidSpeaker(this, natural = true) else null,
        )
    }

    /** Oído de MNEXO: viene dentro del APK. Si un APK viejo no lo trae, se descarga una vez. */
    val listener: Listener by lazy {
        val bundled = assets.list(BUNDLED_EAR).orEmpty().contains("model.int8.onnx")
        OfflineListener(
            store = if (bundled) {
                BundledModelStore(BundledModelStore.ASSET_PREFIX + BUNDLED_EAR)
            } else {
                HttpModelStore(filesDir.resolve("models/${SpeechModels.EAR_DIR_NAME}"), SpeechModels.EAR_FILES)
            },
            engine = SherpaAndroidListenEngine(this),
        )
    }

    /** Huella de voz del dueño, cifrada con el Android Keystore. */
    val voiceProfiles: VoiceProfileStore by lazy { KeystoreVoiceProfileStore(this) }

    /** Historial de conversación en la base de datos local (Room / SQLite). */
    val conversations: ConversationStore by lazy { createConversationStore(this) }

    /** IA del equipo: el celular no tiene Ollama, así que la inteligencia viene de la nube (Gemini). */
    val localAi: LocalAi by lazy { BasicOnlyAi(androidDeviceProfile(this)) }

    /** Preguntas reales con internet (fútbol en ESPN, preguntas en Wikipedia). */
    val knowledge: KnowledgeService by lazy { KnowledgeService(HttpJsonFetcher(), localAi) }

    /** Clave de Gemini incluida al compilar (desde local.properties), si la hay. */
    val bundledCloudKey: String? by lazy {
        runCatching {
            assets.open("config/cloud.properties").use { stream ->
                Properties().apply { load(stream) }.getProperty("gemini.api.key")?.trim()?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    private companion object {
        const val BUNDLED_EAR = "listen/asr-es"
    }
}
