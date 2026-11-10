package ec.mnexo.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import ec.mnexo.voice.SpeechRate
import ec.mnexo.voice.VoiceSource
import ec.mnexo.voiceprint.VoiceCheckLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import okio.IOException

/** Dónde y cómo se guardan las preferencias. La interfaz permite cambiar el almacenamiento sin tocar la interfaz gráfica. */
interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun save(settings: UserSettings)

    /** Borra todos los datos de la persona guardados en este equipo. */
    suspend fun clear()
}

class DataStoreSettingsRepository(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    override val settings: Flow<UserSettings> = dataStore.data
        // Si el archivo no se puede leer, la app sigue funcionando con los valores por defecto.
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            UserSettings(
                userName = prefs[Keys.USER_NAME].orEmpty(),
                assistantName = prefs[Keys.ASSISTANT_NAME] ?: DEFAULT_ASSISTANT_NAME,
                textSize = TextSize.fromStored(prefs[Keys.TEXT_SIZE]),
                highContrast = prefs[Keys.HIGH_CONTRAST] ?: false,
                speechRate = SpeechRate.fromStored(prefs[Keys.SPEECH_RATE]),
                voiceSource = VoiceSource.fromStored(prefs[Keys.VOICE_SOURCE]),
                speakOnOpen = prefs[Keys.SPEAK_ON_OPEN] ?: true,
                ownerVoiceOnly = prefs[Keys.OWNER_VOICE_ONLY] ?: true,
                voiceCheckLevel = VoiceCheckLevel.fromStored(prefs[Keys.VOICE_CHECK_LEVEL]),
                useLocalAi = prefs[Keys.USE_LOCAL_AI] ?: true,
                useInternet = prefs[Keys.USE_INTERNET] ?: true,
                handsFree = prefs[Keys.HANDS_FREE] ?: false,
                useCloudAi = prefs[Keys.USE_CLOUD_AI] ?: true,
                cloudApiKey = prefs[Keys.CLOUD_API_KEY].orEmpty(),
                onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            )
        }

    override suspend fun save(settings: UserSettings) {
        dataStore.edit { prefs ->
            prefs[Keys.USER_NAME] = sanitizeName(settings.userName)
            prefs[Keys.ASSISTANT_NAME] = sanitizeAssistantName(settings.assistantName)
            prefs[Keys.TEXT_SIZE] = settings.textSize.name
            prefs[Keys.HIGH_CONTRAST] = settings.highContrast
            prefs[Keys.SPEECH_RATE] = settings.speechRate.name
            prefs[Keys.VOICE_SOURCE] = settings.voiceSource.name
            prefs[Keys.SPEAK_ON_OPEN] = settings.speakOnOpen
            prefs[Keys.OWNER_VOICE_ONLY] = settings.ownerVoiceOnly
            prefs[Keys.VOICE_CHECK_LEVEL] = settings.voiceCheckLevel.name
            prefs[Keys.USE_LOCAL_AI] = settings.useLocalAi
            prefs[Keys.USE_INTERNET] = settings.useInternet
            prefs[Keys.HANDS_FREE] = settings.handsFree
            prefs[Keys.USE_CLOUD_AI] = settings.useCloudAi
            // La clave se guarda solo en la carpeta privada de la app (Android) o del usuario (Windows).
            prefs[Keys.CLOUD_API_KEY] = settings.cloudApiKey.trim()
            prefs[Keys.ONBOARDING_COMPLETED] = settings.onboardingCompleted
        }
    }

    override suspend fun clear() {
        dataStore.edit { it.clear() }
    }

    private object Keys {
        val USER_NAME = stringPreferencesKey("user_name")
        val ASSISTANT_NAME = stringPreferencesKey("assistant_name")
        val TEXT_SIZE = stringPreferencesKey("text_size")
        val HIGH_CONTRAST = booleanPreferencesKey("high_contrast")
        val SPEECH_RATE = stringPreferencesKey("speech_rate")
        val VOICE_SOURCE = stringPreferencesKey("voice_source")
        val SPEAK_ON_OPEN = booleanPreferencesKey("speak_on_open")
        val OWNER_VOICE_ONLY = booleanPreferencesKey("owner_voice_only")
        val VOICE_CHECK_LEVEL = stringPreferencesKey("voice_check_level")
        val USE_LOCAL_AI = booleanPreferencesKey("use_local_ai")
        val USE_INTERNET = booleanPreferencesKey("use_internet")
        val HANDS_FREE = booleanPreferencesKey("hands_free")
        val USE_CLOUD_AI = booleanPreferencesKey("use_cloud_ai")
        val CLOUD_API_KEY = stringPreferencesKey("cloud_api_key")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }
}
