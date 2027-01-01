package io.deskboxnt.desktop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DesktopWireProtocolTest {
    @Test
    fun packetRoundTripPreservesEnvelopeAndPayload() {
        val original = DesktopWireProtocol.Packet(
            type = DesktopWireProtocol.MessageType.INPUT_EVENT,
            flags = 0x1234,
            sequence = 77,
            payload = byteArrayOf(1, 2, 3, 4),
        )
        val decoded = DesktopWireProtocol.decode(DesktopWireProtocol.encode(original))
        assertEquals(original.type, decoded.type)
        assertEquals(original.flags, decoded.flags)
        assertEquals(original.sequence, decoded.sequence)
        assertArrayEquals(original.payload, decoded.payload)
    }

    @Test
    fun rejectsPacketWhoseLengthDoesNotMatchHeader() {
        val bytes = DesktopWireProtocol.encode(
            DesktopWireProtocol.Packet(
                DesktopWireProtocol.MessageType.HELLO,
                0,
                1,
                byteArrayOf(9),
            ),
        )
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(12, 99)
        assertThrows(ProtocolException::class.java) { DesktopWireProtocol.decode(bytes) }
    }

    @Test
    fun rejectsUnknownNewerMajorVersion() {
        val bytes = DesktopWireProtocol.encode(
            DesktopWireProtocol.Packet(
                DesktopWireProtocol.MessageType.HELLO,
                0,
                1,
                ByteArray(0),
            ),
        )
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(4, 2)
        assertThrows(ProtocolException::class.java) { DesktopWireProtocol.decode(bytes) }
    }

    @Test
    fun displayConfigurationRoundTripIsStrict() {
        val expected = DesktopDisplayConfiguration(
            width = 2400,
            height = 1080,
            dpi = 420,
            refreshMilliHertz = 120_000,
            generation = 3,
            orientationDegrees = 90,
        )
        assertEquals(
            expected,
            DesktopWireProtocol.decodeDisplayConfiguration(
                DesktopWireProtocol.encodeDisplayConfiguration(expected),
            ),
        )
    }

    @Test
    fun inputEventRoundTripPreservesFixedPointFields() {
        val expected = DesktopInputEvent(
            kind = DesktopInputKind.POINTER_RELATIVE,
            flags = DesktopInputFlags.FROM_MOUSE,
            deviceId = 5,
            timestampNanos = 123_000,
            deltaXFixed = DesktopWireProtocol.toFixed16(2.5f),
            deltaYFixed = DesktopWireProtocol.toFixed16(-1.25f),
        )
        assertEquals(
            expected,
            DesktopWireProtocol.decodeInputEvent(DesktopWireProtocol.encodeInputEvent(expected)),
        )
        assertEquals(2.5f, DesktopWireProtocol.fromFixed16(expected.deltaXFixed), 0.0001f)
    }
}
