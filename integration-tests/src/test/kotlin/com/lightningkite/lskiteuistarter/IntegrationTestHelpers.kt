// Test helpers for integration tests: real Lightning Server (RAM DB) + KiteUI frontend, no HTTP.
package com.lightningkite.lskiteuistarter

import com.lightningkite.kiteui.navigation.Page
import com.lightningkite.kiteui.navigation.PageNavigator
import com.lightningkite.kiteui.navigation.pageNavigator
import com.lightningkite.kiteui.OverrideOnly
import com.lightningkite.kiteui.testing.UiTestScope
import com.lightningkite.kiteui.testing.uiTest
import com.lightningkite.kiteui.views.Element
import com.lightningkite.kiteui.views.l2.navigatorView
import com.lightningkite.lightningserver.auth.GrantedScope
import com.lightningkite.lightningserver.runtime.ServerRuntime
import com.lightningkite.lightningserver.runtime.test.TestRunner
import com.lightningkite.lightningserver.runtime.test.execute
import com.lightningkite.lightningserver.runtime.test.test
import com.lightningkite.lightningserver.settings.set
import com.lightningkite.lskiteuistarter.data.UserEndpoints
import com.lightningkite.lskiteuistarter.sdk.LiveApi
import com.lightningkite.lskiteuistarter.sdk.apiOverride
import com.lightningkite.lskiteuistarter.sdk.currentSession
import com.lightningkite.lskiteuistarter.sdk.sessionToken
import com.lightningkite.reactive.context.await
import com.lightningkite.reactive.core.AppJob
import com.lightningkite.services.data.toEmailAddress
import com.lightningkite.services.database.Database
import com.lightningkite.services.email.EmailService
import com.lightningkite.services.database.insertOne

/**
 * Runs a KiteUI [uiTest] backed by a real Lightning Server with a RAM database.
 * The frontend talks to the server via [TestRunnerFetcher] — no HTTP involved.
 *
 * The [setup] block runs on the UI thread before the initial page is navigated to. Use it to seed
 * data and call [loginAs] so the session is established before any page guard checks the session.
 * Because the jvmSsr harness uses real (Unconfined) scheduling, wait for async results in [block]
 * with the built-in [UiTestScope.waitForText] / [UiTestScope.waitFor].
 *
 * @param initialPage The page to render initially.
 * @param setup Seeds data / logs in. Runs with [ServerRuntime] context before the page renders.
 * @param block The test body, with UI-driver helpers plus the [TestRunner] (use its `execute { }`
 *   for direct server work).
 */
fun integrationTest(
    initialPage: Page,
    setup: (suspend context(ServerRuntime) () -> Unit)? = null,
    block: suspend UiTestScope.(runner: TestRunner<*>) -> Unit,
) {
    Server.test(settings = {
        database set Database.Settings("ram")
        email set EmailService.Settings("test")
    }) {
        val runner = contextOf<TestRunner<*>>()
        val api = LiveApi(TestRunnerFetcher(runner))
        val navigator = PageNavigator { AutoRoutes }

        // The root view whose element `job` tree owns every reactive process / live-query
        // coroutine the rendered pages launch. Captured from the content receiver (the root Frame)
        // so the test's `finally` can shut it down and cancel those coroutines — see below.
        var rootView: Element? = null

        // Persistent subscription that keeps `currentSession` ACTIVE for the whole test — see the
        // comment where it's established below. Released in teardown.
        var sessionKeepAlive: (() -> Unit)? = null

        uiTest(
            content = {
                // Clean stale global state from previous tests. The sdk `currentSession` reactive and
                // AppScope coroutines outlive individual tests and hold references to old server
                // engines.
                apiOverride.value = null
                AppJob.children.forEach { it.cancel() }

                // Point the frontend at this test's in-process server. apiOverride is a reactive
                // Signal, so setting it forces the global `currentSession` reactive to recompute
                // against THIS test's server — otherwise a public (unauthenticated) test keeps a
                // session cached from a previous test's server/RAM-DB and seeded data appears
                // "missing".
                // The content receiver is the root Frame element; keep a handle for teardown.
                rootView = this as Element
                apiOverride.value = api
                context.pageNavigator = navigator

                // Keep `currentSession` ACTIVE for the whole test. Established BEFORE login so the
                // single reactive activation spans the session change loginAs() makes.
                // Without this, loginAs()'s await() adds a listener, reads the value, then removes
                // it — deactivating the reactive. When a rendered page later reads currentSession it
                // re-activates it, and that fresh startCalculation cancels the in-flight token
                // exchange (JobCancellationException -> getSelf fails -> null session). One-shot
                // pages such as HomePage then bounce to LoginPage. A persistent subscription
                // keeps the session cached and ready so page reads just attach without re-computing.
                sessionKeepAlive = currentSession.beginUse()

                navigatorView(navigator)
            },
        ) {
            try {
                // Seed data / log in BEFORE the page renders so the session resolves first.  Not in `content`:
                // blocking the UI thread there deadlocks the token fetch, which resumes on that thread.
                if (setup != null) execute { setup() }
                navigator.navigate(initialPage)
                block(runner)
            } finally {
                // Shut the root view down FIRST. The jvmSsr uiTest harness never tears the view
                // down, so every reactive process / KiteUI watch() live-query coroutine launched by
                // the rendered pages leaks past the test on the root element's `job` tree. Left
                // running, they accumulate across the suite and eventually starve later
                // permission-gated detail pages so their content never resolves in the wait window.
                // onShutdown() recursively cancels the whole element job tree, releasing them.
                @OptIn(OverrideOnly::class)
                rootView?.onShutdown()
                sessionKeepAlive?.invoke()
                apiOverride.value = null
                AppJob.children.forEach { it.cancel() }
            }
        }
    }
}

/** Creates a user directly in the database. */
context(_: ServerRuntime)
suspend fun createUser(name: String, role: UserRole = UserRole.User): User = Server.users.info.table().insertOne(
    User(email = "${name.substringBefore(' ').lowercase()}@example.com".toEmailAddress(), name = name, role = role)
)!!

/** Creates a real session for [user] and stores its token where LoginPage does. */
context(_: ServerRuntime)
suspend fun loginAs(user: User) {
    val (_, refreshToken) = UserAuth.session.newSession(
        subjectId = user._id,
        scopes = setOf(GrantedScope.root),
    )
    sessionToken set refreshToken.string
    // Wait for the session before the page renders; otherwise the page sees nobody logged in and leaves.
    checkNotNull(currentSession.await())
}
