package com.kaan.sozakisi

import kotlinx.coroutines.flow.MutableStateFlow

/** Canlı altyazı servisi ile ekran arasındaki köprü. */
object CaptionBus {
    val lines = MutableStateFlow<List<String>>(emptyList())
    val partial = MutableStateFlow("")
    val running = MutableStateFlow(false)
    val status = MutableStateFlow<String?>(null)
    val silent = MutableStateFlow(false)

    fun addFinal(t: String) {
        val clean = t.trim().replaceFirstChar { it.uppercase() }
        if (clean.isEmpty()) return
        lines.value = lines.value + clean
    }

    fun clear() {
        lines.value = emptyList()
        partial.value = ""
        status.value = null
        silent.value = false
    }
}
