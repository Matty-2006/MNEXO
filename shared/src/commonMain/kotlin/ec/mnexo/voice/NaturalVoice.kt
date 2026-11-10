package ec.mnexo.voice

import kotlinx.coroutines.flow.StateFlow

/** Estado de la voz natural (se descarga una vez; después funciona sin internet). */
sealed interface NaturalVoiceState {
    data class NotInstalled(val sizeMb: Long) : NaturalVoiceState
    data class Downloading(val progress: Float) : NaturalVoiceState
    data object Ready : NaturalVoiceState

    /** No se pudo descargar (sin internet, sin espacio o archivo alterado). Se puede reintentar. */
    data class Failed(val sizeMb: Long) : NaturalVoiceState
}

/** Voz natural de MNEXO (Kokoro): mucho más humana que la voz básica. Por ahora, solo en Windows. */
interface NaturalVoice {
    val state: StateFlow<NaturalVoiceState>
    fun download()
    fun cancelDownload()
}
