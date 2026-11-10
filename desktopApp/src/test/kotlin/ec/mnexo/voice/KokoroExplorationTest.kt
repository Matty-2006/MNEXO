package ec.mnexo.voice

import ec.mnexo.listening.LISTEN_SAMPLE_RATE
import ec.mnexo.listening.SherpaDesktopListenEngine
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Voz natural Kokoro de punta a punta: habla en español con el diccionario español que ya trae la app
 * (el de la voz básica), y el oído de MNEXO tiene que entender lo que dijo.
 * Solo corre si el modelo está descargado en .voice-cache (no se baja en cada compilación: pesa 354 MB).
 */
class KokoroExplorationTest {

    private val modelDir = File("../.voice-cache/kokoro-download/kokoro-multi-lang-v1_0")

    private fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        val output = FloatArray((input.size.toLong() * to / from).toInt())
        for (i in output.indices) {
            val position = i.toDouble() * from / to
            val index = position.toInt()
            val fraction = (position - index).toFloat()
            val a = input.getOrElse(index) { 0f }
            val b = input.getOrElse(index + 1) { a }
            output[i] = a + (b - a) * fraction
        }
        return output
    }

    @Test
    fun hablaEspanolQueElOidoEntiende() = runBlocking<Unit> {
        if (!File(modelDir, "model.onnx").isFile) return@runBlocking
        val espeak = File(assertNotNull(SherpaDesktopSpeaker.findVoiceDir()), "espeak-ng-data")
        val voice = SherpaDesktopSpeaker(voiceDir = null, kokoro = SherpaDesktopSpeaker.KokoroVoice(modelDir, espeak))
        val asr = SherpaDesktopListenEngine(SherpaDesktopListenEngine.findVadFile())
            .createSpeechToText(assertNotNull(System.getProperty("mnexo.asr.dir")))

        val started = System.nanoTime()
        val audio = voice.synthesize("Ayer, Barcelona empató uno a uno con Liga de Quito.", SpeechRate.NORMAL)
        val seconds = audio.samples.size.toDouble() / audio.sampleRate
        val heard = asr.transcribe(resample(audio.samples, audio.sampleRate, LISTEN_SAMPLE_RATE), LISTEN_SAMPLE_RATE).lowercase()
        println("KOKORO ${"%.1f".format((System.nanoTime() - started) / 1e9)} s (incluye carga) para ${"%.1f".format(seconds)} s → «$heard»")

        assertTrue("barcelona" in heard && "quito" in heard, "No se entendió: «$heard»")
    }
}
