package com.tdocs.gateway.ui

import android.view.View

interface Screen {
    val view: View
    fun refresh()
    fun refreshIfNeeded() {}
    fun refreshIfNeeded(force: Boolean) {}
    fun release() {}
}
