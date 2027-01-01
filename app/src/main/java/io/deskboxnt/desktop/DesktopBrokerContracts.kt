package io.deskboxnt.desktop

import android.view.Surface

/** Host-side contracts only. Implementations remain isolated from the activity process. */
interface DesktopGpuBroker {
    val protocolMajorVersion: Int
    fun attachSurface(surface: Surface, configuration: DesktopDisplayConfiguration)
    fun resize(configuration: DesktopDisplayConfiguration)
    fun detachSurface()
    fun close()
}

interface DesktopAudioBroker {
    val sampleRateHertz: Int
    val channelCount: Int
    fun startPlayback()
    fun stopPlayback()
    fun close()
}

enum class GuestMachine {
    ARM64,
    X64,
    X86,
}

enum class TranslationRoute {
    NATIVE_ARM64,
    PRISM_X64,
    WOW64_X86,
    UNAVAILABLE,
}

interface WindowsTranslationHooks {
    fun routeFor(machine: GuestMachine): TranslationRoute
    fun prismEntrypoint(): String?
    fun wow64Entrypoint(): String?
}

/** Safe default until signed Prism/WoW64 discovery and validation are implemented. */
object ClosedTranslationHooks : WindowsTranslationHooks {
    override fun routeFor(machine: GuestMachine): TranslationRoute = when (machine) {
        GuestMachine.ARM64 -> TranslationRoute.NATIVE_ARM64
        GuestMachine.X64,
        GuestMachine.X86 -> TranslationRoute.UNAVAILABLE
    }

    override fun prismEntrypoint(): String? = null
    override fun wow64Entrypoint(): String? = null
}

interface DesktopInputSink {
    fun send(event: DesktopInputEvent)
}

interface DesktopSurfaceSink {
    fun onSurfaceAvailable(surface: Surface, configuration: DesktopDisplayConfiguration)
    fun onDisplayConfigurationChanged(configuration: DesktopDisplayConfiguration)
    fun onSurfaceDestroyed()
}

interface DesktopSessionBridge : DesktopInputSink, DesktopSurfaceSink {
    fun requestStop()
}
