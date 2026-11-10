package ec.mnexo.device

import android.app.ActivityManager
import android.content.Context

/** Mide el celular: RAM total según Android y núcleos del procesador. */
fun androidDeviceProfile(context: Context): DeviceProfile {
    val memory = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
    return DeviceProfile(
        totalRamMb = memory.totalMem / (1024 * 1024),
        cpuCores = Runtime.getRuntime().availableProcessors(),
        platform = DevicePlatform.ANDROID,
    )
}
