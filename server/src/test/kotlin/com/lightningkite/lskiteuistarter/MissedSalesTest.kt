package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.http.HttpStatus
import com.lightningkite.lightningserver.runtime.test.TestRunner
import com.lightningkite.lightningserver.typed.test
import com.lightningkite.lskiteuistarter.FakeStripe.CheckoutSession
import com.lightningkite.lskiteuistarter.FakeStripe.LineItem
import com.lightningkite.lskiteuistarter.data.RedeemTicketInput
import com.lightningkite.lskiteuistarter.data.VerifyQRInput
import com.lightningkite.services.database.Modification
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** Recovering sales that were never recorded, by moving `lastSyncedAt` back as a system admin. */
class MissedSalesTest {
    private val now = Clock.System.now()

    context(_: TestRunner<Server>)
    private suspend fun Scenario.syncFrom(lastSyncedAt: Instant?) {
        val config = all(Server.stripeConfig.info).single()
        Server.stripeConfig.rest.modify.test(config._id, auth(systemAdmin), Modification { it.lastSyncedAt assign lastSyncedAt })
        syncStripe()
    }

    private fun sale(id: String, opened: Instant) =
        CheckoutSession(id, listOf(LineItem("price_single", 1)), email = "$id@example.com", created = opened.epochSeconds)

    private fun Scenario.emailed() = emails.map { it.to.single().value.raw }

    @Test
    fun onlyBuyersOfUnrecordedSalesAreEmailedAndOnlyOnce() = scenario {
        complete(sale("recorded", now - 5.days))
        complete(sale("used", now - 5.days))
        val used = all(Server.purchases.info).single { it.stripeCheckoutSessionId == "used" }
        assertTrue(Server.redemptions.redeem.test(auth(scanner), RedeemTicketInput(used.qrCodeData!!)).success)
        syncStripe()
        stripe.sessions += sale("missed", now - 4.days)
        stripe.sessions += sale("abandoned", now - 4.days).copy(status = "expired")
        val before = all(Server.purchases.info)
        assertEquals(listOf("recorded@example.com", "used@example.com"), emailed())

        repeat(3) { syncFrom(now - 6.days) }

        assertEquals(listOf("recorded@example.com", "used@example.com", "missed@example.com"), emailed())
        val after = all(Server.purchases.info)
        assertEquals(3, after.size)
        assertEquals(before.toSet(), after.filter { it.stripeCheckoutSessionId != "missed" }.toSet())
        for (purchase in after) assertTrue(Server.scanner.verify.test(auth(scanner), VerifyQRInput(purchase.qrCodeData!!)).valid)
        assertFalse(Server.redemptions.redeem.test(auth(scanner), RedeemTicketInput(used.qrCodeData!!)).success)
        assertEquals(apiKey, stripe.requests.last().apiKey)
    }

    @Test
    fun aDeletedPurchaseComesBackAsANewTicket() = scenario {
        complete(sale("deleted", now - 2.hours))
        val original = all(Server.purchases.info).single()
        Server.purchases.rest.deleteItem.test(original._id, auth(systemAdmin), Unit)
        syncStripe()
        val recreated = all(Server.purchases.info).single()
        assertEquals(2, emails.size)
        assertFalse(Server.scanner.verify.test(auth(scanner), VerifyQRInput(original.qrCodeData!!)).valid)
        assertTrue(Server.scanner.verify.test(auth(scanner), VerifyQRInput(recreated.qrCodeData!!)).valid)
    }

    @Test
    fun anInterruptedRecoveryContinuesWithoutRepeatingItself() = scenario {
        syncStripe()
        stripe.sessions += sale("newer", now - 2.days)
        stripe.sessions += sale("older", now - 3.days)
        stripe.duringLineItems = { if (it == "older") throw IllegalStateException("Stripe is unreachable") }
        syncFrom(now - 5.days)
        assertEquals(listOf("newer@example.com"), emailed())

        stripe.duringLineItems = {}
        syncStripe()
        assertEquals(listOf("newer@example.com", "older@example.com"), emailed())
    }

