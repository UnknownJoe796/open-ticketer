package com.lightningkite.lskiteuistarter.data

import com.lightningkite.lightningserver.definition.builder.ServerBuilder
import com.lightningkite.lightningserver.definition.secretBasis
import com.lightningkite.lightningserver.encryption.cipher
import com.lightningkite.lightningserver.http.*
import com.lightningkite.lightningserver.plainText
import com.lightningkite.lightningserver.runtime.ServerRuntime
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.services.data.toEmailAddressOrNull
import com.lightningkite.services.database.*
import com.lightningkite.services.database.table
import com.stripe.Stripe
import kotlinx.coroutines.flow.toList
import com.stripe.model.Event
import com.stripe.model.Price
import com.stripe.model.checkout.Session
import com.stripe.net.RequestOptions
import com.stripe.net.Webhook
import com.stripe.param.checkout.SessionListLineItemsParams
import kotlin.time.Instant

// A raw HttpHandler, because the signature covers the exact body.
object StripeWebhookEndpoint : ServerBuilder() {

    val webhook = path.post bind HttpHandler { request ->
        val bodyText = request.body?.text()
            ?: return@HttpHandler HttpResponse.plainText("Missing body", HttpStatus.BadRequest)
        val signature = request.headers.getMany("Stripe-Signature").joinToString(",") { it.toHttpString() }
        if (signature.isEmpty())
            return@HttpHandler HttpResponse.plainText("Missing Stripe-Signature header", HttpStatus.BadRequest)

        try {
            // The secret that signed the call tells whose Stripe account it is about.
            // Organizations that share an account share the secret too.
            var event: Event? = null
            val organizations = Server.stripeConfig.info.table().find(Condition.Always).toList().filter { config ->
                try {
                    event = Webhook.constructEvent(bodyText, signature, config.webhookSecret)
                    true
                } catch (e: Exception) {
                    false
                }
            }

            if (event == null) {
                return@HttpHandler HttpResponse.plainText(
                    "Invalid signature for all configured webhook secrets",
                    HttpStatus.Unauthorized
                )
            }

            when (event.type) {
                "checkout.session.completed", "checkout.session.async_payment_succeeded" ->
                    handleCheckoutSessionCompleted(event, organizations)
                else -> println("Unhandled event type: ${event.type}")
            }

            HttpResponse.plainText("Webhook received")

        } catch (e: UnrecordableCheckoutException) {
            e.printStackTrace()
            HttpResponse.plainText("Webhook processing failed: ${e.message}", HttpStatus.InternalServerError)
        } catch (e: Exception) {
            e.printStackTrace()
            HttpResponse.plainText("Webhook processing failed", HttpStatus.InternalServerError)
        }
    }

    context(_: ServerRuntime)
    private suspend fun handleCheckoutSessionCompleted(event: Event, organizations: List<StripeConfig>) {
        val deserializer = event.dataObjectDeserializer
        val session = if (deserializer.`object`.isPresent) {
            deserializer.`object`.get() as? Session
        } else {
            println("Stripe SDK failed to deserialize session safely (API version mismatch: event=${event.apiVersion}, SDK=${Stripe.API_VERSION}). Attempting unsafe deserialization...")
            try {
                deserializer.deserializeUnsafe() as? Session
            } catch (e: Exception) {
                println("Unsafe deserialization of ${event.id} also failed: ${e.message}")
                null
            }
        } ?: throw IllegalArgumentException("Invalid or unsupported session object (SDK version mismatch: event=${event.apiVersion}, SDK=${Stripe.API_VERSION})")

        // Bank payments take days.  Stripe sends async_payment_succeeded once the money arrives.
        if (session.paymentStatus == "unpaid") return

        var problem: Exception? = null
        for (config in organizations) {
            try {
                config.recordPurchase(session)
                return
            } catch (e: Exception) {
                println("Could not record session ${session.id} for organization ${config.organizationId}: ${e.message}")
                problem = e
            }
        }
        throw problem!!
    }
}

/** The checkout can't become a purchase of this organization, and trying again cannot help. */
class UnrecordableCheckoutException(message: String) : Exception(message)

/** Saves a completed checkout as a purchase, which emails the tickets.  Does nothing if it is already saved. */
context(_: ServerRuntime)
suspend fun StripeConfig.recordPurchase(session: Session) {
    val existing = Server.purchases.info.table().findOne(Purchase.stripeCheckoutSessionId eq session.id)
    if (existing != null) return

    val lineItems = session.listLineItems(
        SessionListLineItemsParams.builder().setLimit(100).build(),
        options()
    ).data
    val firstItem = lineItems.firstOrNull() ?: throw UnrecordableCheckoutException("Session ${session.id} has no line items")
    val customerEmail = session.customerDetails?.email?.toEmailAddressOrNull()
        ?: throw UnrecordableCheckoutException("Session ${session.id} has no valid customer email")

    val eventId = firstItem.price.product
    val event = Server.events.info.table().get(eventId)
    if (event == null) {
        Server.events.info.table().insertOne(
            EventWithTickets(
                _id = eventId,
                organizationId = organizationId,
                name = firstItem.description ?: "Unknown Event",
            )
        )
    } else if (event.organizationId != organizationId) {
        throw UnrecordableCheckoutException("Session ${session.id} is for $eventId, which belongs to another organization")
    }

    Server.purchases.info.table().insertOne(
        Purchase(
            stripeCheckoutSessionId = session.id,
            organizationId = organizationId,
            eventId = eventId,
            quantity = lineItems.sumOf { item ->
                // A price with transform_quantity is already sold by the ticket; any other price is sold by the pack.
                val ticketsEach = if (item.price.transformQuantity != null) 1 else item.price.ticketCount
                item.quantity.toInt() * ticketsEach
            },
            customerEmail = customerEmail,
            customerName = session.customerDetails.name,
            amountTotal = session.amountTotal ?: 0L,
            currency = session.currency ?: "usd",
            purchasedAt = Instant.fromEpochSeconds(session.created),
            heardAboutUsFrom = session.customFields?.firstOrNull { it.key == "heardaboutusfrom" }?.dropdown?.value,
        )
    )
}

/** How many tickets one of this price is good for, from its `ticket_count` metadata. */
val Price.ticketCount: Int get() = metadata?.get("ticket_count")?.toIntOrNull() ?: 1

context(serverRuntime: ServerRuntime)
suspend fun StripeConfig.options(): RequestOptions = RequestOptions.builder().setApiKey(
    run {
        val cipher = secretBasis.cipher("stripe-keys").await()
        val decryptedBytes = cipher.decrypt(java.util.Base64.getDecoder().decode(encryptedApiKey))
        String(decryptedBytes)
    }
).build()
