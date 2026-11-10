package ec.mnexo.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Altavoz combinado: la voz natural ([natural], si está instalada), la del equipo ([system]) o la
 * básica de MNEXO ([own]).
 *
 * En modo automático prefiere la natural; si no está, la del equipo; y si esa no tiene español o
 * falla, la básica. Si la falla se descubre al intentar decir una frase, esa frase se repite con la
 * voz básica: la persona nunca se queda sin respuesta.
 */
class FallbackSpeaker(
    private val system: Speaker,
    private val own: Speaker,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val natural: Speaker? = null,
) : Speaker {

    private class Request(val text: String, val rate: SpeechRate)

    @Volatile private var source = VoiceSource.AUTOMATICA

    /** Se vuelve false cuando la voz del equipo demuestra no servir (sin español o con fallas). */
    @Volatile private var systemUsable = true

    /** Última frase enviada a la voz del equipo, por si hay que repetirla con la propia. */
    @Volatile private var lastOnSystem: Pair<Request, TimeSource.Monotonic.ValueTimeMark>? = null

    private val _state = MutableStateFlow(target().state.value)
    override val state: StateFlow<SpeakerState> = _state.asStateFlow()

    override val availableSources: List<VoiceSource>
        get() = VoiceSource.entries.filter { it != VoiceSource.NATURAL || natural != null }

    init {
        scope.launch {
            combine(system.state, own.state, natural?.state ?: flowOf(null)) { systemState, _, _ -> systemState }
                .collect { systemState ->
                    // La voz del equipo falló mientras era la elegida: se pasa a la básica y se repite la frase.
                    if (systemState is SpeakerState.Unavailable && source == VoiceSource.AUTOMATICA &&
                        systemUsable && !naturalReady()
                    ) {
                        systemUsable = false
                        retryWithOwnVoice()
                    }
                    _state.value = target().state.value
                }
        }
    }

    override fun setPreferredSource(source: VoiceSource) {
        if (this.source == source) return
        this.source = source
        // Al cambiar de preferencia se vuelve a probar la voz del equipo.
        if (source != VoiceSource.MNEXO) systemUsable = true
        _state.value = target().state.value
    }

    override fun speak(text: String, rate: SpeechRate) {
        stop()
        val speaker = target()
        if (speaker === system) lastOnSystem = Request(text, rate) to TimeSource.Monotonic.markNow()
        speaker.speak(text, rate)
    }

    override fun stop() {
        lastOnSystem = null
        system.stop()
        own.stop()
        natural?.stop()
    }

    override fun openVoiceSetup(): Boolean = system.openVoiceSetup()

    /** Repite con la voz propia la frase que la voz del equipo no pudo decir hace poco. */
    private fun retryWithOwnVoice() {
        val (request, sentAt) = lastOnSystem ?: return
        lastOnSystem = null
        if (sentAt.elapsedNow() <= RETRY_WINDOW) own.speak(request.text, request.rate)
    }

    private fun naturalReady(): Boolean = natural != null && natural.state.value !is SpeakerState.Unavailable

    /** La voz natural es demasiado lenta en este equipo (habría pausas largas): en automático no se usa. */
    private fun naturalTooSlow(): Boolean = (natural?.slowness ?: 0f) > MAX_SLOWNESS

    private fun systemReady(): Boolean = systemUsable && system.state.value !is SpeakerState.Unavailable

    /** Qué voz habla ahora, según la preferencia y lo que está disponible. */
    private fun target(): Speaker = when (source) {
        VoiceSource.NATURAL -> if (naturalReady()) natural!! else own
        VoiceSource.EQUIPO -> system
        VoiceSource.MNEXO -> own
        VoiceSource.AUTOMATICA -> when {
            naturalReady() && !naturalTooSlow() -> natural!!
            systemReady() -> system
            // Sin voz del equipo, la natural aunque sea lenta: mejor que la robótica.
            naturalReady() -> natural!!
            else -> own
        }
    }

    /** Para Ajustes: en automático se dejó la voz natural porque es lenta en este equipo. */
    val naturalIsTooSlow: Boolean get() = naturalReady() && naturalTooSlow()

    companion object {
        /** Más lento que esto, la voz natural hace pausas notorias entre frases. */
        const val MAX_SLOWNESS = 1.5f

        /** Una falla que llega después de este tiempo ya no se refiere a la última frase. */
        private val RETRY_WINDOW = 30.seconds
    }
}
