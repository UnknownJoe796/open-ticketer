package com.lightningkite.lskiteuistarter.data

import com.lightningkite.lightningserver.auth.noAuth
import com.lightningkite.lightningserver.auth.require
import com.lightningkite.lightningserver.definition.builder.ServerBuilder
import com.lightningkite.lightningserver.typed.ApiHttpHandler
import com.lightningkite.lightningserver.typed.ModelRestEndpoints
import com.lightningkite.lightningserver.typed.auth
import com.lightningkite.lightningserver.typed.modelInfo
import com.lightningkite.lightningserver.http.post
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.lskiteuistarter.UserAuth.RoleCache.userRole
import com.lightningkite.services.database.*
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

object EventSurveyEndpoints : ServerBuilder() {

    @Serializable
    data class Input(
        val eventId: String,
        val metExpectations: Boolean,
        val topReasons: Set<String>,
        val likedMost: String,
        val wouldImprove: String,
        val likelyToReturn: Boolean,
    )

    val info = Server.database.modelInfo<User, EventSurveyResponse, Uuid>(
        auth = UserAuth.require(),
        tableName = "EventSurveyResponse",
        permissions = {
            val adminOnly = if (auth.userRole() >= UserRole.Admin) Condition.Always else Condition.Never
            ModelPermissions(
                create = adminOnly,
                read = adminOnly,
                update = adminOnly,
                delete = adminOnly,
            )
        }
    )

    val rest = path include ModelRestEndpoints(info)

    val submit = path.path("submit").post bind ApiHttpHandler(
        summary = "Submit event survey response",
        auth = noAuth,
        implementation = { input: Input ->
            info.table().insertOne(EventSurveyResponse(
                eventId = input.eventId,
                metExpectations = input.metExpectations,
                topReasons = input.topReasons,
                likedMost = input.likedMost,
                wouldImprove = input.wouldImprove,
                likelyToReturn = input.likelyToReturn,
            ))
            Unit
        }
    )
}
