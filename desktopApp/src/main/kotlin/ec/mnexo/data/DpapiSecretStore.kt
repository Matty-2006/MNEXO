package ec.mnexo.data

import com.sun.jna.platform.win32.Crypt32Util
import ec.mnexo.data.settings.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Secreto cifrado con DPAPI, ligado a la cuenta de Windows del usuario: solo esa persona, en ese
 * equipo, puede leerlo.
 */
class DpapiSecretStore(private val file: File) : SecretStore {

    override suspend fun load(): String? = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext null
        try {
            Crypt32Util.cryptUnprotectData(file.readBytes()).decodeToString()
        } catch (e: Exception) {
            // Archivo dañado o de otro usuario: hay que escribir la clave de nuevo en Ajustes.
            System.err.println("MNEXO: no se pudo leer la clave guardada; se descarta: $e")
            file.delete()
            null
        }
    }

    override suspend fun save(value: String) = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(Crypt32Util.cryptProtectData(value.encodeToByteArray()))
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
        Unit
    }

    override suspend fun delete() = withContext(Dispatchers.IO) {
        file.delete()
        Unit
    }
}
