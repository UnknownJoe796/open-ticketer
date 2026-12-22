package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.http.*
import com.lightningkite.lightningserver.runtime.test.test
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BuyTest {
    private val Scenario.checkout get() = stripe.requests.single { it.method == "POST" && it.path == "/v1/checkout/sessions" }

    @Test
    fun sendsBuyerToStripeCheckout() = scenario {
        stripe.price("price_single", 2500)
        val response = buy("event" to event._id, "quantity" to "3")
        assertEquals(HttpStatus.SeeOther, response.status)
        assertEquals("https://checkout.stripe.test/cs_created", response.location)
        assertEquals("payment", checkout.form["mode"])
        assertEquals("price_single", checkout.form["line_items[0][price]"])
        assertEquals("3", checkout.form["line_items[0][quantity]"])
        assertContains(checkout.form.getValue("success_url"), "/buy/receipt?event=prod_ball&session_id={CHECKOUT_SESSION_ID}")
    }

    @Test
    fun usesTheOrganizationsOwnStripeKey() = scenario {
        stripe.price("price_single", 2500)
        buy("event" to event._id, "quantity" to "1")
        assertEquals(setOf<String?>(apiKey), stripe.requests.map { it.apiKey }.toSet())
    }

    @Test
    fun packPricesAreBoughtByThePack() = scenario {
        stripe.price("price_single", 2500)
        stripe.price("price_four", 8000, ticketCount = 4)
        buy("event" to event._id, "quantity" to "5")
        assertEquals("price_four", checkout.form["line_items[0][price]"])
        assertEquals("1", checkout.form["line_items[0][quantity]"])
        assertEquals("price_single", checkout.form["line_items[1][price]"])
        assertEquals("1", checkout.form["line_items[1][quantity]"])
    }

    @Test
    fun transformQuantityPricesAreBoughtByTheTicket() = scenario {
        stripe.price("price_four", 8000, divideBy = 4)
        buy("event" to event._id, "quantity" to "8")
        assertEquals("8", checkout.form["line_items[0][quantity]"])
    }

    @Test
    fun taxRateIsAppliedWhenTheEventHasOne() = scenario {
        save(Server.events.info, event.copy(_id = "prod_taxed", taxRateId = "txr_1"))
        stripe.price("price_single", 2500)
        buy("event" to "prod_taxed", "quantity" to "1")
        assertEquals("txr_1", checkout.form["line_items[0][tax_rates][0]"])
    }

    @Test
    fun returnPathsGoToTheOrganizationsDomain() = scenario {
        stripe.price("price_single", 2500)
        buy("event" to event._id, "quantity" to "1", "success" to "/thanks", "cancel" to "/tickets")
        assertEquals("https://ball.example.com/thanks?session_id={CHECKOUT_SESSION_ID}", checkout.form["success_url"])
        assertEquals("https://ball.example.com/tickets", checkout.form["cancel_url"])
    }

    @Test
    fun returnPathsNeedADomain() = scenario {
        save(Server.events.info, event.copy(_id = "prod_other", organizationId = otherOrg._id))
        save(Server.stripeConfig.info, all(Server.stripeConfig.info).single().copy(_id = kotlin.uuid.Uuid.random(), organizationId = otherOrg._id))
        stripe.price("price_single", 2500)
        assertEquals(HttpStatus.BadRequest, buy("event" to "prod_other", "quantity" to "1", "success" to "/thanks").status)
    }

    @Test
    fun badRequestsAreRefusedWithoutCallingStripe() = scenario {
        assertEquals(HttpStatus.BadRequest, buy("quantity" to "1").status)
        assertEquals(HttpStatus.BadRequest, buy("event" to event._id).status)
        assertEquals(HttpStatus.BadRequest, buy("event" to event._id, "quantity" to "0").status)
        assertEquals(HttpStatus.BadRequest, buy("event" to event._id, "quantity" to "two").status)
        assertEquals(HttpStatus.NotFound, buy("event" to "prod_missing", "quantity" to "1").status)
        assertTrue(stripe.requests.isEmpty())
    }

    @Test
    fun eventWithoutPricesIsNotFound() = scenario {
        assertEquals(HttpStatus.NotFound, buy("event" to event._id, "quantity" to "1").status)
    }

    @Test
    fun theLastTicketsCanBeBoughtButNoMore() = scenario {
        stripe.price("price_single", 2500)
        purchase(quantity = 8)
        assertEquals(HttpStatus.SeeOther, buy("event" to event._id, "quantity" to "2").status)
        stripe.requests.clear()
        assertEquals(HttpStatus(409), buy("event" to event._id, "quantity" to "3").status)
        assertTrue(stripe.requests.isEmpty())
    }

    @Test
    fun hugeQuantitiesAreRefusedLikeOthers() = scenario {
        stripe.price("price_single", 2500)
        purchase(quantity = 8)
        assertEquals(HttpStatus(409), buy("event" to event._id, "quantity" to "${Int.MAX_VALUE}").status)
        assertTrue(stripe.requests.isEmpty())
    }

    @Test
    fun aPackThatHoldsMoreThanIsLeftIsNotSold() = scenario {
        stripe.price("price_four", 8000, ticketCount = 4)
        purchase(quantity = 7)
        val response = buy("event" to event._id, "quantity" to "3")
        assertEquals(HttpStatus(409), response.status)
        assertContains(response.body!!.text(), "getting 3 means buying 4")
        assertTrue(stripe.requests.none { it.method == "POST" })
    }

    @Test
    fun otherEventsSalesDoNotCount() = scenario {
        stripe.price("price_single", 2500)
        save(Server.events.info, event.copy(_id = "prod_other"))
        purchase(quantity = 10)
        assertEquals(HttpStatus.SeeOther, buy("event" to "prod_other", "quantity" to "10").status)
    }

    @Test
    fun buyersSeeAFriendlyPageWhenStripeRefuses() = scenario {
        stripe.price("price_single", 2500)
        for (path in listOf("/v1/checkout/sessions", "/v1/checkout/sessions/cs_paid")) stripe.refusals[path] = "No such tax rate: 'txr_1'"
        val receipt = Server.checkoutBridge.receipt.test(
            queryParameters = QueryParameters(listOf("event" to event._id, "session_id" to "cs_paid"))
        )
        for (response in listOf(buy("event" to event._id, "quantity" to "1"), receipt)) {
            assertEquals(HttpStatus.InternalServerError, response.status)
            val html = response.body!!.text()
            assertContains(html, "Something Went Wrong")
            assertFalse("txr_1" in html)
        }
    }

    @Test
    fun buyersSeeAFriendlyPageWhenStripeWontListPrices() = scenario {
        stripe.refusals["/v1/prices"] = "Expired API Key provided"
        val response = buy("event" to event._id, "quantity" to "1")
        assertEquals(HttpStatus.InternalServerError, response.status)
        assertContains(response.body!!.text(), "Something Went Wrong")
    }

    @Test
    fun receiptGoesToStripesReceipt() = scenario {
        stripe.sessions += FakeStripe.CheckoutSession("cs_paid", listOf(FakeStripe.LineItem("price_single", 1)), paymentIntent = "pi_1")
        val response = Server.checkoutBridge.receipt.test(
            queryParameters = QueryParameters(listOf("event" to event._id, "session_id" to "cs_paid"))
        )
        assertEquals("https://pay.stripe.test/receipt", response.location)
    }

    @Test
    fun receiptThanksTheBuyerWhenStripeHasNone() = scenario {
        stripe.sessions += FakeStripe.CheckoutSession("cs_free", listOf(FakeStripe.LineItem("price_single", 1)))
        val response = Server.checkoutBridge.receipt.test(
            queryParameters = QueryParameters(listOf("event" to event._id, "session_id" to "cs_free"))
        )
        assertEquals(HttpStatus.OK, response.status)
        assertNull(response.location)
        assertContains(response.body!!.text(), "Thank You!")
    }
}
