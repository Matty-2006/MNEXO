package ec.mnexo.device

import java.lang.management.ManagementFactory

/** Mide la PC: RAM total (vía la JVM, sin comandos externos) y núcleos del procesador. */
fun desktopDeviceProfile(): DeviceProfile {
    val totalBytes = (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)
        ?.totalMemorySize
        ?: Runtime.getRuntime().maxMemory()
    return DeviceProfile(
        totalRamMb = totalBytes / (1024 * 1024),
        cpuCores = Runtime.getRuntime().availableProcessors(),
        platform = DevicePlatform.DESKTOP,
    )
}
