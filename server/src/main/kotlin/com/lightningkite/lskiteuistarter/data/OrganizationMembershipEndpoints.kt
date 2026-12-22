// by Claude - Organization membership management endpoints
package com.lightningkite.lskiteuistarter.data

import com.lightningkite.lightningserver.BadRequestException
import com.lightningkite.lightningserver.ForbiddenException
import com.lightningkite.lightningserver.NotFoundException
import com.lightningkite.lightningserver.auth.id
import com.lightningkite.lightningserver.auth.require
import com.lightningkite.lightningserver.definition.builder.ServerBuilder
import com.lightningkite.lightningserver.http.post
import com.lightningkite.lightningserver.typed.ApiHttpHandler
import com.lightningkite.lightningserver.typed.ModelInfo
import com.lightningkite.lightningserver.typed.ModelRestEndpoints
import com.lightningkite.lightningserver.typed.auth
import com.lightningkite.lightningserver.typed.modelInfo
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.lskiteuistarter.UserAuth.RoleCache.userRole
import com.lightningkite.services.data.toEmailAddressOrNull
import com.lightningkite.services.database.*
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlin.uuid.Uuid

object OrganizationMembershipEndpoints : ServerBuilder() {

    val info: ModelInfo<User, OrganizationMembership, Uuid> = Server.database.modelInfo(
        auth = UserAuth.require(),
        tableName = "OrganizationMembership",
        permissions = {
            // System admins can do anything
            val isSystemAdmin = auth.userRole() >= UserRole.Admin
            val systemAdmin = if (isSystemAdmin) Condition.Always else Condition.Never

            val self = OrganizationMembership.userId eq auth.id
            // info.table() has no permissions, so this doesn't loop.
            val organizationsRun = Server.memberships.info.table()
                .find(self and (OrganizationMembership.role eq OrgRole.Admin))
                .toList()
                .map { it.organizationId }

            // Only system admins can create/update/delete directly
            ModelPermissions(
                create = systemAdmin,
                read = systemAdmin or self or (OrganizationMembership.organizationId inside organizationsRun),
                update = systemAdmin,
                delete = systemAdmin,
            )
        }
    )

    val rest = path include ModelRestEndpoints(info)

    // Custom endpoint to add a member to an organization
    val addMember = path.path("add-member").post bind ApiHttpHandler(
        summary = "Add member to organization",
        auth = UserAuth.require(),
        implementation = { input: AddMemberInput ->
            // Check if user is admin of the organization
            val isOrgAdmin = Server.memberships.info.table()
                .find((OrganizationMembership.organizationId eq input.organizationId) and
                    (OrganizationMembership.userId eq auth.id) and
                    (OrganizationMembership.role eq OrgRole.Admin)).firstOrNull() != null

            val isSystemAdmin = auth.userRole() >= UserRole.Admin

            if (!isOrgAdmin && !isSystemAdmin) {
                throw ForbiddenException("Only organization admins can add members")
            }

            val email = input.userEmail.toEmailAddressOrNull()
                ?: throw BadRequestException("'${input.userEmail}' is not an email address")
            val targetUser = Server.users.info.table()
                .find(User.email eq email)
                .firstOrNull()
                ?: throw NotFoundException("Nobody has signed in as $email yet. Ask them to sign in once, then add them.")

            // Check if membership already exists
            val existing = Server.memberships.info.table()
                .find((OrganizationMembership.organizationId eq input.organizationId) and (OrganizationMembership.userId eq targetUser._id)).firstOrNull()

            if (existing != null) {
                throw BadRequestException("$email is already a member of this organization")
            }

            // Create membership
            val membership = OrganizationMembership(
                organizationId = input.organizationId,
                userId = targetUser._id,
                role = input.role
            )

            Server.memberships.info.table().insertOne(membership)
            membership
        }
    )
}
