package io.deskboxnt

import android.app.Application

class DeskBoxApplication : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }
}
