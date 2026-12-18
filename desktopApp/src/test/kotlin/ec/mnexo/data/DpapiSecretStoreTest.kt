package ec.mnexo.data

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** Prueba real en Windows: la clave se guarda cifrada con DPAPI y se recupera. */
class DpapiSecretStoreTest {

    private val temp: File = Files.createTempDirectory("mnexo-secret").toFile()

    @AfterTest
    fun cleanUp() {
        temp.deleteRecursively()
    }

    @Test
    fun laClaveSeGuardaCifradaYSeRecupera(): Unit = runBlocking {
        val file = File(temp, "cloud_key.bin")
        val store = DpapiSecretStore(file)

        store.save("AIza-clave-de-prueba")

        assertFalse(file.readBytes().decodeToString().contains("AIza-clave-de-prueba"))
        assertEquals("AIza-clave-de-prueba", DpapiSecretStore(file).load())

        store.delete()
        assertNull(store.load())
    }

    @Test
    fun unArchivoDanadoSeDescarta(): Unit = runBlocking {
        val file = File(temp, "cloud_key.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        assertNull(DpapiSecretStore(file).load())
        assertFalse(file.exists())
    }
}
