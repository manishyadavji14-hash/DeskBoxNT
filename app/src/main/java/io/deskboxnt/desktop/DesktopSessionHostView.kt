package io.deskboxnt.desktop

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout

/** Android host container for the real SurfaceView. It draws no simulated Windows UI. */
class DesktopSessionHostView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    val desktopSurface = DesktopSurfaceView(context).also { surface ->
        addView(
            surface,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
    }

    var sessionBridge: DesktopSessionBridge?
        get() = desktopSurface.sessionBridge
        set(value) {
            desktopSurface.sessionBridge = value
        }

    var pointerMode: PointerMode
        get() = desktopSurface.pointerMode
        set(value) {
            desktopSurface.pointerMode = value
        }

    fun updateRenderPreferences(preferences: RenderPreferences) {
        desktopSurface.renderPreferences = preferences
        desktopSurface.refreshDisplayConfiguration()
    }

    fun requestCapturedMouse() {
        desktopSurface.requestFocus()
        desktopSurface.requestPointerCapture()
    }

    fun releaseCapturedMouse() {
        desktopSurface.releasePointerCapture()
    }
}
