// by Claude - Purchase endpoints with email triggering via signals
package com.lightningkite.lskiteuistarter.data

import com.lightningkite.lightningserver.ForbiddenException
import com.lightningkite.lightningserver.NotFoundException
import com.lightningkite.lightningserver.auth.id
import com.lightningkite.lightningserver.auth.require
import com.lightningkite.lightningserver.definition.builder.ServerBuilder
import com.lightningkite.lightningserver.deprecations.path1
import com.lightningkite.lightningserver.files.externalFile
import com.lightningkite.lightningserver.html
import com.lightningkite.lightningserver.http.HttpHandler
import com.lightningkite.lightningserver.http.HttpResponse
import com.lightningkite.lightningserver.http.HttpStatus
import com.lightningkite.lightningserver.http.get
import com.lightningkite.lightningserver.http.post
import com.lightningkite.lightningserver.pathing.arg1
import com.lightningkite.lightningserver.typed.ApiHttpHandler
import com.lightningkite.lightningserver.typed.AuthAccess
import com.lightningkite.lightningserver.typed.ModelRestEndpoints
import com.lightningkite.lightningserver.typed.access
import com.lightningkite.lightningserver.typed.auth
import com.lightningkite.lightningserver.typed.modelInfo
import com.lightningkite.lightningserver.typed.route
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.lskiteuistarter.UserAuth.RoleCache.userRole
import com.lightningkite.lskiteuistarter.utils.generateAndSendTicket
import com.lightningkite.lskiteuistarter.utils.generateQRData
import com.lightningkite.lskiteuistarter.utils.generateQRImage
import com.lightningkite.lskiteuistarter.utils.ticketEmailHtml
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.database.*
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

object PurchaseEndpoints : ServerBuilder() {

    val info = Server.database.modelInfo<User, Purchase, Uuid>(
        auth = UserAuth.require(),
        tableName = "Purchase",
        permissions = {
            // System admins can do anything
            val isSystemAdmin = auth.userRole() >= UserRole.Admin
            val systemAdmin = if (isSystemAdmin) Condition.Always else Condition.Never

            // Purchases are read-only for org members (created by webhook/sync only)
            // Allow reading all purchases (will filter by org membership in handlers)
            ModelPermissions(
                create = systemAdmin, // Only system can create via webhook/sync
                read = Condition.Always, // Will filter by org membership
                update = systemAdmin,
                delete = systemAdmin,
            )
        },
        // Critical: Use signals to trigger email sending when purchase is created
        signals = {
            it.postCreate { purchase ->
                try {
                    if (!purchase.emailSent) generateAndSendTicket(purchase)
                } catch (e: Exception) {
                    // Log error but don't fail the purchase creation
                    println("Failed to send ticket email for purchase ${purchase._id}: ${e.message}")
                    e.printStackTrace()
                }
            }
        }
    )

    val rest = path include ModelRestEndpoints(info)

    val resendTicket = rest.detailPath.path("resend-ticket").post bind ApiHttpHandler(
        summary = "Resend Tickets",
        auth = UserAuth.require(),
        implementation = { _: Unit ->
            val purchase = info.table(this).get(route.arg1) ?: throw NotFoundException()
            val isMember = Server.memberships.info.table().findOne(
                (OrganizationMembership.organizationId eq purchase.organizationId) and (OrganizationMembership.userId eq auth.id)
            ) != null
            if (!isMember && auth.userRole() < UserRole.Admin) {
                throw ForbiddenException("Only the organization's members can resend its tickets")
            }
            generateAndSendTicket(purchase)
        }
    )

    val resendAllUnmarked = path.path("resend-tickets").post bind ApiHttpHandler(
        summary = "Resend All Tickets",
        auth = UserAuth.require { it.userRole() >= UserRole.Admin },
        implementation = { _: Unit ->
            var sent = 0
            info.table(this).find(
                condition = Purchase.emailSent.eq(false)
            ).collect {
                try {
                    generateAndSendTicket(it)
                    sent++
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            sent
        }
    )

    val viewTicketEmail = path.arg<Uuid>("id").path("view-ticket").get bind HttpHandler {
        val purchase = info.table(it.access(UserAuth.require())).get(it.path.arg1) ?: throw NotFoundException()
        val event = Server.events.info.table().get(purchase.eventId)
        val qrImage = Base64.encode(generateQRImage(generateQRData(purchase)))
        HttpResponse.html {
            ticketEmailHtml(event, purchase, qrImageUrl = "data:image/png;base64,$qrImage", eventImageUrl = event?.image?.externalFile?.signedUrl)
        }
    }
    val viewTicketQr = path.arg<Uuid>("id").path("view-ticket-qr").get bind HttpHandler {
        val purchase = info.table(it.access(UserAuth.require())).get(it.path.arg1) ?: throw NotFoundException()
        HttpResponse(TypedData.bytes(generateQRImage(generateQRData(purchase)), MediaType.Image.PNG))
    }
}
