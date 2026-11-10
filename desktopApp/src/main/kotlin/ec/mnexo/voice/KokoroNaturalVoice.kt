package ec.mnexo.voice

import ec.mnexo.listening.HttpModelStore
import ec.mnexo.listening.ModelFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Voz natural Kokoro en Windows: se descarga una vez a %APPDATA%\MNEXO\voices\kokoro (354 MB),
 * verificando SHA-256 mientras baja; después habla sin internet.
 */
class KokoroNaturalVoice(
    modelDir: File,
    espeakDir: File?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : NaturalVoice {

    private val store = HttpModelStore(modelDir, FILES)

    /** El altavoz que se entrega al altavoz combinado; queda "no disponible" hasta descargar. */
    val speaker = SherpaDesktopSpeaker(
        voiceDir = null,
        scope = scope,
        kokoro = espeakDir?.let { SherpaDesktopSpeaker.KokoroVoice(modelDir, it) },
    )

    private val sizeMb get() = store.remainingBytes / 1_000_000

    private val _state = MutableStateFlow(
        if (store.isInstalled && espeakDir != null) NaturalVoiceState.Ready else NaturalVoiceState.NotInstalled(sizeMb),
    )
    override val state: StateFlow<NaturalVoiceState> = _state.asStateFlow()

    private var job: Job? = null

    override fun download() {
        if (job?.isActive == true || store.isInstalled) return
        _state.value = NaturalVoiceState.Downloading(0f)
        job = scope.launch {
            try {
                store.download { _state.value = NaturalVoiceState.Downloading(it) }
                speaker.refresh()
                _state.value = NaturalVoiceState.Ready
            } catch (e: CancellationException) {
                _state.value = NaturalVoiceState.NotInstalled(sizeMb)
                throw e
            } catch (e: Exception) {
                _state.value = NaturalVoiceState.Failed(sizeMb)
            }
        }
    }

    override fun cancelDownload() {
        job?.cancel()
    }

    companion object {
        /** Kokoro-82M v1.0 (Apache-2.0) en el formato de sherpa-onnx; versión fija del repositorio. */
        private const val REPO =
            "https://huggingface.co/csukuangfj/kokoro-multi-lang-v1_0/resolve/f7b96bb6bef5c5da4d3aa4f4e0498fbbf62dc78b"

        val FILES = listOf(
            ModelFile(
                name = "model.onnx",
                url = "$REPO/model.onnx",
                sha256 = "b40f62b166ac8164b0627ef48a0b358eda0985e272fb03ef5252e7206305da11",
                size = 325_560_556,
            ),
            ModelFile(
                name = "voices.bin",
                url = "$REPO/voices.bin",
                sha256 = "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29",
                size = 28_200_960,
            ),
            ModelFile(
                name = "tokens.txt",
                url = "$REPO/tokens.txt",
                sha256 = "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425",
                size = 687,
            ),
        )
    }
}
