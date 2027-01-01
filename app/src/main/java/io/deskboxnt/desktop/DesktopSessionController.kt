package io.deskboxnt.desktop

import android.view.Surface
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DesktopSessionStatus {
    DETACHED,
    WAITING_FOR_TRANSPORT,
    SURFACE_READY,
    STOPPED,
    FAILED,
}

data class DesktopSessionState(
    val status: DesktopSessionStatus = DesktopSessionStatus.DETACHED,
    val display: DesktopDisplayConfiguration? = null,
    val detail: String = "",
)

interface DesktopPacketTransport {
    val isOpen: Boolean
    fun send(packet: ByteArray)
    fun close()
}

/**
 * Owns the Android-facing side of a desktop session. It does not launch arbitrary guest paths;
 * a later signed session service must supply the validated transport and broker implementations.
 */
class DesktopSessionController(
    private val transport: DesktopPacketTransport,
    private val gpuBroker: DesktopGpuBroker? = null,
    private val audioBroker: DesktopAudioBroker? = null,
) : DesktopSessionBridge {
    private val sequence = AtomicLong(0L)
    private val mutableState = MutableStateFlow(DesktopSessionState())
    val state: StateFlow<DesktopSessionState> = mutableState.asStateFlow()

    override fun onSurfaceAvailable(
        surface: Surface,
        configuration: DesktopDisplayConfiguration,
    ) {
        configuration.validated()
        if (!surface.isValid) {
            fail("Android supplied an invalid desktop surface")
            return
        }
        gpuBroker?.attachSurface(surface, configuration)
        publishDisplay(configuration)
    }

    override fun onDisplayConfigurationChanged(configuration: DesktopDisplayConfiguration) {
        configuration.validated()
        gpuBroker?.resize(configuration)
        publishDisplay(configuration)
    }

    override fun onSurfaceDestroyed() {
        gpuBroker?.detachSurface()
        mutableState.value = DesktopSessionState(DesktopSessionStatus.DETACHED)
    }

    override fun send(event: DesktopInputEvent) {
        if (!transport.isOpen) return
        val payload = DesktopWireProtocol.encodeInputEvent(event.validated())
        sendPacket(DesktopWireProtocol.MessageType.INPUT_EVENT, payload)
    }

    override fun requestStop() {
        if (transport.isOpen) {
            runCatching {
                sendPacket(DesktopWireProtocol.MessageType.SESSION_STOP, ByteArray(0))
            }
        }
        runCatching { audioBroker?.stopPlayback() }
        runCatching { audioBroker?.close() }
        runCatching { gpuBroker?.close() }
        runCatching { transport.close() }
        mutableState.value = DesktopSessionState(DesktopSessionStatus.STOPPED)
    }

    private fun publishDisplay(configuration: DesktopDisplayConfiguration) {
        if (!transport.isOpen) {
            mutableState.value = DesktopSessionState(
                status = DesktopSessionStatus.WAITING_FOR_TRANSPORT,
                display = configuration,
                detail = "The desktop transport is not connected.",
            )
            return
        }
        try {
            sendPacket(
                DesktopWireProtocol.MessageType.DISPLAY_CONFIG,
                DesktopWireProtocol.encodeDisplayConfiguration(configuration),
            )
            mutableState.value = DesktopSessionState(
                status = DesktopSessionStatus.SURFACE_READY,
                display = configuration,
            )
        } catch (error: Exception) {
            fail(error.message ?: error.javaClass.simpleName)
        }
    }

    private fun sendPacket(type: DesktopWireProtocol.MessageType, payload: ByteArray) {
        val next = sequence.incrementAndGet()
        check(next > 0L) { "Desktop protocol sequence overflow" }
        transport.send(
            DesktopWireProtocol.encode(
                DesktopWireProtocol.Packet(
                    type = type,
                    flags = 0,
                    sequence = next,
                    payload = payload,
                ),
            ),
        )
    }

    private fun fail(detail: String) {
        mutableState.value = DesktopSessionState(
            status = DesktopSessionStatus.FAILED,
            display = mutableState.value.display,
            detail = detail.take(400),
        )
    }
}
