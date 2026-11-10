package ec.mnexo.listening

import ec.mnexo.voiceprint.VoiceCheck
import kotlinx.coroutines.flow.StateFlow

enum class ListenProblem {
    /** No se pudo descargar el "oído" (sin internet, sin espacio o archivo alterado). */
    DOWNLOAD_FAILED,

    /** La persona no dio permiso para usar el micrófono. */
    PERMISSION_DENIED,

    /** No hay micrófono o lo está usando otra app. */
    NO_MICROPHONE,

    /** El motor de reconocimiento falló. Se puede volver a intentar. */
    ENGINE_ERROR,
}

sealed interface ListenerState {
    /** Falta descargar el modelo de reconocimiento (una sola vez). */
    data object NeedsModel : ListenerState

    /** Descargando el modelo; [progress] va de 0 a 1. */
    data class Downloading(val progress: Float) : ListenerState

    /** Cargando el modelo en memoria (solo la primera vez que se escucha). */
    data object Preparing : ListenerState

    data object Ready : ListenerState

    /** Micrófono abierto, esperando que la persona hable. */
    data object Listening : ListenerState

    /** La persona terminó de hablar; convirtiendo su voz en texto. */
    data object Recognizing : ListenerState

    data class Unavailable(val problem: ListenProblem) : ListenerState
}

sealed interface ListenResult {
    data class Heard(val text: String) : ListenResult

    /** Se entendió [text], pero la voz no parece la del dueño ([score] menor que el umbral). */
    data class UnknownSpeaker(val text: String, val score: Float) : ListenResult

    data object NothingHeard : ListenResult
    data class Failed(val problem: ListenProblem) : ListenResult
}

/** Resultado de esperar a que la persona llame al asistente por su nombre ("Oye MNEXO"). */
sealed interface WakeResult {
    /** "Oye MNEXO, ¿cómo quedó Barcelona?": lo llamó y dijo la orden en la misma frase. */
    data class Command(val text: String) : WakeResult

    /** Solo lo llamó ("Oye MNEXO"): hay que preguntarle qué necesita y escuchar la orden. */
    data object Called : WakeResult

    /** Alguien habló sin llamarlo, o no era la voz del dueño. No se hace nada (ni se repite lo oído). */
    data object Ignored : WakeResult

    /** Nadie habló durante un rato. */
    data object Silence : WakeResult

    data class Failed(val problem: ListenProblem) : WakeResult
}

/** Resultado de grabar una frase para registrar la voz. */
sealed interface VoiceSampleResult {
    class Sample(val embedding: FloatArray, val seconds: Float) : VoiceSampleResult
    data object TooShort : VoiceSampleResult
    data object NothingHeard : VoiceSampleResult
    data class Failed(val problem: ListenProblem) : VoiceSampleResult
}

/**
 * Convierte la voz de la persona en texto, dentro del equipo y sin internet
 * (salvo la descarga única del modelo).
 */
interface Listener {
    val state: StateFlow<ListenerState>

    /** Tamaño de la descarga del modelo, para avisar a la persona antes de bajarlo. */
    val modelSizeMb: Long

    /** Descarga el modelo de reconocimiento si falta. */
    fun downloadModel()

    fun cancelDownload()

    /**
     * Escucha una frase y devuelve lo que entendió. Termina sola cuando la persona deja de hablar.
     * Si se da [voiceCheck], además comprueba que la voz sea la del dueño.
     * Cancelar la corrutina cierra el micrófono de inmediato.
     */
    suspend fun listen(voiceCheck: VoiceCheck? = null): ListenResult

    /** Graba una frase y devuelve su huella de voz, para registrar al dueño. */
    suspend fun recordVoiceSample(): VoiceSampleResult

    /**
     * Modo manos libres: escucha en silencio (sin mostrar "Escuchando") hasta oír una frase y dice si
     * era un llamado a [assistantName]. Cada llamada escucha una sola frase; quien la usa la repite.
     */
    suspend fun waitForCall(assistantName: String, voiceCheck: VoiceCheck? = null): WakeResult =
        WakeResult.Failed(ListenProblem.ENGINE_ERROR)
}
