package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.auth.testAuth
import com.lightningkite.lightningserver.definition.secretBasis
import com.lightningkite.lightningserver.encryption.SecretBasis
import com.lightningkite.lightningserver.runtime.test.TestRunner
import com.lightningkite.lightningserver.runtime.test.execute
import com.lightningkite.lightningserver.runtime.test.test
import com.lightningkite.lightningserver.settings.set
import com.lightningkite.lightningserver.typed.ModelInfo
import com.lightningkite.lightningserver.typed.test
import com.lightningkite.lskiteuistarter.data.RedeemTicketInput
import com.lightningkite.lskiteuistarter.data.options
import com.lightningkite.services.data.toEmailAddress
import com.lightningkite.services.database.Condition
import com.lightningkite.services.database.Database
import com.lightningkite.services.database.HasId
import com.lightningkite.services.database.jsonfile.JsonFileDatabase
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The files in `stored-data` were written by Lightning Server 5.0.3 and Service Abstractions 1.0.2.  Don't regenerate them. */
class StoredDataTest {
    private fun storedData(body: suspend context(TestRunner<Server>) () -> Unit) {
        JsonFileDatabase
        val copy = createTempDirectory(File("build").toPath(), "stored-data").toFile()
        File("src/test/resources/stored-data").copyRecursively(copy, overwrite = true)
        Server.test(settings = {
            Server.database set Database.Settings("json-files://$copy")
            secretBasis set SecretBasis("1234567890abcdef".repeat(8))
        }) {
            runBlocking { body(contextOf<TestRunner<Server>>()) }
        }
    }

    context(_: TestRunner<Server>)
    private suspend fun <T : HasId<ID>, ID : Comparable<ID>> only(info: ModelInfo<User, T, ID>): T =
        execute { info.table().find(Condition.Always).single() }

    @Test
    fun everyTableIsReadable() = storedData {
        val at = Instant.parse("2026-03-01T18:30:00.123Z")
        val org = only(Server.organizations.info)
        assertEquals("ball.example.com", org.domain)
        assertEquals(at, org.created)
        assertEquals(LocalDate(2026, 3, 1), only(Server.appReleases.info).releaseDate)
        assertEquals("Chrome", only(Server.fcmTokens.info).userAgent)
        assertEquals(OrgRole.Admin, only(Server.memberships.info).role)
        assertEquals(setOf("Music"), only(Server.surveys.info).topReasons)
        assertEquals("Side door", only(Server.redemptions.info).notes)
        val user = only(Server.users.info)
        assertEquals("admin@example.com".toEmailAddress(), user.email)
        assertEquals(UserRole.Admin, user.role)
        val event = only(Server.events.info)
        assertEquals(org._id, event.organizationId)
        assertEquals(LocalDateTime(2026, 5, 1, 19, 30), event.dateTime)
        assertEquals("Town Hall, 1 Main St, Logan, UT 84321", event.location.toString())
        assertTrue(event.image!!.location.endsWith("/files/ball.png"))
        val purchase = only(Server.purchases.info)
        assertEquals("buyer@example.com".toEmailAddress(), purchase.customerEmail)
        assertEquals(at, purchase.purchasedAt)
        assertTrue(purchase.emailSent)
    }

    @Test
    fun storedStripeKeysStillDecrypt() = storedData {
        assertEquals("sk_test_ball", only(Server.stripeConfig.info).let { execute { it.options() } }.apiKey)
    }

    @Test
    fun ticketsAlreadyEmailedStillScan() = storedData {
        val code = only(Server.purchases.info).qrCodeData!!
        val admin = UserAuth.testAuth(only(Server.users.info))
        val first = Server.redemptions.redeem.test(admin, RedeemTicketInput(code, 1))
        assertTrue(first.success, first.message)
        assertEquals(0, first.remainingQuantity)
    }

    @Test
    fun peopleStayLoggedIn() = storedData {
        val refreshToken = "refresh/User/541ec509-c436-4783-a28a-e98e5d84d089:x0RsIUhQKjrI2zQmN+pp0huWMw3eZ+aU"
        assertTrue(UserAuth.session.tokenSimple.test(null, refreshToken).isNotEmpty())
    }
}
