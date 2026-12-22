package com.lightningkite.lskiteuistarter.tasks

import com.lightningkite.lightningserver.definition.ScheduledTask
import com.lightningkite.lightningserver.definition.builder.ServerBuilder
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.lskiteuistarter.data.UnrecordableCheckoutException
import com.lightningkite.lskiteuistarter.data.options
import com.lightningkite.lskiteuistarter.data.recordPurchase
import com.lightningkite.lskiteuistarter.utils.generateAndSendTicket
import com.lightningkite.services.database.*
import com.stripe.model.checkout.Session
import com.stripe.param.checkout.SessionListParams
import kotlinx.coroutines.flow.toList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Picks up completed checkouts that the webhook missed, and ticket emails that failed. */
object StripeSyncTask : ServerBuilder() {

    val syncTask = path.path("stripe-sync") bind ScheduledTask(30.minutes) {

        Server.stripeConfig.info.table().find(Condition.Always).toList().forEach { config ->
            try {
                val startedAt = Clock.System.now()
                // The first sync must not email everyone who ever bought something through this Stripe account.
                // Buyers have up to 24 hours to finish a checkout, and Stripe filters by when it was opened.
                val since = (config.lastSyncedAt ?: config.created) - 24.hours
                val params = SessionListParams.builder()
                    .setLimit(100)
                    .setCreated(SessionListParams.Created.builder().setGte(since.epochSeconds).build())

                // Bank payments can take two weeks to arrive or fail.
                val paymentDeadline = startedAt - 14.days
                val awaitingPayment = mutableMapOf<String, Instant>()

                var allRecorded = true
                for (session in Session.list(params.build(), config.options()).autoPagingIterable()) {
                    if (session.status != "complete") continue
                    if (session.paymentStatus == "unpaid") {
                        awaitingPayment[session.id] = Instant.fromEpochSeconds(session.created)
                        continue
                    }
                    try {
                        config.recordPurchase(session)
                    } catch (e: UnrecordableCheckoutException) {
                        println("Skipping a checkout for organization ${config.organizationId}: ${e.message}")
                    } catch (e: Exception) {
                        allRecorded = false
                        println("Could not record session ${session.id} for organization ${config.organizationId}: ${e.message}")
                        e.printStackTrace()
                    }
                }

                for ((sessionId, opened) in config.awaitingPayment) {
                    try {
                        val session = Session.retrieve(sessionId, config.options())
                        if (session.paymentStatus == "unpaid") awaitingPayment[sessionId] = opened
                        else config.recordPurchase(session)
                    } catch (e: UnrecordableCheckoutException) {
                        println("Skipping a checkout for organization ${config.organizationId}: ${e.message}")
                    } catch (e: Exception) {
                        awaitingPayment[sessionId] = opened
                        println("Could not record session $sessionId for organization ${config.organizationId}: ${e.message}")
                        e.printStackTrace()
                    }
                }

                Server.stripeConfig.info.table().updateOne(
                    StripeConfig._id eq config._id,
                    Modification {
                        it.awaitingPayment assign awaitingPayment.filterValues { opened -> opened > paymentDeadline }
                        // Otherwise the next sync looks at the same checkouts again.
                        if (allRecorded) it.lastSyncedAt assign startedAt
                    }
                )
            } catch (e: Exception) {
                println("Error syncing organization ${config.organizationId}: ${e.message}")
                e.printStackTrace()
            }
        }

        // The newest may still be sending.  After a day, it's up to an admin to use "Resend All Tickets".
        val now = Clock.System.now()
        Server.purchases.info.table().find(
            (Purchase.emailSent eq false) and (Purchase.created gt now - 1.days) and (Purchase.created lt now - 10.minutes)
        ).toList().forEach { purchase ->
            try {
                generateAndSendTicket(purchase)
            } catch (e: Exception) {
                println("Failed again to send ticket email for purchase ${purchase._id}: ${e.message}")
                e.printStackTrace()
            }
        }
    }
}
