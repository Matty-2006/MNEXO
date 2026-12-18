package ec.mnexo

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import ec.mnexo.data.db.createConversationStore
import ec.mnexo.data.settings.SETTINGS_FILE_NAME
import ec.mnexo.data.DpapiSecretStore
import ec.mnexo.data.settings.createSettingsRepository
import ec.mnexo.device.desktopDeviceProfile
import ec.mnexo.knowledge.HttpJsonFetcher
import ec.mnexo.knowledge.KnowledgeService
import ec.mnexo.listening.HttpModelStore
import ec.mnexo.listening.OfflineListener
import ec.mnexo.listening.SherpaDesktopListenEngine
import ec.mnexo.listening.SpeechModels
import ec.mnexo.understanding.OllamaLocalAi
import ec.mnexo.understanding.HttpJsonPoster
import ec.mnexo.listening.BundledModelStore
import java.util.Properties
import ec.mnexo.voice.FallbackSpeaker
import ec.mnexo.voice.KokoroNaturalVoice
import ec.mnexo.voice.SherpaDesktopSpeaker
import ec.mnexo.voice.WindowsSpeaker
import ec.mnexo.voiceprint.DpapiVoiceProfileStore
import java.io.File

fun main() {
    // En Windows los datos van a %APPDATA%\MNEXO (por ejemplo C:\Users\Mateo\AppData\Roaming\MNEXO).
    val dataDir = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "MNEXO").apply { mkdirs() }
    // La clave de Gemini va aparte, cifrada con DPAPI como la huella de voz.
    val settingsRepository = createSettingsRepository(
        File(dataDir, SETTINGS_FILE_NAME).absolutePath,
        DpapiSecretStore(File(dataDir, "cloud_key.bin")),
    )
    // Lo que viene dentro del instalador (oído, voz natural y, si se configuró, la clave de Gemini).
    val bundled = System.getProperty("compose.application.resources.dir")?.let(::File)
    // Voz natural (Kokoro): viene en el instalador. Si faltara, se puede descargar desde Ajustes.
    // Usa el diccionario español de la voz básica que ya trae la app.
    val basicVoiceDir = SherpaDesktopSpeaker.findVoiceDir()
    val bundledKokoro = bundled?.let { File(it, "voice/kokoro") }?.takeIf { File(it, "model.onnx").isFile }
    val naturalVoice = KokoroNaturalVoice(
        modelDir = bundledKokoro ?: File(dataDir, "voices/kokoro"),
        espeakDir = basicVoiceDir?.let { File(it, "espeak-ng-data") },
    )
    val bundledEar = bundled?.let { File(it, "listen/asr-es") }?.takeIf { File(it, "model.int8.onnx").isFile }
    val bundledCloudKey = bundled?.let { File(it, "config/cloud.properties") }?.takeIf { it.isFile }
        ?.let { file -> Properties().apply { file.inputStream().use(::load) }.getProperty("gemini.api.key")?.trim() }
        ?.takeIf { it.isNotEmpty() }
    // Voz natural si está descargada; si no, la de Windows con español; si no, la básica de MNEXO.
    val speaker = FallbackSpeaker(
        system = WindowsSpeaker(),
        own = SherpaDesktopSpeaker(basicVoiceDir),
        natural = naturalVoice.speaker,
    )
    // Oído de MNEXO: viene en el instalador; si faltara, se descarga una vez a %APPDATA%\MNEXO\models.
    val listener = OfflineListener(
        store = bundledEar?.let { BundledModelStore(it.absolutePath) }
            ?: HttpModelStore(File(dataDir, "models/${SpeechModels.EAR_DIR_NAME}"), SpeechModels.EAR_FILES),
        engine = SherpaDesktopListenEngine(SherpaDesktopListenEngine.findVadFile()),
    )
    // Huella de voz del dueño, cifrada con DPAPI (solo este usuario de Windows puede leerla).
    val voiceProfiles = DpapiVoiceProfileStore(File(dataDir, "voiceprint.bin"))
    // Historial de conversación en la base de datos local (Room / SQLite).
    val conversations = createConversationStore(dataDir)
    // Comprensión de nivel 2: IA local con Ollama, solo si el equipo tiene capacidad (se mide aquí).
    val localAi = OllamaLocalAi(desktopDeviceProfile())
    // Preguntas reales con internet (fútbol en ESPN, preguntas en Wikipedia), resumidas por la IA local.
    val knowledge = KnowledgeService(HttpJsonFetcher(), localAi)

    application {
        Window(
            onCloseRequest = {
                speaker.stop()
                exitApplication()
            },
            title = "MNEXO",
            // Ventana amplia desde el inicio para que el texto grande se lea sin redimensionar.
            state = rememberWindowState(width = 900.dp, height = 760.dp),
        ) {
            App(
                settingsRepository = settingsRepository,
                speaker = speaker,
                listener = listener,
                voiceProfiles = voiceProfiles,
                conversations = conversations,
                localAi = localAi,
                knowledge = knowledge,
                cloudPoster = HttpJsonPoster(),
                naturalVoice = naturalVoice,
                bundledCloudKey = bundledCloudKey,
            )
        }
    }
}
