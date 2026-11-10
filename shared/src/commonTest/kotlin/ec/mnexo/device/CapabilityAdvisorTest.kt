package ec.mnexo.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CapabilityAdvisorTest {

    private fun pc(ramMb: Long, cores: Int = 8) = DeviceProfile(ramMb, cores, DevicePlatform.DESKTOP)

    @Test
    fun unaPcDe7GbUsaElModeloLiviano() {
        // La PC de desarrollo: Ryzen 5 5500U, 7,3 GB de RAM, 12 hilos.
        val device = pc(ramMb = 7_514, cores = 12)

        assertEquals(listOf("qwen2.5:1.5b"), CapabilityAdvisor.candidatesFor(device).map { it.name })
        assertEquals("qwen2.5:1.5b", CapabilityAdvisor.recommendedFor(device)?.name)
        assertEquals("7,3 GB de memoria y 12 núcleos", device.describe())
    }

    @Test
    fun unaPcPotentePruebaPrimeroElModeloMejor() {
        val candidates = CapabilityAdvisor.candidatesFor(pc(ramMb = 32_768))

        assertEquals(listOf("qwen2.5:7b", "qwen2.5:1.5b"), candidates.map { it.name })
        // Pero se recomienda descargar el liviano: es el que seguro responde rápido.
        assertEquals("qwen2.5:1.5b", CapabilityAdvisor.recommendedFor(pc(ramMb = 32_768))?.name)
    }

    @Test
    fun conPocaMemoriaSeQuedaEnElNivelBasicoYExplicaPorQue() {
        val device = pc(ramMb = 4_096)

        assertTrue(CapabilityAdvisor.candidatesFor(device).isEmpty())
        assertNull(CapabilityAdvisor.recommendedFor(device))
        assertTrue("6,0 GB" in CapabilityAdvisor.basicReason(device))
    }

    @Test
    fun conPocosNucleosSeQuedaEnElNivelBasico() {
        assertTrue(CapabilityAdvisor.candidatesFor(pc(ramMb = 16_384, cores = 2)).isEmpty())
    }

    @Test
    fun elCelularUsaPorAhoraElNivelBasico() {
        val phone = DeviceProfile(totalRamMb = 8_192, cpuCores = 8, platform = DevicePlatform.ANDROID)

        assertTrue(CapabilityAdvisor.candidatesFor(phone).isEmpty())
        assertTrue("celular" in CapabilityAdvisor.basicReason(phone))
    }

    @Test
    fun laMemoriaSeEscribeConComaDecimal() {
        assertEquals("2,0 GB", DeviceProfile.gigabytes(2_048))
        assertEquals("1,5 GB", DeviceProfile.gigabytes(1_536))
        assertEquals("15,6 GB", DeviceProfile.gigabytes(15_974))
    }
}
