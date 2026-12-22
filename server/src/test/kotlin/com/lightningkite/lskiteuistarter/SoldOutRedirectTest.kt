package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.http.*
import com.lightningkite.lightningserver.runtime.test.execute
import com.lightningkite.lightningserver.runtime.test.test
import com.lightningkite.lightningserver.settings.set
import com.lightningkite.services.data.toEmailAddress
import com.lightningkite.services.database.Database
import com.lightningkite.services.database.insertOne
import com.lightningkite.services.database.jsonfile.JsonFileDatabase
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Clock

class SoldOutRedirectTest {

    init {
        JsonFileDatabase
    }

    private fun buy(soldOutUrl: String?, limit: Int, sold: Int, requested: Int): HttpResponse {
        lateinit var response: HttpResponse
        Server.test(settings = { Server.database set Database.Settings("ram") }) {
            runBlocking {
                execute {
                    val org = Organization(name = "Test Org")
                    Server.organizations.info.table().insertOne(org)
                    Server.stripeConfig.info.table().insertOne(
                        StripeConfig(organizationId = org._id, encryptedApiKey = "", webhookSecret = "")
                    )
                    Server.events.info.table().insertOne(
                        EventWithTickets(
                            _id = "prod_test",
                            organizationId = org._id,
                            name = "Test Ball",
                            ticketLimit = limit,
                            soldOutUrl = soldOutUrl,
                        )
                    )
                    Server.purchases.info.table().insertOne(
                        Purchase(
                            eventId = "prod_test",
                            stripeCheckoutSessionId = "cs_test",
                            organizationId = org._id,
                            quantity = sold,
                            customerEmail = "guest@example.com".toEmailAddress(),
                            customerName = null,
                            amountTotal = 0,
                            currency = "usd",
                            purchasedAt = Clock.System.now(),
                        )
                    )
                }
                response = Server.checkoutBridge.buy.test(
                    queryParameters = QueryParameters(listOf("event" to "prod_test", "quantity" to requested.toString()))
                )
            }
        }
        return response
    }

    private val HttpResponse.location get() = headers[HttpHeader.Location]?.root

    @Test
    fun soldOutRedirectsWithZeroRemaining() {
        val response = buy(soldOutUrl = "https://example.com/sold-out/", limit = 10, sold = 10, requested = 1)
        assertEquals(HttpStatus.SeeOther, response.status)
        assertEquals("https://example.com/sold-out/?remaining=0", response.location)
    }

    @Test
    fun partialAvailabilityReportsWhatIsLeft() {
        val response = buy(soldOutUrl = "https://example.com/sold-out/", limit = 10, sold = 8, requested = 4)
        assertEquals("https://example.com/sold-out/?remaining=2", response.location)
    }

    @Test
    fun oversoldEventReportsZeroRemaining() {
        val response = buy(soldOutUrl = "https://example.com/sold-out/", limit = 10, sold = 12, requested = 1)
        assertEquals("https://example.com/sold-out/?remaining=0", response.location)
    }

    @Test
    fun existingQueryIsKept() {
        val response = buy(soldOutUrl = "https://example.com/?page=sold-out", limit = 10, sold = 10, requested = 1)
        assertEquals("https://example.com/?page=sold-out&remaining=0", response.location)
    }

    @Test
    fun withoutUrlShowsHtmlPage() {
        val response = buy(soldOutUrl = null, limit = 10, sold = 8, requested = 4)
        assertEquals(HttpStatus(409), response.status)
        val html = runBlocking { response.body!!.text() }
        assertContains(html, "Test Ball")
        assertContains(html, "Only 2 Left")
    }
}
