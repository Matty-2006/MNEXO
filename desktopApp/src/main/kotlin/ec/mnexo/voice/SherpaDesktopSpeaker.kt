package ec.mnexo.voice

import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsCallback
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/**
 * Voz propia de MNEXO en Windows: sherpa-onnx con la voz Piper es_MX "claude", incluida en la app.
 * Funciona aunque Windows no tenga voces en español y sin internet.
 *
 * @param voiceDir carpeta con model.onnx, tokens.txt y espeak-ng-data; null si no se encontró.
 */
class SherpaDesktopSpeaker(
    private val voiceDir: File?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Voz natural Kokoro en lugar de Piper (ver [kokoro]). */
    private val kokoro: KokoroVoice? = null,
) : Speaker {

    /**
     * Voz natural Kokoro (Apache-2.0): [modelDir] con model.onnx, voices.bin y tokens.txt (se descargan
     * una vez); [espeakDir] = el diccionario español que ya trae la app; [speakerId] = 28 (Dora).
     */
    class KokoroVoice(val modelDir: File, val espeakDir: File, val speakerId: Int = DORA)

    private fun installed(): Boolean = if (kokoro != null) {
        File(kokoro.modelDir, "model.onnx").isFile && File(kokoro.modelDir, "voices.bin").isFile && kokoro.espeakDir.isDirectory
    } else {
        voiceDir.hasVoice()
    }

    private val _state = MutableStateFlow<SpeakerState>(
        if (installed()) SpeakerState.Idle else SpeakerState.Unavailable(VoiceProblem.ENGINE_ERROR),
    )
    override val state: StateFlow<SpeakerState> = _state.asStateFlow()

    /** Llamar después de descargar la voz: queda lista para hablar. */
    fun refresh() {
        if (installed() && _state.value is SpeakerState.Unavailable) _state.value = SpeakerState.Idle
    }

    private val engineLock = Mutex()
    private val playLock = Mutex()
    private var engine: OfflineTts? = null

    /** Número de la frase actual. Cada "speak" o "stop" lo cambia: así una frase vieja sabe que debe callarse. */
    @Volatile private var current = 0L
    @Volatile private var line: SourceDataLine? = null

    override fun speak(text: String, rate: SpeechRate) {
        if (!installed()) return
        stop()
        val id = current
        scope.launch {
            val tts = try {
                loadEngine()
            } catch (e: Throwable) {
                System.err.println("MNEXO: no se pudo cargar la voz propia: $e")
                _state.value = SpeakerState.Unavailable(VoiceProblem.ENGINE_ERROR)
                return@launch
            }
            playLock.withLock {
                if (id == current) play(tts, text, rate, id)
            }
        }
    }

    private fun play(tts: OfflineTts, text: String, rate: SpeechRate, id: Long) {
        // Audio de 16 bits, mono: el formato que acepta cualquier tarjeta de sonido.
        val format = AudioFormat(tts.sampleRate.toFloat(), 16, 1, true, false)
        val output = try {
            AudioSystem.getSourceDataLine(format).apply { open(format) }
        } catch (e: Exception) {
            System.err.println("MNEXO: no hay salida de audio disponible: $e")
            _state.value = SpeakerState.Unavailable(VoiceProblem.ENGINE_ERROR)
            return
        }
        line = output
        try {
            output.start()
            _state.value = SpeakerState.Speaking
            tts.generateWithCallback(text, speakerId, rate.multiplier, OfflineTtsCallback { samples ->
                if (id != current) {
                    0
                } else {
                    val bytes = toPcm16(samples)
                    output.write(bytes, 0, bytes.size)
                    1
                }
            })
            if (id == current) output.drain()
        } catch (e: Exception) {
            System.err.println("MNEXO: error al hablar con la voz propia: $e")
            if (id == current) _state.value = SpeakerState.Unavailable(VoiceProblem.ENGINE_ERROR)
            return
        } finally {
            if (line === output) line = null
            output.close()
        }
        if (id == current) _state.value = SpeakerState.Idle
    }

    override fun stop() {
        current++
        line?.let { runCatching { it.stop(); it.flush() } }
        if (_state.value == SpeakerState.Speaking || _state.value == SpeakerState.Preparing) {
            _state.value = SpeakerState.Idle
        }
    }

    override fun openVoiceSetup(): Boolean = false

    /** Genera el audio completo sin reproducirlo (para pruebas automáticas). */
    internal suspend fun synthesize(text: String, rate: SpeechRate): GeneratedAudio =
        loadEngine().generate(text, speakerId, rate.multiplier)

    private val speakerId: Int get() = kokoro?.speakerId ?: 0

    private suspend fun loadEngine(): OfflineTts = engineLock.withLock {
        engine ?: run {
            _state.value = SpeakerState.Preparing
            val model = OfflineTtsModelConfig.Builder().setDebug(false).setProvider("cpu")
            val voice = kokoro
            if (voice != null) {
                model.setKokoro(
                    OfflineTtsKokoroModelConfig.Builder()
                        .setModel(File(voice.modelDir, "model.onnx").absolutePath)
                        .setVoices(File(voice.modelDir, "voices.bin").absolutePath)
                        .setTokens(File(voice.modelDir, "tokens.txt").absolutePath)
                        .setDataDir(voice.espeakDir.absolutePath)
                        .setLang("es")
                        .build(),
                )
                // Kokoro es más pesado: usa más núcleos (sin pasar de 4, para no trabar la PC).
                model.setNumThreads((Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4))
            } else {
                val dir = requireNotNull(voiceDir)
                model.setVits(
                    OfflineTtsVitsModelConfig.Builder()
                        .setModel(File(dir, "model.onnx").absolutePath)
                        .setTokens(File(dir, "tokens.txt").absolutePath)
                        .setDataDir(File(dir, "espeak-ng-data").absolutePath)
                        .build(),
                )
                model.setNumThreads(2)
            }
            val config = OfflineTtsConfig.Builder()
                .setModel(model.build())
                // Una oración a la vez: empieza a sonar en cuanto está lista la primera.
                .setMaxNumSentences(1)
                .build()
            OfflineTts(config).also {
                engine = it
                _state.value = SpeakerState.Idle
            }
        }
    }

    companion object {
        /** Voces en español de Kokoro: Dora (mujer, la más clara), Alex y Santa (hombres). */
        const val DORA = 28
        const val ALEX = 29
        const val SANTA = 53

        /** Busca la voz entre los recursos de la app (al ejecutar desde Gradle o ya instalada). */
        fun findVoiceDir(): File? {
            val candidates = listOfNotNull(
                System.getProperty("mnexo.voice.dir")?.let(::File),
                System.getProperty("compose.application.resources.dir")?.let { File(it, "voice/es_MX-claude") },
            )
            return candidates.firstOrNull { it.hasVoice() }
        }

        private fun File?.hasVoice(): Boolean = this != null && File(this, "model.onnx").isFile

        /** Convierte muestras de -1..1 a audio de 16 bits (little endian). */
        internal fun toPcm16(samples: FloatArray): ByteArray {
            val bytes = ByteArray(samples.size * 2)
            samples.forEachIndexed { i, sample ->
                val value = (sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt()
                bytes[2 * i] = (value and 0xFF).toByte()
                bytes[2 * i + 1] = ((value shr 8) and 0xFF).toByte()
            }
            return bytes
        }
    }
}
