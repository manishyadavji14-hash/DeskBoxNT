package io.deskboxnt.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopInputRouterTest {
    @Test
    fun routesUnicodeTextByCodePoint() {
        val events = mutableListOf<DesktopInputEvent>()
        val router = DesktopInputRouter(object : DesktopInputSink {
            override fun send(event: DesktopInputEvent) {
                events += event
            }
        })
        router.text(2, 99, "A\uD83D\uDE03")
        assertEquals(listOf('A'.code, 0x1f603), events.map { it.codePoint })
        assertEquals(listOf(DesktopInputKind.TEXT, DesktopInputKind.TEXT), events.map { it.kind })
    }

    @Test
    fun closedTranslationHooksExposeOnlyNativeArm64() {
        assertEquals(
            TranslationRoute.NATIVE_ARM64,
            ClosedTranslationHooks.routeFor(GuestMachine.ARM64),
        )
        assertEquals(TranslationRoute.UNAVAILABLE, ClosedTranslationHooks.routeFor(GuestMachine.X64))
        assertEquals(TranslationRoute.UNAVAILABLE, ClosedTranslationHooks.routeFor(GuestMachine.X86))
        assertEquals(null, ClosedTranslationHooks.prismEntrypoint())
        assertEquals(null, ClosedTranslationHooks.wow64Entrypoint())
    }
}
