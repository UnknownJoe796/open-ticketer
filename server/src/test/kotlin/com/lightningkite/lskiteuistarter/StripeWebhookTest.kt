package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.auth.GrantedScope
import com.lightningkite.lightningserver.http.HttpHeaders
import com.lightningkite.lightningserver.http.HttpStatus
import com.lightningkite.lightningserver.runtime.test.execute
import com.lightningkite.lightningserver.runtime.test.test
import com.lightningkite.lightningserver.typed.test
import com.lightningkite.lskiteuistarter.FakeStripe.CheckoutSession
import com.lightningkite.lskiteuistarter.FakeStripe.LineItem
import com.lightningkite.lskiteuistarter.data.SetStripeKeyInput
import com.lightningkite.services.data.toEmailAddress
import com.lightningkite.services.database.Modification
import com.lightningkite.services.files.ServerFile
import com.lightningkite.services.files.serverFile
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class StripeWebhookTest {
    @Test
    fun completedCheckoutBecomesAPurchase() = scenario {
        val session = CheckoutSession("cs_1", listOf(LineItem("price_single", 2)), heardAboutUsFrom = "poster", created = 1_700_000_000)
        assertEquals(HttpStatus.OK, complete(session).status)

        val purchase = all(Server.purchases.info).single()
        assertEquals("cs_1", purchase.stripeCheckoutSessionId)
        assertEquals(event._id, purchase.eventId)
        assertEquals(org._id, purchase.organizationId)
        assertEquals(2, purchase.quantity)
        assertEquals("buyer@example.com".toEmailAddress(), purchase.customerEmail)
        assertEquals("Betty Buyer", purchase.customerName)
        assertEquals(5000, purchase.amountTotal)
        assertEquals("usd", purchase.currency)
        assertEquals(1_700_000_000, purchase.purchasedAt.epochSeconds)
        assertEquals("poster", purchase.heardAboutUsFrom)
    }

    @Test
    fun buyerIsEmailedAScannableTicket() = scenario {
        complete(CheckoutSession("cs_1", listOf(LineItem("price_single", 2))))

        val purchase = all(Server.purchases.info).single()
        assertTrue(purchase.emailSent)
        assertEquals(qr(purchase), purchase.qrCodeData)

        val email = emails.single()
        assertEquals("Your Ticket - Spring Ball", email.subject)
        assertEquals("buyer@example.com".toEmailAddress(), email.to.single().value)
        assertEquals(listOf("ticket-qr.png"), email.attachments.map { it.filename })
        assertContains(email.html, ">$50.00<")
    }

    @Test
    fun repeatedDeliveryChangesNothing() = scenario {
        val session = CheckoutSession("cs_1", listOf(LineItem("price_single", 2)))
        complete(session)
        assertEquals(HttpStatus.OK, webhook(FakeStripe.event(session)).status)
        assertEquals(1, all(Server.purchases.info).size)
        assertEquals(1, emails.size)
    }

    @Test
    fun aBankPaymentBecomesAPurchaseWhenItArrives() = scenario {
        val pending = CheckoutSession("cs_1", listOf(LineItem("price_single", 2)), paymentStatus = "unpaid")
        assertEquals(HttpStatus.OK, complete(pending).status)
        assertTrue(all(Server.purchases.info).isEmpty())
        assertTrue(emails.isEmpty())

        val body = FakeStripe.event(pending.copy(paymentStatus = "paid"), type = "checkout.session.async_payment_succeeded")
        assertEquals(HttpStatus.OK, webhook(body).status)
        assertEquals(2, all(Server.purchases.info).single().quantity)
        assertEquals(1, emails.size)
    }

    @Test
    fun aFreeCheckoutIsAPurchase() = scenario {
        complete(CheckoutSession("cs_1", listOf(LineItem("price_free", 1)), amountTotal = 0, paymentStatus = "no_payment_required"))
        assertEquals(1, all(Server.purchases.info).size)
    }

    @Test
    fun syncWaitsForBankPayments() = scenario {
        val config = all(Server.stripeConfig.info).single()
        val fiveDaysAgo = Clock.System.now() - 5.days
        val pending = CheckoutSession("cs_1", listOf(LineItem("price_single", 1)), paymentStatus = "unpaid", created = fiveDaysAgo.epochSeconds)
        stripe.sessions += pending
        Server.stripeConfig.rest.modify.test(config._id, auth(systemAdmin), Modification { it.lastSyncedAt assign fiveDaysAgo })
        repeat(2) { syncStripe() }
        assertTrue(all(Server.purchases.info).isEmpty())

        stripe.refusals["/v1/checkout/sessions/cs_1"] = "Try again later"
        syncStripe()
        stripe.refusals.clear()
        stripe.sessions[0] = pending.copy(paymentStatus = "paid")
        repeat(2) { syncStripe() }
        assertEquals(1, all(Server.purchases.info).size)
        assertEquals(1, emails.size)
        assertTrue(all(Server.stripeConfig.info).single().awaitingPayment.isEmpty())
    }

    @Test
    fun aDeletedPurchaseStaysDeletedWhileABankPaymentIsPending() = scenario {
        val config = all(Server.stripeConfig.info).single()
        val fiveDaysAgo = Clock.System.now() - 5.days
        Server.stripeConfig.rest.modify.test(config._id, auth(systemAdmin), Modification { it.lastSyncedAt assign fiveDaysAgo })
        stripe.sessions += CheckoutSession("cs_pending", listOf(LineItem("price_single", 1)), paymentStatus = "unpaid")
        stripe.sessions += CheckoutSession("cs_refunded", listOf(LineItem("price_single", 1)), created = fiveDaysAgo.epochSeconds)
        syncStripe()
        val refunded = all(Server.purchases.info).single()
        Server.purchases.rest.deleteItem.test(refunded._id, auth(systemAdmin), Unit)
        syncStripe()
        assertTrue(all(Server.purchases.info).isEmpty())
        assertEquals(1, emails.size)
    }

    @Test
    fun syncStopsWaitingForABankPaymentAfterTwoWeeks() = scenario {
        val config = all(Server.stripeConfig.info).single()
        val monthAgo = Clock.System.now() - 30.days
        Server.stripeConfig.rest.modify.test(config._id, auth(systemAdmin), Modification { it.lastSyncedAt assign monthAgo })
        stripe.sessions += CheckoutSession("cs_1", listOf(LineItem("price_single", 1)), paymentStatus = "unpaid", created = (Clock.System.now() - 15.days).epochSeconds)
        syncStripe()
        assertTrue(all(Server.stripeConfig.info).single().awaitingPayment.isEmpty())
    }

    @Test
    fun severalLineItemsAddUp() = scenario {
        complete(CheckoutSession("cs_1", listOf(LineItem("price_four", 4), LineItem("price_single", 1))))
        assertEquals(5, all(Server.purchases.info).single().quantity)
    }

    @Test
    fun anUnknownProductBecomesAnEvent() = scenario {
        complete(CheckoutSession("cs_1", listOf(LineItem("price_x", 1, product = "prod_new", description = "New Year's Eve"))))
        val created = assertNotNull(all(Server.events.info).find { it._id == "prod_new" })
        assertEquals("New Year's Eve", created.name)
        assertEquals(org._id, created.organizationId)
    }

    @Test
    fun salesCountAgainstTheLimit() = scenario {
        stripe.price("price_single", 2500)
        complete(CheckoutSession("cs_1", listOf(LineItem("price_single", 10))))
        assertEquals(HttpStatus(409), buy("event" to event._id, "quantity" to "1").status)
    }

    @Test
    fun unsignedAndWronglySignedCallsAreRefused() = scenario {
        val body = FakeStripe.event(CheckoutSession("cs_1", listOf(LineItem("price_single", 1))))
        assertEquals(HttpStatus.BadRequest, webhook(body, signature = null).status)
        assertEquals(HttpStatus.Unauthorized, webhook(body, FakeStripe.sign(body, "whsec_wrong")).status)
        assertEquals(HttpStatus.Unauthorized, webhook("$body ", FakeStripe.sign(body, webhookSecret)).status)
        assertTrue(all(Server.purchases.info).isEmpty())
    }

    @Test
    fun theSignatureDecidesTheOrganization() = scenario {
        Server.stripeConfig.setKey.test(auth(systemAdmin), SetStripeKeyInput(otherOrg._id, "sk_test_other", "whsec_other"))
        val session = CheckoutSession("cs_1", listOf(LineItem("price_x", 1, product = "prod_other")))
        stripe.sessions += session
        val body = FakeStripe.event(session)
        assertEquals(HttpStatus.OK, webhook(body, FakeStripe.sign(body, "whsec_other")).status)
        assertEquals(otherOrg._id, all(Server.purchases.info).single().organizationId)
        assertEquals("sk_test_other", stripe.requests.last().apiKey)
    }

    @Test
    fun aSaleGoesToTheOrganizationThatRunsTheEvent() = scenario {
        // Both organizations use one Stripe account.
        Server.stripeConfig.setKey.test(auth(systemAdmin), SetStripeKeyInput(otherOrg._id, apiKey, webhookSecret))
        save(Server.events.info, event.copy(_id = "prod_other", organizationId = otherOrg._id))
        complete(CheckoutSession("cs_1", listOf(LineItem("price_x", 1, product = "prod_other"))))
        complete(CheckoutSession("cs_2", listOf(LineItem("price_single", 1))))
        stripe.sessions += CheckoutSession("cs_3", listOf(LineItem("price_x", 1, product = "prod_other")))
        stripe.sessions += CheckoutSession("cs_4", listOf(LineItem("price_single", 1)))
        syncStripe()

        val sellers = all(Server.purchases.info).associate { it.stripeCheckoutSessionId to it.organizationId }
        assertEquals(mapOf("cs_1" to otherOrg._id, "cs_2" to org._id, "cs_3" to otherOrg._id, "cs_4" to org._id), sellers)
        assertEquals(4, emails.size)
    }

    @Test
    fun salesFromAnotherAccountDoNotCountAgainstTheEvent() = scenario {
        Server.stripeConfig.setKey.test(auth(systemAdmin), SetStripeKeyInput(otherOrg._id, "sk_test_other", "whsec_other"))
        val session = CheckoutSession("cs_1", listOf(LineItem("price_x", 10)))
        stripe.sessions += session
        val body = FakeStripe.event(session)
        webhook(body, FakeStripe.sign(body, "whsec_other"))
        assertTrue(all(Server.purchases.info).isEmpty())
    }

    @Test
    fun otherEventTypesAreAcceptedAndIgnored() = scenario {
        val body = FakeStripe.event(CheckoutSession("cs_1", emptyList()), type = "checkout.session.expired")
        assertEquals(HttpStatus.OK, webhook(body).status)
        assertTrue(all(Server.purchases.info).isEmpty())
    }

    @Test
    fun syncPicksUpSessionsTheWebhookMissed() = scenario {
        complete(CheckoutSession("cs_seen", listOf(LineItem("price_single", 1))))
        stripe.sessions += CheckoutSession("cs_missed", listOf(LineItem("price_single", 3)), heardAboutUsFrom = "friend")
        stripe.sessions += CheckoutSession("cs_open", listOf(LineItem("price_single", 1)), status = "open")

        syncStripe()

        val purchases = all(Server.purchases.info).associateBy { it.stripeCheckoutSessionId }
        assertEquals(setOf("cs_seen", "cs_missed"), purchases.keys)
        assertEquals(3, purchases.getValue("cs_missed").quantity)
        assertEquals("friend", purchases.getValue("cs_missed").heardAboutUsFrom)
        assertEquals(2, emails.size)
        val lastSynced = assertNotNull(all(Server.stripeConfig.info).single().lastSyncedAt)
        assertTrue(Clock.System.now() - lastSynced < 1.hours)
    }

    @Test
    fun packsCountEveryTicketInThem() = scenario {
        stripe.price("price_single", 2500)
        stripe.price("price_pack", 9000, ticketCount = 4)
        complete(CheckoutSession("cs_webhook", listOf(LineItem("price_pack", 2), LineItem("price_single", 1))))
        stripe.sessions += CheckoutSession("cs_synced", listOf(LineItem("price_pack", 1)))
        syncStripe()

        val quantities = all(Server.purchases.info).associate { it.stripeCheckoutSessionId to it.quantity }
        assertEquals(mapOf("cs_webhook" to 9, "cs_synced" to 4), quantities)
    }

    @Test
    fun syncFindsSessionsOpenedBeforeTheLastSync() = scenario {
        syncStripe()
        val anHourAgo = (Clock.System.now() - 1.hours).epochSeconds
        stripe.sessions += CheckoutSession("cs_slow", listOf(LineItem("price_single", 1)), created = anHourAgo)
        syncStripe()
        assertEquals(listOf("cs_slow"), all(Server.purchases.info).map { it.stripeCheckoutSessionId })
    }

    @Test
    fun syncReadsEveryPage() = scenario {
        repeat(150) { stripe.sessions += CheckoutSession("cs_$it", listOf(LineItem("price_single", 1))) }
        syncStripe()
        assertEquals(150, all(Server.purchases.info).size)
    }

    @Test
    fun oneBadSessionDoesNotStopTheSync() = scenario {
        val now = Clock.System.now().epochSeconds
        stripe.sessions += CheckoutSession("cs_no_items", emptyList(), created = now)
        stripe.sessions += CheckoutSession("cs_good", listOf(LineItem("price_single", 1)), created = now - 60)
        syncStripe()
        assertEquals(listOf("cs_good"), all(Server.purchases.info).map { it.stripeCheckoutSessionId })
    }

    @Test
    fun ticketsCanBeSentAgain() = scenario {
        complete(CheckoutSession("cs_1", listOf(LineItem("price_single", 2))))
        val purchase = all(Server.purchases.info).single()

        Server.purchases.resendTicket.test(purchase._id, auth(orgAdmin), Unit)
        assertEquals(2, emails.size)
        assertEquals(emails[0].subject, emails[1].subject)

        assertRefused { Server.purchases.resendTicket.test(purchase._id, auth(stranger), Unit) }
        assertEquals(2, emails.size)
    }

    @Test
    fun theTicketPageShowsItsCodeInABrowser() = scenario {
        val purchase = purchase(quantity = 1)
        val accessToken = execute {
            val (_, refreshToken) = UserAuth.session.newSession(subjectId = orgAdmin._id, scopes = setOf(GrantedScope.root))
            UserAuth.session.tokenSimple.test(null, refreshToken.string)
        }
        val page = Server.purchases.viewTicketEmail.test(purchase._id, headers = HttpHeaders("Authorization" to "Bearer $accessToken"))
        assertEquals(HttpStatus.OK, page.status)
        val html = page.body!!.text()
        assertFalse("cid:" in html, "cid: addresses only work inside an email")
        assertContains(html, "data:image/png;base64,")
    }

    @Test
    fun aCheckoutThatCouldNotBeSavedIsTriedAgainLater() = scenario {
        syncStripe()
        val before = all(Server.stripeConfig.info).single().lastSyncedAt
        stripe.sessions += CheckoutSession("cs_1", listOf(LineItem("price_single", 1)))
        stripe.duringLineItems = { throw IllegalStateException("Stripe is unreachable") }
        syncStripe()
        assertEquals(before, all(Server.stripeConfig.info).single().lastSyncedAt)

        stripe.duringLineItems = {}
        syncStripe()
        assertEquals("cs_1", all(Server.purchases.info).single().stripeCheckoutSessionId)
    }

    @Test
    fun aCheckoutThatCanNeverBeSavedDoesNotHoldTheSyncBack() = scenario {
        syncStripe()
        val before = all(Server.stripeConfig.info).single().lastSyncedAt!!
        stripe.sessions += CheckoutSession("cs_no_email", listOf(LineItem("price_single", 1)), email = null)
        stripe.sessions += CheckoutSession("cs_bad_email", listOf(LineItem("price_single", 1)), email = "nobody")
        stripe.sessions += CheckoutSession("cs_no_items", emptyList())
        syncStripe()
        assertTrue(all(Server.stripeConfig.info).single().lastSyncedAt!! > before)
    }

    @Test
    fun aMissingEventPictureDoesNotStopTheTicket() = scenario {
        val deleted = execute { Server.files().root.then("deleted.png").serverFile }
        val moved = ServerFile("https://old-storage.example.com/ball.png")
        for ((id, image) in mapOf("prod_deleted" to deleted, "prod_moved" to moved)) {
            save(Server.events.info, event.copy(_id = id, image = image))
            complete(CheckoutSession("cs_$id", listOf(LineItem("price_single", 1, product = id))))
        }
        assertEquals(2, emails.size)
        for (email in emails) {
            assertEquals(listOf("ticket-qr.png"), email.attachments.map { it.filename })
            assertFalse("cid:event.png" in email.html)
        }
    }

    @Test
    fun aTicketWhoseEmailFailsCanStillBeCheckedIn() = scenario(emailUrl = "failing") {
        complete(CheckoutSession("cs_1", listOf(LineItem("price_single", 1))))
        val purchase = all(Server.purchases.info).single()
        assertFalse(purchase.emailSent)
        assertEquals(qr(purchase), purchase.qrCodeData)
    }
}
