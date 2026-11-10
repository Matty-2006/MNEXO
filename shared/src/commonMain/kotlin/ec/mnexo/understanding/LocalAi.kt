package ec.mnexo.understanding

import ec.mnexo.device.CapabilityAdvisor
import ec.mnexo.device.DeviceProfile
import ec.mnexo.device.LocalModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** En qué estado está la IA local (nivel 2). Lo que no sea [Ready] significa: se usa el nivel 1. */
sealed interface LocalAiStatus {
    /** Este equipo se queda en el nivel 1 (celular, poca memoria o pocos núcleos). */
    data class BasicOnly(val reason: String) : LocalAiStatus

    /** Buscando la IA y midiendo su velocidad (puede tardar hasta un minuto la primera vez). */
    data object Checking : LocalAiStatus

    /** Ollama no responde en este equipo: no está instalado o no está abierto. */
    data class NotInstalled(val model: LocalModel) : LocalAiStatus

    /** Ollama está, pero falta descargar el modelo. */
    data class ModelMissing(val model: LocalModel) : LocalAiStatus

    /** Lista: entiende frases libres. [latencyMs] = tiempo medido de una respuesta. */
    data class Ready(val model: LocalModel, val latencyMs: Long) : LocalAiStatus

    /** Responde, pero tan lento que haría esperar a la persona: se usa el nivel 1. */
    data class TooSlow(val model: LocalModel, val latencyMs: Long) : LocalAiStatus
}

/**
 * Nivel 2 de comprensión: un modelo de lenguaje que corre DENTRO del equipo (sin internet).
 * Solo propone una intención del catálogo; nunca ejecuta nada por sí mismo.
 */
interface LocalAi {
    val device: DeviceProfile
    val status: StateFlow<LocalAiStatus>

    /** Busca la IA, elige el modelo y mide su velocidad real. Se puede llamar de nuevo ("Volver a comprobar"). */
    suspend fun check()

    /** Entiende una frase libre. Devuelve null si no pudo (apagada, lenta o respuesta inválida). */
    suspend fun understand(text: String): Understanding?

    /**
     * Responde [question] en una o dos frases usando SOLO [text] (por ejemplo, un artículo de Wikipedia).
     * Devuelve null si no está lista, si tarda o si el texto no tiene la respuesta.
     */
    suspend fun answerFromText(question: String, text: String): String? = null
}

/** Equipos que se quedan en el nivel 1 (por ahora, los celulares y las PC con poca memoria). */
class BasicOnlyAi(override val device: DeviceProfile) : LocalAi {
    private val _status = MutableStateFlow<LocalAiStatus>(LocalAiStatus.BasicOnly(CapabilityAdvisor.basicReason(device)))
    override val status: StateFlow<LocalAiStatus> = _status.asStateFlow()
    override suspend fun check() = Unit
    override suspend fun understand(text: String): Understanding? = null
}

/** Explicación sencilla del estado, para Ajustes. Pensada para que la lea un familiar. */
fun LocalAiStatus.describe(): String = when (this) {
    is LocalAiStatus.BasicOnly -> reason
    LocalAiStatus.Checking -> "Estoy comprobando la IA de este equipo…"
    is LocalAiStatus.NotInstalled ->
        "No encuentro la IA en este equipo, así que uso el nivel básico. Para entender frases libres, " +
            "un familiar puede instalar Ollama (gratis, de ollama.com) y luego escribir en una terminal: " +
            "ollama pull ${model.name}  (descarga de ${model.downloadMb} MB, una sola vez)."
    is LocalAiStatus.ModelMissing ->
        "Ollama está instalado, pero falta el modelo. Un familiar puede escribir en una terminal: " +
            "ollama pull ${model.name}  (descarga de ${model.downloadMb} MB, una sola vez)."
    is LocalAiStatus.Ready ->
        "Uso la IA de este equipo (${model.name}): entiendo frases dichas con tus propias palabras. " +
            "Responde en unos ${seconds(latencyMs)}. Todo se queda en este equipo."
    is LocalAiStatus.TooSlow ->
        "La IA de este equipo (${model.name}) tarda unos ${seconds(latencyMs)} en responder; es demasiado " +
            "para que esperes, así que uso el nivel básico. Cierra otros programas y toca «Volver a comprobar»."
}

/** 2340 ms → "2,3 segundos". */
private fun seconds(ms: Long): String {
    val tenths = (ms + 50) / 100
    return "${tenths / 10},${tenths % 10} segundos"
}
