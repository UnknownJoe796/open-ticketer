// by Claude - Stripe Checkout bridge endpoint: takes an event ID and quantity,
// fetches prices from Stripe, uses greedy bin-packing to optimize cost, and redirects to Stripe Checkout.
package com.lightningkite.lskiteuistarter.data

import com.lightningkite.lightningserver.definition.builder.ServerBuilder
import com.lightningkite.lightningserver.definition.generalSettings
import com.lightningkite.lightningserver.definition.secretBasis
import com.lightningkite.lightningserver.encryption.cipher
import com.lightningkite.lightningserver.http.*
import com.lightningkite.lightningserver.plainText
import com.lightningkite.lightningserver.html
import com.lightningkite.lightningserver.runtime.ServerRuntime
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.services.database.*
import com.stripe.Stripe
import com.stripe.model.PaymentIntent
import com.stripe.model.Price
import com.stripe.model.checkout.Session
import com.stripe.param.PriceListParams
import com.stripe.param.checkout.SessionCreateParams
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.html.*

// by Claude - public-facing redirect endpoint (no auth)
object CheckoutBridgeEndpoint : ServerBuilder() {

    // by Claude - GET /buy?event={eventId}&quantity=5[&success=/path&cancel=/path]
    val buy = path.get bind HttpHandler { request ->
        // 1. Parse required parameters
        val eventId = request.queryParameters["event"]
            ?: return@HttpHandler HttpResponse.plainText("Missing 'event' query parameter", HttpStatus.BadRequest)
        val quantityStr = request.queryParameters["quantity"]
            ?: return@HttpHandler HttpResponse.plainText("Missing 'quantity' query parameter", HttpStatus.BadRequest)
        val quantity = quantityStr.toIntOrNull()
        if (quantity == null || quantity <= 0) {
            return@HttpHandler HttpResponse.plainText(
                "Invalid 'quantity': must be a positive integer",
                HttpStatus.BadRequest
            )
        }

        // 2. Look up EventWithTickets → org ID
        val event = Server.events.info.table().get(eventId)
            ?: return@HttpHandler HttpResponse.plainText("Event not found", HttpStatus.NotFound)

        val org = Server.organizations.info.table().get(event.organizationId)
            ?: return@HttpHandler HttpResponse.plainText("Organization not found", HttpStatus.NotFound)

        // 3. Get Stripe API key
        val config = Server.stripeConfig.info.table()
            .find(StripeConfig.organizationId eq event.organizationId).firstOrNull()
            ?: return@HttpHandler HttpResponse.plainText(
                "No Stripe configuration found for this event's organization",
                HttpStatus.NotFound
            )

        // 4. Enforce ticket limit — sum existing purchases for this event
        val existingPurchases = Server.purchases.info.table()
            .find(Purchase.eventId eq eventId).toList()
        val totalSold = existingPurchases.sumOf { it.quantity.toLong() }
        fun refusalToSell(tickets: Long): HttpResponse? {
            if (totalSold + tickets <= event.ticketLimit) return null
            val remaining = (event.ticketLimit - totalSold).coerceAtLeast(0)
            val soldOutUrl = event.soldOutUrl
            return if (soldOutUrl != null) {
                val separator = if ("?" in soldOutUrl) "&" else "?"
                HttpResponse(
                    status = HttpStatus.SeeOther,
                    headers = HttpHeaders(HttpHeader.Location to "$soldOutUrl${separator}remaining=$remaining"),
                )
            } else if (remaining == 0L) {
                messagePage(HttpStatus(409), "Sold Out", "Tickets for ${event.name} are sold out.")
            } else {
                messagePage(
                    HttpStatus(409),
                    "Only $remaining Left",
                    if (tickets == quantity.toLong()) "There aren't $quantity tickets left for ${event.name}. Please go back and choose a smaller number."
                    else "Tickets for ${event.name} come in packs, so getting $quantity means buying $tickets. There aren't that many left."
                )
            }
        }
        refusalToSell(quantity.toLong())?.let { return@HttpHandler it }

        fun checkoutFailed(e: Exception): HttpResponse {
            println("Could not open a checkout for event $eventId: ${e.message}")
            e.printStackTrace()
            return messagePage(HttpStatus.InternalServerError, "Something Went Wrong", "We couldn't open the checkout. Please try again in a few minutes.")
        }

        // 5. Fetch active Stripe prices for this product
        val priceParams = PriceListParams.builder()
            .setProduct(eventId)
            .setActive(true)
            .setLimit(100)
            .build()
        val prices = try {
            Price.list(priceParams, config.options()).data
        } catch (e: Exception) {
            return@HttpHandler checkoutFailed(e)
        }
        if (prices.isEmpty()) {
            return@HttpHandler HttpResponse.plainText(
                "No active prices found for this event in Stripe",
                HttpStatus.NotFound
            )
        }

        // 6. Build PriceOptions for bin-packing algorithm
        // by Claude - We always do our own bin-packing. For transform_quantity prices,
        // ticketCount = divide_by and we multiply the output quantity by divide_by
        // so Stripe's division cancels out (e.g., pack of 4: output qty 4 → Stripe 4/4 = 1 group).
        val priceOptions = prices.map { price ->
            val divideBy = price.transformQuantity?.divideBy?.toInt()
            if (divideBy != null && divideBy > 0) {
                PriceOption(
                    priceId = price.id,
                    ticketCount = divideBy,
                    unitAmountCents = price.unitAmount ?: 0,
                    stripeQuantityMultiplier = divideBy,
                )
            } else {
                PriceOption(price.id, price.ticketCount, price.unitAmount ?: 0)
            }
        }

        // 7. Compute optimal line items via bin-packing
        val lineItems = computeCheckoutLineItems(priceOptions, quantity)

        if (lineItems.isEmpty()) {
            return@HttpHandler HttpResponse.plainText(
                "Could not determine pricing for $quantity ticket(s)",
                HttpStatus.InternalServerError
            )
        }

        // Packs can hold more tickets than were asked for.
        val ticketsSold = lineItems.sumOf { item ->
            val price = priceOptions.first { it.priceId == item.priceId }
            item.quantity / price.stripeQuantityMultiplier * price.ticketCount
        }
        refusalToSell(ticketsSold)?.let { return@HttpHandler it }

        // 8. Build redirect URLs
        val successParam = request.queryParameters["success"]
        val cancelParam = request.queryParameters["cancel"]

        if ((successParam != null || cancelParam != null) && org.domain == null) {
            return@HttpHandler HttpResponse.plainText(
                "Organization has no domain configured for redirects",
                HttpStatus.BadRequest
            )
        }
        if (successParam != null && !successParam.startsWith("/")) {
            return@HttpHandler HttpResponse.plainText(
                "Redirect 'success' must be a path starting with /",
                HttpStatus.BadRequest
            )
        }
        if (cancelParam != null && !cancelParam.startsWith("/")) {
            return@HttpHandler HttpResponse.plainText(
                "Redirect 'cancel' must be a path starting with /",
                HttpStatus.BadRequest
            )
        }

        val publicUrl = generalSettings().publicUrl
        val successUrl = if (successParam != null) {
            "https://${org.domain}$successParam" +
                (if ("?" in successParam) "&" else "?") +
                "session_id={CHECKOUT_SESSION_ID}"
        } else {
            "$publicUrl/buy/receipt?event=$eventId&session_id={CHECKOUT_SESSION_ID}"
        }
        val cancelUrl = if (cancelParam != null) {
            "https://${org.domain}$cancelParam"
        } else {
            "$publicUrl/buy?event=$eventId&quantity=$quantity"
        }

        // 9. Create Stripe Checkout Session
        try {
            val params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setSuccessUrl(successUrl)
                .setCancelUrl(cancelUrl)
                .setAllowPromotionCodes(true)
                .addCustomField(
                    SessionCreateParams.CustomField.builder()
                        .setKey("heardaboutusfrom")
                        .setType(SessionCreateParams.CustomField.Type.DROPDOWN)
                        .setLabel(
                            SessionCreateParams.CustomField.Label.builder()
                                .setType(SessionCreateParams.CustomField.Label.Type.CUSTOM)
                                .setCustom("How did you hear about this event?")
                                .build()
                        )
                        .setDropdown(
                            SessionCreateParams.CustomField.Dropdown.builder()
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("From a friend").setValue("friend").build())
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("Instagram").setValue("instagram").build())
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("Facebook").setValue("facebook").build())
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("Google search").setValue("googlesearch").build())
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("Poster").setValue("poster").build())
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("EventBrite").setValue("eventbrite").build())
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("Past Customer").setValue("past").build())
                                .addOption(SessionCreateParams.CustomField.Dropdown.Option.builder().setLabel("Other").setValue("other").build())
                                .build()
                        )
                        .setOptional(false)
                        .build()
                )
                .apply {
                    for (item in lineItems) {
                        addLineItem(
                            SessionCreateParams.LineItem.builder()
                                .setPrice(item.priceId)
                                .setQuantity(item.quantity)
                                .let {
                                    event.taxRateId?.let { rate ->
                                        it.addTaxRate(rate)
                                    } ?: it
                                }
                                .build()
                        )
                    }
                }
                .setPaymentIntentData(
                    SessionCreateParams.PaymentIntentData.builder()
                        .build()
                )
                .build()
            val session = Session.create(params, config.options())

            // 10. 303 redirect to Stripe Checkout
            HttpResponse(
                status = HttpStatus.SeeOther,
                headers = HttpHeaders(HttpHeader.Location to session.url),
            )
        } catch (e: Exception) {
            checkoutFailed(e)
        }
    }

    // by Claude - GET /buy/receipt?event={eventId}&session_id=cs_xxx
    val receipt = path.path("receipt").get bind HttpHandler { request ->
        val eventId = request.queryParameters["event"]
            ?: return@HttpHandler HttpResponse.plainText("Missing 'event' parameter", HttpStatus.BadRequest)
        val sessionId = request.queryParameters["session_id"]
            ?: return@HttpHandler HttpResponse.plainText("Missing 'session_id' parameter", HttpStatus.BadRequest)

        // Look up org via EventWithTickets
        val event = Server.events.info.table().get(eventId)
            ?: return@HttpHandler HttpResponse.plainText("Event not found", HttpStatus.NotFound)

        val config = Server.stripeConfig.info.table()
            .find(StripeConfig.organizationId eq event.organizationId).firstOrNull()
            ?: return@HttpHandler HttpResponse.plainText(
                "No Stripe configuration found",
                HttpStatus.NotFound
            )

        try {
            // Retrieve session -> payment intent -> charge -> receipt URL
            val options = config.options()
            val session = Session.retrieve(sessionId, options)
            val paymentIntentId = session.paymentIntent
            if (paymentIntentId != null) {
                val paymentIntent = PaymentIntent.retrieve(paymentIntentId, options)
                val receiptUrl = paymentIntent.latestCharge?.let { chargeId ->
                    com.stripe.model.Charge.retrieve(chargeId, options).receiptUrl
                }
                if (receiptUrl != null) {
                    return@HttpHandler HttpResponse(
                        status = HttpStatus.SeeOther,
                        headers = HttpHeaders(HttpHeader.Location to receiptUrl),
                    )
                }
            }

            // Fallback: simple HTML thank-you page
            messagePage(
                HttpStatus.OK,
                "Thank You!",
                "Your purchase is complete. Your receipt and ticket will be emailed to you shortly."
            )
        } catch (e: Exception) {
            println("Could not show a receipt for event $eventId: ${e.message}")
            e.printStackTrace()
            messagePage(HttpStatus.InternalServerError, "Something Went Wrong", "We couldn't show your receipt. If you finished paying, your ticket will still be emailed to you.")
        }
    }

    private fun messagePage(status: HttpStatus, heading: String, message: String) = HttpResponse.html(status) {
        head {
            title { +heading }
            meta(name = "viewport", content = "width=device-width, initial-scale=1")
            style {
                unsafe {
                    +"""
                    body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                           display: flex; justify-content: center; align-items: center;
                           min-height: 100vh; margin: 0; background: #f5f5f5; }
                    .card { background: white; padding: 3rem; border-radius: 12px;
                            box-shadow: 0 2px 8px rgba(0,0,0,0.1); text-align: center; max-width: 480px; }
                    h1 { color: #333; margin-bottom: 1rem; }
                    p { color: #666; line-height: 1.6; }
                    """.trimIndent()
                }
            }
        }
        body {
            div("card") {
                h1 { +heading }
                p { +message }
            }
        }
    }
}
