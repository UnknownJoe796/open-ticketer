package com.lightningkite.lskiteuistarter

import com.lightningkite.kiteui.exceptions.installLsError
import com.lightningkite.kiteui.exceptions.installSmartHandlers
import com.lightningkite.kiteui.models.*
import com.lightningkite.kiteui.navigation.PageNavigator
import com.lightningkite.kiteui.views.ViewWriter
import com.lightningkite.kiteui.views.direct.confirmDanger
import com.lightningkite.kiteui.views.l2.appNav
import com.lightningkite.lskiteuistarter.sdk.*
import com.lightningkite.lskiteuistarter.utils.*
import com.lightningkite.reactive.context.*
import com.lightningkite.reactive.core.AppScope
import com.lightningkite.reactive.core.Signal

val defaultTheme = Theme.flat2("default", Angle(0.55f))
val appTheme = Signal(defaultTheme)

// Notification Items
val fcmToken: Signal<String?> = Signal(null)
val setFcmToken =
    { token: String -> fcmToken.value = token } //This is for iOS. It is used in the iOS app. Do not remove.

fun ViewWriter.app(navigator: PageNavigator) {
    context.exceptionHandlers.installSmartHandlers()
    context.exceptionHandlers.installLsError()
    context.exceptionHandlers.installLoggedOutErrors()

    AppScope.reactiveSuspending {
        if (currentSession() == null) return@reactiveSuspending
        when (notificationPermissions()) {
            false -> {}
            true -> fcmSetup()
            null -> context.confirmDanger(
                "Send notifications?",
                "Open Ticketer would like to send you notifications.",
                "Allow"
            ) {
                requestNotificationPermissions()
            }
        }
    }

    checkAppVersion()

    appNav(navigator) {
        appName = "Open Ticketer"
        ::navItems {
            listOf(
                NavLink(title = "Home", icon = Icon.home) { HomePage() },
                NavLink(title = "Organizations", icon = Icon.list) { OrganizationsPage() },
            )
        }

        ::exists {
            navigator.currentPage() !is UseFullPage
        }
    }
}

interface UseFullPage
