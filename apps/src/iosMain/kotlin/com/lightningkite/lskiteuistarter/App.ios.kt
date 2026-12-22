package com.lightningkite.lskiteuistarter

import com.lightningkite.kiteui.navigation.PageNavigator
import com.lightningkite.kiteui.views.setup
import platform.UIKit.UIViewController

fun root(viewController: UIViewController) {
    viewController.setup(appTheme) { app(PageNavigator { AutoRoutes }) }
}