    @Test
    fun recoveryLeavesAFailedEmailForResendTickets() = scenario(emailUrl = "failing") {
        stripe.sessions += sale("missed", now - 4.days)
        repeat(2) { syncFrom(now - 5.days) }
        assertFalse(all(Server.purchases.info).single().emailSent)
    }

    @Test
    fun aFailedEmailIsSentAgainForADay() = scenario {
        val ages = mapOf("sending" to 0.hours, "failed" to 2.hours, "old" to 2.days)
        for ((id, age) in ages) {
            complete(sale(id, now))
            val purchase = all(Server.purchases.info).single { it.stripeCheckoutSessionId == id }
            Server.purchases.rest.modify.test(purchase._id, auth(systemAdmin), Modification {
                it.emailSent assign false
                it.created assign now - age
            })
        }
        repeat(2) { syncStripe() }
        assertEquals(ages.keys.map { "$it@example.com" } + "failed@example.com", emailed())
    }

    @Test
    fun resendingAllOnlyReachesBuyersWhoWereNeverEmailed() = scenario {
        complete(sale("emailed", now))
        complete(sale("unsent", now))
        val unsent = all(Server.purchases.info).single { it.stripeCheckoutSessionId == "unsent" }
        Server.purchases.rest.modify.test(unsent._id, auth(systemAdmin), Modification { it.emailSent assign false })

        assertEquals(1, Server.purchases.resendAllUnmarked.test(auth(systemAdmin), Unit))
        assertEquals(0, Server.purchases.resendAllUnmarked.test(auth(systemAdmin), Unit))
        assertEquals(listOf("emailed@example.com", "unsent@example.com", "unsent@example.com"), emailed())
    }

    @Test
    fun connectingStripeDoesNotEmailEveryoneWhoEverBoughtSomething() = scenario {
        stripe.sessions += sale("last_year", now - 365.days)
        stripe.sessions += sale("today", now)
        syncStripe()
        assertEquals(listOf("today@example.com"), emailed())
    }

    @Test
    fun correctingAPacksCountKeepsItsTicketAndEmailsNobody() = scenario {
        complete(CheckoutSession("old_pack", listOf(LineItem("price_pack", 1))))
        val purchase = all(Server.purchases.info).single()
        assertTrue(Server.redemptions.redeem.test(auth(scanner), RedeemTicketInput(purchase.qrCodeData!!)).success)

        Server.purchases.rest.modify.test(purchase._id, auth(systemAdmin), Modification { it.quantity assign 4 })

        assertEquals(3, Server.scanner.verify.test(auth(scanner), VerifyQRInput(purchase.qrCodeData!!)).remainingQuantity)
        assertEquals(1, emails.size)
    }

    @Test
    fun aSaleReportedDuringASyncIsRecordedOnce() = scenario {
        syncStripe()
        val session = sale("both", now)
        stripe.sessions += session
        stripe.duringLineItems = {
            stripe.duringLineItems = {}
            runBlocking { assertEquals(HttpStatus.OK, webhook(FakeStripe.event(session)).status) }
        }
        repeat(2) { syncStripe() }
        assertEquals(1, all(Server.purchases.info).size)
        assertEquals(1, emails.size)
        assertTrue(all(Server.stripeConfig.info).single().lastSyncedAt!! > now)
    }

    @Test
    fun laterSalesAreRecordedWhileOneCheckoutKeepsFailing() = scenario {
        syncStripe()
        val stuckAt = all(Server.stripeConfig.info).single().lastSyncedAt
        stripe.sessions += sale("failing", now - 1.hours)
        stripe.duringLineItems = { if (it == "failing") throw IllegalStateException("Stripe can't find its items") }
        repeat(3) {
            stripe.sessions += sale("later_$it", now)
            syncStripe()
            assertEquals(it + 1, all(Server.purchases.info).size)
        }
        assertEquals(stuckAt, all(Server.stripeConfig.info).single().lastSyncedAt)
    }
}
