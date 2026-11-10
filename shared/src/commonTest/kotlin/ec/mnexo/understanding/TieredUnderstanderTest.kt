package ec.mnexo.understanding

import ec.mnexo.device.CapabilityAdvisor
import ec.mnexo.device.DevicePlatform
import ec.mnexo.device.DeviceProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Doble de prueba de la IA local: responde lo que la prueba le indique y anota lo que se le preguntó. */
internal class FakeLocalAi(
    var answer: IntentType? = null,
    ready: Boolean = true,
) : LocalAi {
    val asked = mutableListOf<String>()
    override val device = DeviceProfile(totalRamMb = 8_192, cpuCores = 8, platform = DevicePlatform.DESKTOP)
    override val status = MutableStateFlow(
        if (ready) LocalAiStatus.Ready(CapabilityAdvisor.MODELS.last(), latencyMs = 900)
        else LocalAiStatus.NotInstalled(CapabilityAdvisor.MODELS.last()),
    )
    override suspend fun check() = Unit
    override suspend fun understand(text: String): Understanding? {
        asked += text
        return answer?.let { Understanding(it, 0.8f, text, source = UnderstandingSource.LOCAL_AI) }
    }
}

class TieredUnderstanderTest {

    private fun tiered(ai: LocalAi, enabled: Boolean = true) = TieredUnderstander(RuleBasedUnderstander(), ai) { enabled }

    @Test
    fun siLasReglasEstanSegurasNiSeConsultaLaIa() = runTest {
        val ai = FakeLocalAi(answer = IntentType.HELP)

        val result = tiered(ai).understand("repite por favor")

        assertEquals(IntentType.REPEAT, result.intent)
        assertEquals(UnderstandingSource.RULES, result.source)
        assertTrue(ai.asked.isEmpty(), "Respuesta instantánea: la IA no se usó")
    }

    @Test
    fun unaFraseLibreLaEntiendeLaIa() = runTest {
        val ai = FakeLocalAi(answer = IntentType.TEXT_BIGGER)

        val result = tiered(ai).understand("oiga no alcanzo a distinguir lo que sale escrito")

        assertEquals(IntentType.TEXT_BIGGER, result.intent)
        assertEquals(UnderstandingSource.LOCAL_AI, result.source)
        assertEquals(listOf("oiga no alcanzo a distinguir lo que sale escrito"), ai.asked)
    }

    @Test
    fun siLasReglasDudanTambienSePreguntaALaIa() = runTest {
        // "pollo" hace pensar a las reglas en pedir comida, pero es una sola palabra de siete.
        val ai = FakeLocalAi(answer = IntentType.UNKNOWN)
        val phrase = "mi nieto trajo pollo para el almuerzo"
        val quick = RuleBasedUnderstander().understand(phrase)
        assertTrue(quick.confidence < TieredUnderstander.RULES_ARE_SURE)

        assertEquals(IntentType.UNKNOWN, tiered(ai).understand(phrase).intent)
    }

    @Test
    fun siLaIaFallaSeUsaLoQueDijeronLasReglas() = runTest {
        val ai = FakeLocalAi(answer = null) // apagada, lenta o respuesta inválida
        val phrase = "mi nieto trajo pollo para el almuerzo"

        val result = tiered(ai).understand(phrase)

        assertEquals(RuleBasedUnderstander().understand(phrase), result)
    }

    @Test
    fun callarseNuncaEsperaALaIa() = runTest {
        val ai = FakeLocalAi(answer = IntentType.REPEAT)
        val tiered = tiered(ai)

        assertEquals(IntentType.STOP, tiered.understand("para").intent)
        assertFalse(tiered.willAskLocalAi(tiered.quick("para")))
        assertTrue(ai.asked.isEmpty())
    }

    @Test
    fun siLaPersonaApagoLaIaSoloUsaLasReglas() = runTest {
        val ai = FakeLocalAi(answer = IntentType.TEXT_BIGGER)

        val result = tiered(ai, enabled = false).understand("oiga no alcanzo a distinguir lo que sale escrito")

        // Solo con reglas, "escrito" se confunde con "escribir un documento": justo lo que corrige la IA.
        assertEquals(IntentType.CREATE_DOCUMENT, result.intent)
        assertEquals(UnderstandingSource.RULES, result.source)
        assertTrue(ai.asked.isEmpty())
    }

    @Test
    fun siLaIaNoEstaListaNoSeLaEspera() = runTest {
        val ai = FakeLocalAi(answer = IntentType.TEXT_BIGGER, ready = false)

        val result = tiered(ai).understand("oiga no alcanzo a distinguir lo que sale escrito")

        assertEquals(UnderstandingSource.RULES, result.source)
        assertTrue(ai.asked.isEmpty())
    }
}
