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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.IOException

/** Dónde y cómo se guardan las preferencias. La interfaz permite cambiar el almacenamiento sin tocar la interfaz gráfica. */
interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun save(settings: UserSettings)

    /** Borra todos los datos de la persona guardados en este equipo. */
    suspend fun clear()
}

/**
 * @param secrets dónde guardar la clave de Gemini cifrada. Si es null (pruebas antiguas), la clave se
 *   guarda con las demás preferencias, como antes.
 */
class DataStoreSettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val secrets: SecretStore? = null,
) : SettingsRepository {

    private val prefsFlow: Flow<Preferences> = dataStore.data
        // Si el archivo no se puede leer, la app sigue funcionando con los valores por defecto.
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }

    /** Clave descifrada en memoria; null hasta leerla por primera vez. */
    private val secretKey = MutableStateFlow<String?>(null)
    private val secretMutex = Mutex()

    override val settings: Flow<UserSettings> = if (secrets == null) {
        prefsFlow.map { prefs -> toSettings(prefs, prefs[Keys.CLOUD_API_KEY].orEmpty()) }
    } else {
        combine(prefsFlow, secretKey.onStart { loadSecretOnce(secrets) }.filterNotNull()) { prefs, key ->
            toSettings(prefs, key)
        }
    }

    /**
     * Lee la clave cifrada una sola vez. Si una versión anterior la dejó sin cifrar en las preferencias,
     * la pasa al almacén cifrado y la borra de ahí.
     */
    private suspend fun loadSecretOnce(store: SecretStore) = secretMutex.withLock {
        if (secretKey.value != null) return@withLock
        val legacy = prefsFlow.first()[Keys.CLOUD_API_KEY]?.trim().orEmpty()
        var key = store.load().orEmpty()
        if (legacy.isNotEmpty() && key.isEmpty()) {
            store.save(legacy)
            key = legacy
        }
        if (legacy.isNotEmpty()) dataStore.edit { it.remove(Keys.CLOUD_API_KEY) }
        secretKey.value = key
    }

    private fun toSettings(prefs: Preferences, cloudApiKey: String) =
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
                cloudApiKey = cloudApiKey,
                onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            )

    override suspend fun save(settings: UserSettings) {
        val key = settings.cloudApiKey.trim()
        if (secrets != null) {
            loadSecretOnce(secrets)
            // La clave va cifrada y aparte; se guarda primero para que los ajustes nuevos ya la traigan.
            if (key != secretKey.value) {
                if (key.isEmpty()) secrets.delete() else secrets.save(key)
                secretKey.value = key
            }
        }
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
            if (secrets == null) prefs[Keys.CLOUD_API_KEY] = key else prefs.remove(Keys.CLOUD_API_KEY)
            prefs[Keys.ONBOARDING_COMPLETED] = settings.onboardingCompleted
        }
    }

    override suspend fun clear() {
        secrets?.let { store ->
            store.delete()
            secretKey.value = ""
        }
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
