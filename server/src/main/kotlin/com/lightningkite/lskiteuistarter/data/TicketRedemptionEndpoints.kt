// by Claude - Ticket redemption endpoints for scanners
package com.lightningkite.lskiteuistarter.data

import com.lightningkite.lightningserver.BadRequestException
import com.lightningkite.lightningserver.auth.fetch
import com.lightningkite.lightningserver.auth.id
import com.lightningkite.lightningserver.auth.require
import com.lightningkite.lightningserver.definition.builder.ServerBuilder
import com.lightningkite.lightningserver.http.post
import com.lightningkite.lightningserver.runtime.ServerRuntime
import com.lightningkite.lightningserver.typed.ApiHttpHandler
import com.lightningkite.lightningserver.typed.ModelRestEndpoints
import com.lightningkite.lightningserver.typed.auth
import com.lightningkite.lightningserver.typed.modelInfo
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.lskiteuistarter.UserAuth.RoleCache.userRole
import com.lightningkite.lskiteuistarter.utils.verifyQRSignature
import com.lightningkite.services.database.*
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import java.util.UUID
import kotlin.uuid.Uuid
import kotlin.uuid.toKotlinUuid

object TicketRedemptionEndpoints : ServerBuilder() {

    val info = Server.database.modelInfo<User, TicketRedemption, Uuid>(
        auth = UserAuth.require(),
        tableName = "TicketRedemption",
        permissions = {
            // System admins can do anything
            val isSystemAdmin = auth.userRole() >= UserRole.Admin
            val systemAdmin = if (isSystemAdmin) Condition.Always else Condition.Never

            val organizations = Server.memberships.info.table()
                .find(OrganizationMembership.userId eq auth.id)
                .toList()
                .map { it.organizationId }
            val events = Server.events.info.table()
                .find(EventWithTickets.organizationId inside organizations)
                .toList()
                .map { it._id }

            ModelPermissions(
                create = systemAdmin, // Scanners use the redeem endpoint
                read = systemAdmin or (TicketRedemption.eventId inside events),
                update = Condition.Never, // Redemptions are immutable
                delete = systemAdmin,
            )
        }
    )

    val rest = path include ModelRestEndpoints(info)

    // Custom endpoint to redeem a ticket with QR verification
    val redeem = path.path("redeem").post bind ApiHttpHandler(
        summary = "Redeem ticket",
        auth = UserAuth.require(),
        implementation = { input: RedeemTicketInput ->
            if (input.quantityToRedeem < 1) throw BadRequestException("The number of tickets to check in must be at least 1")

            // Verify QR signature
            val qrPayload = verifyQRSignature(input.qrData)
                ?: return@ApiHttpHandler RedeemTicketResult(
                    success = false,
                    message = "Invalid QR code signature"
                )

            // Get the purchase
            val purchase = Server.purchases.info.table()
                .get(qrPayload.purchaseId)
                ?: return@ApiHttpHandler RedeemTicketResult(
                    success = false,
                    message = "Purchase not found"
                )

            // Check if user is a member of the purchase's organization
            val isMember = Server.memberships.info.table()
                .find((OrganizationMembership.organizationId eq purchase.organizationId) and (OrganizationMembership.userId eq auth.id)).firstOrNull() != null

            val isSystemAdmin = auth.userRole() >= UserRole.Admin

            if (!isMember && !isSystemAdmin) {
                return@ApiHttpHandler RedeemTicketResult(
                    success = false,
                    message = "Not authorized to redeem tickets for this organization"
                )
            }

            redeem(purchase, input, scanner = auth.fetch())
        }
    )

    context(_: ServerRuntime)
    private suspend fun redeem(purchase: Purchase, input: RedeemTicketInput, scanner: User): RedeemTicketResult {
        while (true) {
            // Check how many have already been redeemed
            val existingRedemptions = Server.redemptions.info.table()
                .find(TicketRedemption.purchaseId eq purchase._id)
                .toList()

            val totalRedeemed = existingRedemptions.sumOf { it.quantityRedeemed }

            // The scanner may not have received the answer to its first request.
            val earlier = existingRedemptions.find { input.attempt != null && it.attempt == input.attempt }
            if (earlier != null) {
                return RedeemTicketResult(
                    success = true,
                    message = "Already redeemed ${earlier.quantityRedeemed} ticket(s). Remaining: ${purchase.quantity - totalRedeemed}",
                    redemption = earlier,
                    purchase = purchase,
                    remainingQuantity = purchase.quantity - totalRedeemed
                )
            }

            if (input.quantityToRedeem > purchase.quantity - totalRedeemed) {
                return RedeemTicketResult(
                    success = false,
                    message = "Cannot redeem ${input.quantityToRedeem} tickets. " +
                            "Total: ${purchase.quantity}, Already redeemed: $totalRedeemed, " +
                            "Remaining: ${purchase.quantity - totalRedeemed}"
                )
            }

            // Doors that scan the same ticket at the same moment see the same check-ins, so they pick the same ID.
            // Only one of them can save it, and the others look again.
            val usedIds = existingRedemptions.map { it._id }.toSet()
            val nextId = generateSequence(0) { it + 1 }
                .map { UUID.nameUUIDFromBytes("${purchase._id}/$it".encodeToByteArray()).toKotlinUuid() }
                .first { it !in usedIds }

            val redemption = TicketRedemption(
                _id = nextId,
                eventId = purchase.eventId,
                purchaseId = purchase._id,
                quantityRedeemed = input.quantityToRedeem,
                scannedByUserId = scanner._id,
                scannedByName = scanner.name,
                notes = input.notes,
                attempt = input.attempt
            )

            try {
                Server.redemptions.info.table().insertOne(redemption)
            } catch (_: UniqueViolationException) {
                continue
            }

            val remaining = purchase.quantity - totalRedeemed - input.quantityToRedeem
            return RedeemTicketResult(
                success = true,
                message = "Successfully redeemed ${input.quantityToRedeem} ticket(s). Remaining: $remaining",
                redemption = redemption,
                purchase = purchase,
                remainingQuantity = remaining
            )
        }
    }
}
