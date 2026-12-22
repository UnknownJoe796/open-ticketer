package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.runtime.test.TestRunner
import com.lightningkite.lightningserver.typed.test
import com.lightningkite.lskiteuistarter.data.RedeemTicketInput
import com.lightningkite.lskiteuistarter.data.RedeemTicketResult
import com.lightningkite.lskiteuistarter.data.VerifyQRInput
import com.lightningkite.lskiteuistarter.data.VerifyQRResult
import com.lightningkite.services.database.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class ScanningTest {
    context(_: TestRunner<Server>)
    private suspend fun Scenario.verify(user: User, qr: String): VerifyQRResult =
        Server.scanner.verify.test(auth(user), VerifyQRInput(qr))

    context(_: TestRunner<Server>)
    private suspend fun Scenario.redeem(user: User, qr: String, quantity: Int, notes: String? = null): RedeemTicketResult =
        Server.redemptions.redeem.test(auth(user), RedeemTicketInput(qr, quantity, notes))

    @Test
    fun verifyingShowsTheTicketWithoutUsingIt() = scenario {
        val purchase = purchase(quantity = 3)
        repeat(2) {
            val result = verify(scanner, qr(purchase))
            assertTrue(result.valid)
            assertEquals(purchase._id, result.purchase?._id)
            assertEquals(3, result.remainingQuantity)
        }
        assertTrue(all(Server.redemptions.info).isEmpty())
    }

    @Test
    fun redeemingRecordsWhoLetThemIn() = scenario {
        val purchase = purchase(quantity = 2)
        val result = redeem(scanner, qr(purchase), 2, notes = "Side door")
        assertTrue(result.success)
        assertEquals(0, result.remainingQuantity)

        val redemption = all(Server.redemptions.info).single()
        assertEquals(result.redemption, redemption)
        assertEquals(purchase._id, redemption.purchaseId)
        assertEquals(event._id, redemption.eventId)
        assertEquals(2, redemption.quantityRedeemed)
        assertEquals(scanner._id, redemption.scannedByUserId)
        assertEquals("Sam Scanner", redemption.scannedByName)
        assertEquals("Side door", redemption.notes)
    }

    @Test
    fun checkInsAreMadeByRedeemingAndSeenByMembers() = scenario {
        val purchase = purchase(quantity = 2)
        val redemption = redeem(scanner, qr(purchase), 1).redemption!!
        for (user in listOf(scanner, orgAdmin, systemAdmin))
            assertEquals(listOf(redemption), Server.redemptions.rest.query.test(auth(user), Query()))
        for (user in listOf(stranger, otherScanner))
            assertEquals(emptyList(), Server.redemptions.rest.query.test(auth(user), Query()))

        for (user in listOf(stranger, otherScanner, scanner, orgAdmin))
            assertRefused { Server.redemptions.rest.insert.test(auth(user), redemption.copy(_id = Uuid.random(), scannedByUserId = user._id)) }
        assertEquals(listOf(redemption), all(Server.redemptions.info))
    }

    @Test
    fun aUsedTicketIsRefusedTheSecondTime() = scenario {
        val code = qr(purchase(quantity = 1))
        assertTrue(redeem(scanner, code, 1).success)

        val second = redeem(scanner, code, 1)
        assertFalse(second.success)
        assertNull(second.redemption)
        assertEquals(1, all(Server.redemptions.info).size)

        val verified = verify(scanner, code)
        assertTrue(verified.valid)
        assertEquals(0, verified.remainingQuantity)
        assertEquals(1, verified.redemptions.size)
        assertEquals("All tickets have been redeemed.", verified.message)
    }

    @Test
    fun aTicketScannedAtSeveralDoorsAtOnceLetsInItsQuantity() = scenario {
        repeat(50) { round ->
            val purchase = purchase(quantity = 3, session = "cs_$round")
            val code = qr(purchase)
            val results = withContext(Dispatchers.Default) {
                List(8) { async { redeem(scanner, code, 1) } }.awaitAll()
            }
            assertEquals(3, results.count { it.success })
            assertEquals(3, all(Server.redemptions.info).count { it.purchaseId == purchase._id })
        }
    }

    @Test
    fun aCheckInSentAgainCountsOnce() = scenario {
        val code = qr(purchase(quantity = 2))
        val input = RedeemTicketInput(code, attempt = Uuid.random())
        val first = Server.redemptions.redeem.test(auth(scanner), input)
        val again = Server.redemptions.redeem.test(auth(scanner), input)
        assertTrue(again.success)
        assertEquals(first.redemption, again.redemption)
        assertEquals(1, again.remainingQuantity)
        assertEquals(1, all(Server.redemptions.info).size)

        assertEquals(0, Server.redemptions.redeem.test(auth(scanner), input.copy(attempt = Uuid.random())).remainingQuantity)
    }

    @Test
    fun aGroupCanArriveInParts() = scenario {
        val code = qr(purchase(quantity = 5))
        assertEquals(3, redeem(scanner, code, 2).remainingQuantity)
        val tooMany = redeem(scanner, code, 4)
        assertFalse(tooMany.success)
        assertContains(tooMany.message, "Remaining: 3")
        assertEquals(0, redeem(scanner, code, 3).remainingQuantity)
        assertEquals(5, all(Server.redemptions.info).sumOf { it.quantityRedeemed })
    }

    @Test
    fun atLeastOneTicketIsRedeemed() = scenario {
        val code = qr(purchase(quantity = 2))
        redeem(scanner, code, 1)
        for (quantity in listOf(0, -1, Int.MIN_VALUE)) assertRefused { redeem(scanner, code, quantity) }
        assertFalse(redeem(scanner, code, Int.MAX_VALUE).success)
        assertEquals(1, all(Server.redemptions.info).size)
    }

    @Test
    fun forgedCodesAreRefused() = scenario {
        val real = qr(purchase(quantity = 1, session = "cs_1"))
        val other = qr(purchase(quantity = 1, session = "cs_2"))
        val swapped = real.substringBefore('.') + "." + other.substringAfter('.')
        for (code in listOf(swapped, "", "nonsense", "a.b")) {
            assertFalse(verify(scanner, code).valid, code)
            assertFalse(redeem(scanner, code, 1).success, code)
        }
        assertTrue(all(Server.redemptions.info).isEmpty())
    }

    @Test
    fun aSignedCodeForAMissingPurchaseIsRefused() = scenario {
        val code = qr(Uuid.random())
        assertEquals("Purchase not found", verify(scanner, code).message)
        assertEquals("Purchase not found", redeem(scanner, code, 1).message)
    }

    @Test
    fun onlyTheOrganizationsPeopleCanScan() = scenario {
        val code = qr(purchase(quantity = 1))
        for (user in listOf(stranger, otherScanner)) {
            val verified = verify(user, code)
            assertFalse(verified.valid)
            assertNull(verified.purchase)
            assertFalse(redeem(user, code, 1).success)
        }
        assertTrue(all(Server.redemptions.info).isEmpty())
        assertTrue(redeem(orgAdmin, code, 1).success)
    }

    @Test
    fun systemAdminsCanRedeemAnywhere() = scenario {
        assertTrue(redeem(systemAdmin, qr(purchase(quantity = 1)), 1).success)
    }

    @Test
    fun systemAdminsCanVerifyAnywhere() = scenario {
        assertTrue(verify(systemAdmin, qr(purchase(quantity = 1))).valid)
    }

    @Test
    fun scannersSeeWhichEventATicketIsFor() = scenario {
        assertEquals("Spring Ball", verify(scanner, qr(purchase(quantity = 1))).eventName)
    }
}
