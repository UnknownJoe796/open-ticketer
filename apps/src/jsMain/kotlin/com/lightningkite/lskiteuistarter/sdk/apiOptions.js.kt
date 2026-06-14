package com.lightningkite.lskiteuistarter.sdk

import kotlinx.browser.window

actual fun getDefaultServerBackend(): ApiOption {
    val host = window.location.hostname
    return when {
        host.contains("ivieleague") -> ApiOption.Production
//        host.contains("staging") -> ApiOption.Staging
        host.contains("localhost") -> ApiOption.SameServer
        else -> ApiOption.Local
//        else -> ApiOption.Production
    }
}