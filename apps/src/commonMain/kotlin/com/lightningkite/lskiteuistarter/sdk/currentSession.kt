package com.lightningkite.lskiteuistarter.sdk

import com.lightningkite.kiteui.exceptions.*
import com.lightningkite.kiteui.reactive.PersistentProperty
import com.lightningkite.kiteui.suppressConnectivityIssues
import com.lightningkite.lightningserver.LsErrorException
import com.lightningkite.lightningserver.auth.accessToken
import com.lightningkite.lskiteuistarter.fcmToken
import com.lightningkite.reactive.context.invoke
import com.lightningkite.reactive.context.reactiveSuspending
import com.lightningkite.reactive.core.*
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException


val sessionToken = PersistentProperty<String?>("sessionToken", null)

val currentSession: Reactive<UserSession?> = rememberSuspending {
    val token = sessionToken() ?: return@rememberSuspending null
    val api = apiOverride() ?: selectedApi().api

    val accessToken = api.userAuth.accessToken(token)
    val authApi = api.withMetadata { set("Authorization", accessToken()) }
    val self = try {
        authApi.userAuth.getSelf()
    } catch (e: LsErrorException) {
        // Expired or damaged sessions and deleted accounts all mean signing in again.  Other errors may pass.
        if (e.error.http in setOf(400, 401, 403, 404)) return@rememberSuspending null
        throw e
    }
    UserSession(
        api = authApi,
        userId = self._id,
    )
}.also { currentSession ->
    AppScope.reactiveSuspending {
        val s = currentSession() ?: run {
            deregisterToken()
            return@reactiveSuspending
        }
        suppressConnectivityIssues {
            fcmToken()?.takeIf { it.isNotEmpty() }?.let {
                s.api.fcmToken.registerToken(it)
            }
        }
    }
}

val currentSessionFailed = BasicListenable()
val currentSessionNotNull = remember {
    val result = currentSession()
    if (result == null) {
        currentSessionFailed.invokeAll()
        launch { deregisterToken() }
        throw CancellationException("No session found")
    }
    result
}

suspend fun deregisterToken() {
    val api: Api = apiOverride() ?: selectedApi().api
    suppressConnectivityIssues {
        fcmToken()?.takeIf { it.isNotEmpty() }?.let { api.fcmToken.clearToken(it) }
    }
}

fun ExceptionHandlersTree.installLoggedOutErrors() {
    this += ExceptionToMessage<LsErrorException>(priority = 3.0f) { exception ->
        if (exception.error.message != "Session has been terminated.") return@ExceptionToMessage null
        currentSessionFailed.invokeAll()
        ExceptionMessage(
            "Logged Out",
            "You have been logged out, you will be redirected to the Landing page.",
        )
    }
}
