package com.zapret.tv.ui

import android.app.Activity

/** No-op in the Stable release; diagnostics are a Developer-only feature. */
internal object DiagnosticsDialog {
    fun show(activity: Activity) = Unit
    fun configure(activity: Activity) = Unit
}
