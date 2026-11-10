package ec.mnexo.listening

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Las frases de entrada son transcripciones REALES del oído de MNEXO (NVIDIA FastConformer) cuando
 * se le dice "Oye MNEXO" de distintas formas: así escribe el nombre en la práctica.
 */
class WakeWordTest {

    private fun call(text: String, name: String = "MNEXO") = WakeWord.find(text, name)

    @Test
    fun reconoceElNombreComoLoEscribeElOido() {
        listOf(
            "yeré el Nexo", "yereme Nexo", "Oye Mexo", "oye Nexo", "En Meexo.", "Enexo", "ye mi Nexo",
            "Óyeme nexo", "o de nexo",
        ).forEach { assertEquals("", assertNotNull(call(it), it).command, it) }
    }

    @Test
    fun separaLaOrdenDichaEnLaMismaFrase() {
        assertEquals("como quedó el Barcelona.", call("ye Neéxo como quedó el Barcelona.")?.command)
        assertEquals("como quedó el Barcelona.", call("Mexo como quedó el Barcelona.")?.command)
        assertEquals("que horara es", call("Hola en Mexo, ¿ que horara es")?.command)
    }

    @Test
    fun noSeActivaConFrasesComunes() {
        listOf(
            "como quedó el Barcelona", "qué hora es", "el sexo del bebé", "lee el texto", "mañana es lunes",
            "ayer fui al mercado con mi vecina",
        ).forEach { assertNull(call(it), it) }
    }

    @Test
    fun elNombreTieneQueEstarAlComienzo() {
        // Si alguien lo menciona a mitad de una conversación, no es un llamado.
        assertNull(call("le estaba contando a mi hija que el nexo es muy útil"))
    }

    @Test
    fun funcionaConOtrosNombres() {
        assertEquals("qué hora es", call("Oye Rosa, qué hora es", name = "Rosa")?.command)
        assertNull(call("Oye Rosa, qué hora es", name = "Clara"))
        assertEquals(listOf("mnexo", "emnexo", "nexo"), WakeWord.spokenForms("MNEXO"))
        assertEquals(listOf("clara"), WakeWord.spokenForms("Clara"))
    }
}
