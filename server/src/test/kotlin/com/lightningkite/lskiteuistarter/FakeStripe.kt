package com.lightningkite.lskiteuistarter

import com.stripe.net.ApiResource
import com.stripe.net.HttpClient
import com.stripe.net.HttpHeaders
import com.stripe.net.LiveStripeResponseGetter
import com.stripe.net.StripeRequest
import com.stripe.net.StripeResponse
import com.stripe.net.Webhook
import kotlinx.serialization.json.*
import java.net.URLDecoder

/** Answers the Stripe calls the server makes, from memory.  Creating one makes it the Stripe that the SDK talks to. */
class FakeStripe : HttpClient() {
    val prices = mutableListOf<JsonObject>()
    val sessions = mutableListOf<CheckoutSession>()
    val requests = mutableListOf<Request>()

    /** Runs while the server waits for a checkout's line items; throw to make that request fail. */
    var duringLineItems: (sessionId: String) -> Unit = {}

    /** Requests that Stripe refuses: path to message. */
    val refusals = mutableMapOf<String, String>()

    init {
        ApiResource.setGlobalResponseGetter(LiveStripeResponseGetter(this))
    }

    data class Request(val method: String, val path: String, val query: String, val form: Map<String, String>, val apiKey: String?)

    data class LineItem(val priceId: String, val quantity: Int, val product: String = "prod_ball", val description: String = "Spring Ball")

    data class CheckoutSession(
        val id: String,
        val lineItems: List<LineItem>,
        val status: String = "complete",
        val email: String? = "buyer@example.com",
        val name: String? = "Betty Buyer",
        val amountTotal: Long = 5000,
        val created: Long = System.currentTimeMillis() / 1000,
        val heardAboutUsFrom: String? = null,
        val paymentIntent: String? = null,
        val paymentStatus: String = if (status == "complete") "paid" else "unpaid",
    ) {
        fun json() = buildJsonObject {
            put("id", id)
            put("object", "checkout.session")
            put("status", status)
            put("payment_status", paymentStatus)
            put("amount_total", amountTotal)
            put("currency", "usd")
            put("created", created)
            put("payment_intent", paymentIntent)
            putJsonObject("customer_details") {
                put("email", email)
                put("name", name)
            }
            putJsonArray("custom_fields") {
                if (heardAboutUsFrom != null) addJsonObject {
                    put("key", "heardaboutusfrom")
                    put("type", "dropdown")
                    putJsonObject("dropdown") { put("value", heardAboutUsFrom) }
                }
            }
        }
    }

    fun price(id: String, cents: Long, ticketCount: Int? = null, divideBy: Int? = null) {
        prices += buildJsonObject {
            put("id", id)
            put("object", "price")
            put("active", true)
            put("unit_amount", cents)
            putJsonObject("metadata") { if (ticketCount != null) put("ticket_count", ticketCount.toString()) }
            if (divideBy != null) putJsonObject("transform_quantity") {
                put("divide_by", divideBy)
                put("round", "up")
            }
        }
    }

    override fun request(request: StripeRequest): StripeResponse {
        val path = request.url().path
        val received = Request(
            method = request.method().name,
            path = path,
            query = request.url().query.orEmpty(),
            form = request.content()?.stringContent().orEmpty().split('&').filter { '=' in it }.associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            },
            apiKey = request.headers().firstValue("Authorization").orElse(null)?.removePrefix("Bearer "),
        )
        requests += received
        refusals[path]?.let { message ->
            val error = buildJsonObject { putJsonObject("error") { put("type", "invalid_request_error"); put("message", message) } }
            return StripeResponse(400, HttpHeaders.of(emptyMap()), error.toString())
        }
        val body = when {
            path == "/v1/prices" -> list(path, prices)
            path == "/v1/checkout/sessions" && received.method == "POST" -> buildJsonObject {
                put("id", "cs_created")
                put("object", "checkout.session")
                put("url", "https://checkout.stripe.test/cs_created")
            }
            path == "/v1/checkout/sessions" -> sessionPage(path, received.query)
            path.endsWith("/line_items") -> {
                val session = session(path.removeSuffix("/line_items"))
                duringLineItems(session.id)
                list(path, session.lineItems.map { it.json() })
            }
            path.startsWith("/v1/checkout/sessions/") -> session(path).json()
            path.startsWith("/v1/payment_intents/") -> buildJsonObject {
                put("id", path.substringAfterLast('/'))
                put("object", "payment_intent")
                put("latest_charge", "ch_1")
            }
            path == "/v1/charges/ch_1" -> buildJsonObject {
                put("id", "ch_1")
                put("object", "charge")
                put("receipt_url", "https://pay.stripe.test/receipt")
            }
            else -> error("FakeStripe has no answer for ${received.method} $path")
        }
        return StripeResponse(200, HttpHeaders.of(emptyMap()), body.toString())
    }

    /** Newest first and at most `limit` at a time, like Stripe. */
    private fun sessionPage(path: String, query: String): JsonObject {
        val parameters = query.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to it.substringAfter('=') }
        val createdSince = parameters["created[gte]"]?.toLong() ?: 0
        val limit = parameters["limit"]?.toInt() ?: 10
        val matching = sessions.sortedByDescending { it.created }.filter { it.created >= createdSince }
        val rest = matching.drop(matching.indexOfFirst { it.id == parameters["starting_after"] } + 1)
        return list(path, rest.take(limit).map { it.json() }, hasMore = rest.size > limit)
    }

    private fun session(path: String) = sessions.single { it.id == path.substringAfterLast('/') }

    private fun LineItem.json() = buildJsonObject {
        put("id", "li_$priceId")
        put("object", "item")
        put("quantity", quantity)
        put("description", description)
        putJsonObject("price") {
            put("id", priceId)
            put("object", "price")
            put("product", product)
            prices.find { it["id"]?.jsonPrimitive?.content == priceId }?.let { known ->
                known["metadata"]?.let { put("metadata", it) }
                known["transform_quantity"]?.let { put("transform_quantity", it) }
            }
        }
    }

    private fun list(url: String, items: List<JsonObject>, hasMore: Boolean = false) = buildJsonObject {
        put("object", "list")
        put("url", url)
        put("has_more", hasMore)
        put("data", JsonArray(items))
    }

    companion object {
        fun event(session: CheckoutSession, type: String = "checkout.session.completed") = buildJsonObject {
            put("id", "evt_${session.id}")
            put("object", "event")
            put("api_version", com.stripe.Stripe.API_VERSION)
            put("type", type)
            putJsonObject("data") { put("object", session.json()) }
        }.toString()

        fun sign(body: String, webhookSecret: String): String {
            val time = Webhook.Util.getTimeNow()
            return "t=$time,v1=${Webhook.Util.computeHmacSha256(webhookSecret, "$time.$body")}"
        }
    }
}
