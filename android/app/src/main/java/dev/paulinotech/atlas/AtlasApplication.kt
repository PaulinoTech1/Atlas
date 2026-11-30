package dev.paulinotech.atlas

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.StrictMode
import dev.paulinotech.atlas.telemetry.TelemetryRepository

/** Application-owned storage survives Activity recreation without retaining an Activity. */
class AtlasApplication : Application() {
    val telemetry: TelemetryRepository by lazy { TelemetryRepository(this) }

    override fun onCreate() {
        super.onCreate()
        // Debug-only StrictMode: catches cleartext sockets, leaked sockets/files, and unsafe URI exposures early
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectCleartextNetwork()
                    .detectLeakedClosableObjects()
                    .detectFileUriExposure()
                    .penaltyLog()
                    .build()
            )
        }
    }
}
