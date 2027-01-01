package io.deskboxnt.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Fixed-width, pointer-free protocol shared by the Android host and native session. */
object DesktopWireProtocol {
    const val MAGIC = 0x544E4244
    const val MAJOR_VERSION = 1
    const val MINOR_VERSION = 0
    const val HEADER_BYTES = 24
    const val DISPLAY_CONFIG_BYTES = 24
    const val INPUT_EVENT_BYTES = 48
    const val MAX_PAYLOAD_BYTES = 1024 * 1024

    enum class MessageType(val wireId: Int) {
        HELLO(1),
        DISPLAY_CONFIG(2),
        DISPLAY_ACK(3),
        INPUT_EVENT(4),
        FRAME_READY(5),
        SESSION_STOP(6),
        ERROR(7),
        ;

        companion object {
            fun fromWireId(value: Int): MessageType = entries.firstOrNull { it.wireId == value }
                ?: throw ProtocolException("Unknown desktop message type $value")
        }
    }

    data class Packet(
        val type: MessageType,
        val flags: Int,
        val sequence: Long,
        val payload: ByteArray,
    )

    fun encode(packet: Packet): ByteArray {
        require(packet.flags in 0..0xffff) { "Protocol flags exceed 16 bits" }
        require(packet.sequence >= 0L) { "Protocol sequence must be non-negative" }
        require(packet.payload.size <= MAX_PAYLOAD_BYTES) { "Desktop payload is too large" }
        return ByteBuffer.allocate(HEADER_BYTES + packet.payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(MAGIC)
                putShort(MAJOR_VERSION.toShort())
                putShort(MINOR_VERSION.toShort())
                putShort(packet.type.wireId.toShort())
                putShort(packet.flags.toShort())
                putInt(packet.payload.size)
                putLong(packet.sequence)
                put(packet.payload)
            }
            .array()
    }

    fun decode(bytes: ByteArray): Packet {
        if (bytes.size < HEADER_BYTES) throw ProtocolException("Desktop packet header is truncated")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) throw ProtocolException("Desktop packet magic is invalid")
        val major = buffer.short.toInt() and 0xffff
        val minor = buffer.short.toInt() and 0xffff
        if (major != MAJOR_VERSION || minor > MINOR_VERSION) {
            throw ProtocolException("Unsupported desktop protocol $major.$minor")
        }
        val type = MessageType.fromWireId(buffer.short.toInt() and 0xffff)
        val flags = buffer.short.toInt() and 0xffff
        val payloadBytes = buffer.int
        if (payloadBytes !in 0..MAX_PAYLOAD_BYTES) {
            throw ProtocolException("Desktop payload length is invalid")
        }
        if (bytes.size != HEADER_BYTES + payloadBytes) {
            throw ProtocolException("Desktop packet length does not match its header")
        }
        val sequence = buffer.long
        if (sequence < 0L) throw ProtocolException("Desktop packet sequence is invalid")
        return Packet(type, flags, sequence, ByteArray(payloadBytes).also(buffer::get))
    }

    fun encodeDisplayConfiguration(configuration: DesktopDisplayConfiguration): ByteArray =
        ByteBuffer.allocate(DISPLAY_CONFIG_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(configuration.width)
                putInt(configuration.height)
                putInt(configuration.dpi)
                putInt(configuration.refreshMilliHertz)
                putInt(configuration.generation)
                putInt(configuration.orientationDegrees)
            }
            .array()

    fun decodeDisplayConfiguration(payload: ByteArray): DesktopDisplayConfiguration {
        if (payload.size != DISPLAY_CONFIG_BYTES) {
            throw ProtocolException("Display configuration has the wrong size")
        }
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        return DesktopDisplayConfiguration(
            width = buffer.int,
            height = buffer.int,
            dpi = buffer.int,
            refreshMilliHertz = buffer.int,
            generation = buffer.int,
            orientationDegrees = buffer.int,
        ).validated()
    }

    fun encodeInputEvent(event: DesktopInputEvent): ByteArray =
        ByteBuffer.allocate(INPUT_EVENT_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putShort(event.kind.wireId.toShort())
                putShort(event.flags.toShort())
                putInt(event.deviceId)
                putLong(event.timestampNanos)
                putInt(event.xFixed)
                putInt(event.yFixed)
                putInt(event.deltaXFixed)
                putInt(event.deltaYFixed)
                putInt(event.valueA)
                putInt(event.valueB)
                putInt(event.codePoint)
                putInt(0)
            }
            .array()

    fun decodeInputEvent(payload: ByteArray): DesktopInputEvent {
        if (payload.size != INPUT_EVENT_BYTES) throw ProtocolException("Input event has the wrong size")
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val kind = DesktopInputKind.fromWireId(buffer.short.toInt() and 0xffff)
        val flags = buffer.short.toInt() and 0xffff
        val event = DesktopInputEvent(
            kind = kind,
            flags = flags,
            deviceId = buffer.int,
            timestampNanos = buffer.long,
            xFixed = buffer.int,
            yFixed = buffer.int,
            deltaXFixed = buffer.int,
            deltaYFixed = buffer.int,
            valueA = buffer.int,
            valueB = buffer.int,
            codePoint = buffer.int,
        )
        val reserved = buffer.int
        if (reserved != 0) throw ProtocolException("Input event reserved field is nonzero")
        return event.validated()
    }

    fun toFixed16(value: Float): Int {
        require(value.isFinite()) { "Pointer coordinate must be finite" }
        val scaled = value.toDouble() * FIXED_ONE
        require(scaled in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
            "Pointer coordinate exceeds fixed-point range"
        }
        return scaled.roundToInt()
    }

    fun fromFixed16(value: Int): Float = value / FIXED_ONE.toFloat()

    private const val FIXED_ONE = 65_536.0
}

class ProtocolException(message: String) : IllegalArgumentException(message)
