package ec.mnexo.data.settings

import ec.mnexo.voice.SpeechRate
import ec.mnexo.voice.VoiceSource
import ec.mnexo.voiceprint.VoiceCheckLevel

const val DEFAULT_ASSISTANT_NAME = "MNEXO"
const val MAX_NAME_LENGTH = 30

/** Tamaño de letra elegido por la persona. Se suma al tamaño que ya tenga configurado el sistema. */
enum class TextSize(val scale: Float, val label: String) {
    NORMAL(1.0f, "Normal"),
    GRANDE(1.25f, "Grande"),
    MUY_GRANDE(1.5f, "Muy grande"),
    ENORME(1.8f, "Enorme");

    companion object {
        /** Si el valor guardado no se reconoce (archivo antiguo o dañado), se usa GRANDE. */
        fun fromStored(value: String?): TextSize = entries.firstOrNull { it.name == value } ?: GRANDE
    }
}

data class UserSettings(
    val userName: String = "",
    val assistantName: String = DEFAULT_ASSISTANT_NAME,
    val textSize: TextSize = TextSize.GRANDE,
    val highContrast: Boolean = false,
    val speechRate: SpeechRate = SpeechRate.PAUSADA,
    val voiceSource: VoiceSource = VoiceSource.AUTOMATICA,
    /** Si el asistente saluda en voz alta al abrir la app. */
    val speakOnOpen: Boolean = true,
    /** Si hay una huella registrada, solo obedece a la voz del dueño. */
    val ownerVoiceOnly: Boolean = true,
    val voiceCheckLevel: VoiceCheckLevel = VoiceCheckLevel.NORMAL,
    /** Usar la IA de este equipo (nivel 2) cuando esté disponible. Si se apaga, solo el nivel 1. */
    val useLocalAi: Boolean = true,
    /**
     * Consultar internet para fútbol y preguntas abiertas (ESPN y Wikipedia). Solo se envía lo que se
     * pregunta, nunca la voz. Todo lo demás sigue funcionando sin internet.
     */
    val useInternet: Boolean = true,
    /**
     * Manos libres: mientras la app está abierta, escucha hasta oír "Oye MNEXO". Apagado de entrada:
     * deja el micrófono abierto, así que la persona lo enciende sabiendo lo que hace.
     */
    val handsFree: Boolean = false,
    /** Usar la IA en la nube (Google Gemini) para entender y responder, si hay clave e internet. */
    val useCloudAi: Boolean = true,
    /** Clave de la API de Gemini, creada por la persona o su familia en Google AI Studio. Vacía = sin nube. */
    val cloudApiKey: String = "",
    val onboardingCompleted: Boolean = false,
)

/**
 * Limpia un nombre escrito o dictado: deja solo letras, espacios, apóstrofos y guiones,
 * quita espacios repetidos y limita la longitud.
 */
fun sanitizeName(raw: String): String =
    raw.filter { it.isLetter() || it == ' ' || it == '\'' || it == '-' }
        .split(' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .take(MAX_NAME_LENGTH)
        .trim()

/** El asistente siempre necesita un nombre: si queda vacío, vuelve a llamarse MNEXO. */
fun sanitizeAssistantName(raw: String): String = sanitizeName(raw).ifEmpty { DEFAULT_ASSISTANT_NAME }
