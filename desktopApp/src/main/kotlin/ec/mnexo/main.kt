package ec.mnexo

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import ec.mnexo.data.db.createConversationStore
import ec.mnexo.data.settings.SETTINGS_FILE_NAME
import ec.mnexo.data.settings.createSettingsRepository
import ec.mnexo.device.desktopDeviceProfile
import ec.mnexo.listening.HttpModelStore
import ec.mnexo.listening.OfflineListener
import ec.mnexo.listening.SherpaDesktopListenEngine
import ec.mnexo.listening.SpeechModels
import ec.mnexo.understanding.OllamaLocalAi
import ec.mnexo.voice.FallbackSpeaker
import ec.mnexo.voice.SherpaDesktopSpeaker
import ec.mnexo.voice.WindowsSpeaker
import ec.mnexo.voiceprint.DpapiVoiceProfileStore
import java.io.File

fun main() {
    // En Windows los datos van a %APPDATA%\MNEXO (por ejemplo C:\Users\Mateo\AppData\Roaming\MNEXO).
    val dataDir = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "MNEXO").apply { mkdirs() }
    val settingsRepository = createSettingsRepository(File(dataDir, SETTINGS_FILE_NAME).absolutePath)
    // Voz de Windows si tiene español; si no, la voz propia de MNEXO.
    val speaker = FallbackSpeaker(
        system = WindowsSpeaker(),
        own = SherpaDesktopSpeaker(SherpaDesktopSpeaker.findVoiceDir()),
    )
    // Oído de MNEXO: el modelo se descarga una vez a %APPDATA%\MNEXO\models.
    val listener = OfflineListener(
        store = HttpModelStore(File(dataDir, "models/${SpeechModels.EAR_DIR_NAME}"), SpeechModels.EAR_FILES),
        engine = SherpaDesktopListenEngine(SherpaDesktopListenEngine.findVadFile()),
    )
    // Huella de voz del dueño, cifrada con DPAPI (solo este usuario de Windows puede leerla).
    val voiceProfiles = DpapiVoiceProfileStore(File(dataDir, "voiceprint.bin"))
    // Historial de conversación en la base de datos local (Room / SQLite).
    val conversations = createConversationStore(dataDir)
    // Comprensión de nivel 2: IA local con Ollama, solo si el equipo tiene capacidad (se mide aquí).
    val localAi = OllamaLocalAi(desktopDeviceProfile())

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
            )
        }
    }
}
