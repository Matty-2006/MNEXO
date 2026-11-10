package ec.mnexo.understanding

import ec.mnexo.device.desktopDeviceProfile
import ec.mnexo.understanding.IntentType.CALL
import ec.mnexo.understanding.IntentType.CONTRAST_ON
import ec.mnexo.understanding.IntentType.CREATE_DOCUMENT
import ec.mnexo.understanding.IntentType.HELP
import ec.mnexo.understanding.IntentType.OPEN_SETTINGS
import ec.mnexo.understanding.IntentType.REPEAT
import ec.mnexo.understanding.IntentType.REPEAT_SLOWER
import ec.mnexo.understanding.IntentType.SEND_MESSAGE
import ec.mnexo.understanding.IntentType.SPEAK_FASTER
import ec.mnexo.understanding.IntentType.STOP
import ec.mnexo.understanding.IntentType.TEXT_BIGGER
import ec.mnexo.understanding.IntentType.TEXT_SMALLER
import ec.mnexo.understanding.IntentType.THANKS
import ec.mnexo.understanding.IntentType.UNKNOWN
import ec.mnexo.understanding.IntentType.WHAT_DATE
import ec.mnexo.understanding.IntentType.WHAT_TIME
import ec.mnexo.understanding.IntentType.WHO_ARE_YOU
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Evaluación con el Ollama REAL de este equipo: frases dichas "con sus propias palabras", que el
 * catálogo del nivel 1 no cubre bien. Compara la precisión del nivel 1 solo contra nivel 1 + IA.
 *
 * No corre en las pruebas normales (tarda y necesita Ollama). Para ejecutarla:
 *   ./gradlew :shared:jvmTest -PmnexoOllamaReal=true --tests "*OllamaRealEvaluationTest*"
 */
class OllamaRealEvaluationTest {

    /** Frase y la intención correcta. */
    private val bank: List<Pair<String, IntentType>> = listOf(
        "oiga no alcanzo a distinguir lo que sale escrito" to TEXT_BIGGER,
        "ponga todo más grandote que no veo nada" to TEXT_BIGGER,
        "las letras están enormes, achíquelas un poquito" to TEXT_SMALLER,
        "me cuesta ver, ponga los colores más fuertes" to CONTRAST_ON,
        "mijo no le cogí nada de lo que dijo" to REPEAT_SLOWER,
        "hábleme más calmado que me pierdo" to REPEAT_SLOWER,
        "uy qué lento habla, apúrese un poquito" to SPEAK_FASTER,
        "cómo dice, no le escuché bien" to REPEAT,
        "ya no quiero escucharte más" to STOP,
        "cuánto falta para el mediodía" to WHAT_TIME,
        "a cuántos estamos hoy" to WHAT_DATE,
        "y usted quién vendría a ser" to WHO_ARE_YOU,
        "no sé para qué sirve este aparato" to HELP,
        "quiero cambiar cómo funciona usted" to OPEN_SETTINGS,
        "quiero hablar con mi hijo Pedro" to CALL,
        "avísale a mi nieta que ya llegué" to SEND_MESSAGE,
        "necesito pedirle al municipio un certificado" to CREATE_DOCUMENT,
        "Dios le pague por la paciencia" to THANKS,
        "ayer fui al mercado con mi vecina" to UNKNOWN,
        "no repitas eso por favor" to UNKNOWN,
        "cómo le fue al Barcelona el domingo" to IntentType.SPORTS_RESULT,
        "sabe si ganó la Liga" to IntentType.SPORTS_RESULT,
        "qué es la fotosíntesis" to IntentType.GENERAL_QUESTION,
        "por qué se celebra el día de los difuntos" to IntentType.GENERAL_QUESTION,
    )

    /** Preguntas reales de punta a punta: internet real (ESPN, Wikipedia) + la IA local de este equipo. */
    @Test
    fun preguntasRealesConInternet() = runBlocking<Unit> {
        if (System.getProperty("mnexo.ollama.real") != "true") return@runBlocking
        val ai = OllamaLocalAi(desktopDeviceProfile())
        ai.check()
        val knowledge = ec.mnexo.knowledge.KnowledgeService(ec.mnexo.knowledge.HttpJsonFetcher(), ai)
        val tiered = TieredUnderstander(RuleBasedUnderstander(), ai) { true }
        val questions = listOf(
            "¿cómo quedó el Barcelona?", "cómo le fue a Emelec", "contra quién juega Liga de Quito",
            "y el Real Madrid?", "cómo quedó la Tri",
            "¿quién fue Eloy Alfaro?", "cuál es la capital de Australia", "qué es la fotosíntesis",
            "en qué año llegó el hombre a la luna",
        )
        for (q in questions) {
            val started = System.nanoTime()
            val understanding = tiered.understand(q)
            val question = when (understanding.intent) {
                IntentType.SPORTS_RESULT -> ec.mnexo.knowledge.Question.Sports(q, understanding.slots["equipo"])
                IntentType.GENERAL_QUESTION -> ec.mnexo.knowledge.Question.General(q, understanding.slots["tema"])
                else -> null
            }
            val answer = question?.let { knowledge.answer(it) } ?: "(entendido como ${understanding.intent})"
            val ms = (System.nanoTime() - started) / 1_000_000
            println("[$ms ms] [${understanding.intent} ${understanding.slots}] $q\n    → $answer")
        }
    }

    @Test
    fun precisionConLaIaRealDeEsteEquipo() = runBlocking<Unit> {
        if (System.getProperty("mnexo.ollama.real") != "true") return@runBlocking
        val ai = OllamaLocalAi(desktopDeviceProfile())
        ai.check()
        val status = ai.status.value
        println("Estado de la IA: $status")
        assertTrue(status is LocalAiStatus.Ready, "La IA debe estar lista: ${status.describe()}")

        val rules = RuleBasedUnderstander()
        val tiered = TieredUnderstander(rules, ai) { true }
        var rulesOk = 0
        var tieredOk = 0
        var askedAi = 0
        val latencies = mutableListOf<Long>()
        for ((phrase, expected) in bank) {
            val quick = rules.understand(phrase)
            val started = System.nanoTime()
            val result = tiered.understand(phrase)
            val ms = (System.nanoTime() - started) / 1_000_000
            if (result.source == UnderstandingSource.LOCAL_AI) {
                askedAi++
                latencies += ms
            }
            if (quick.intent == expected) rulesOk++
            if (result.intent == expected) tieredOk++
            val mark = if (result.intent == expected) "OK " else "MAL"
            println("$mark [${result.source}] ${ms} ms  \"$phrase\" -> ${result.intent} ${result.slots} (esperado $expected; reglas: ${quick.intent})")
        }
        val sorted = latencies.sorted()
        println("----")
        println("Nivel 1 solo:       $rulesOk/${bank.size}")
        println("Nivel 1 + IA local: $tieredOk/${bank.size}  (la IA respondió $askedAi frases)")
        if (sorted.isNotEmpty()) println("Tiempo de la IA: mediana ${sorted[sorted.size / 2]} ms, máximo ${sorted.last()} ms")
        assertTrue(tieredOk > rulesOk, "La IA debe mejorar la comprensión de frases libres")
    }
}
