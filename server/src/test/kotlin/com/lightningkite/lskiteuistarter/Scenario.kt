package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.auth.Authentication
import com.lightningkite.lightningserver.EngineApi
import com.lightningkite.lightningserver.HttpStatusException
import com.lightningkite.lightningserver.auth.testAuth
import com.lightningkite.lightningserver.http.*
import com.lightningkite.lightningserver.runtime.executeWithMetrics
import com.lightningkite.lightningserver.runtime.test.TestRunner
import com.lightningkite.lightningserver.runtime.test.execute
import com.lightningkite.lightningserver.runtime.test.test
import com.lightningkite.lightningserver.settings.set
import com.lightningkite.lightningserver.typed.ModelInfo
import com.lightningkite.lightningserver.typed.test
import com.lightningkite.lskiteuistarter.data.SetStripeKeyInput
import com.lightningkite.lskiteuistarter.tasks.StripeSyncTask
import com.lightningkite.lskiteuistarter.utils.generateQRData
import com.lightningkite.services.SettingContext
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.data.toEmailAddress
import com.lightningkite.services.database.Condition
import com.lightningkite.services.database.Database
import com.lightningkite.services.database.HasId
import com.lightningkite.services.database.insertOne
import com.lightningkite.services.database.jsonfile.JsonFileDatabase
import com.lightningkite.services.email.Email
import com.lightningkite.services.email.EmailService
import com.lightningkite.services.email.TestEmailService
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.time.Clock
import kotlin.uuid.Uuid

const val webhookSecret = "whsec_test"
const val apiKey = "sk_test_ball"

/** An organization selling tickets to one event, plus the people who might touch it. */
class Scenario(private val runner: TestRunner<Server>, val stripe: FakeStripe) {
    val org = Organization(name = "Ball Committee", domain = "ball.example.com")
    val otherOrg = Organization(name = "Someone Else")
    val event = EventWithTickets(_id = "prod_ball", organizationId = org._id, name = "Spring Ball", ticketLimit = 10)

    val systemAdmin = User(email = "root@example.com".toEmailAddress(), name = "Sys Admin", role = UserRole.Admin)
    val orgAdmin = User(email = "admin@example.com".toEmailAddress(), name = "Org Admin")
    val scanner = User(email = "scanner@example.com".toEmailAddress(), name = "Sam Scanner")
    val otherScanner = User(email = "other@example.com".toEmailAddress(), name = "Other Scanner")
    val stranger = User(email = "stranger@example.com".toEmailAddress(), name = "Stranger")

    suspend fun setUp() {
        listOf(org, otherOrg).forEach { save(Server.organizations.info, it) }
        listOf(systemAdmin, orgAdmin, scanner, otherScanner, stranger).forEach { save(Server.users.info, it) }
        save(Server.memberships.info, OrganizationMembership(userId = orgAdmin._id, organizationId = org._id, role = OrgRole.Admin))
        save(Server.memberships.info, OrganizationMembership(userId = scanner._id, organizationId = org._id))
        save(Server.memberships.info, OrganizationMembership(userId = otherScanner._id, organizationId = otherOrg._id))
        save(Server.events.info, event)
        context(runner) {
            Server.stripeConfig.setKey.test(auth(orgAdmin), SetStripeKeyInput(org._id, apiKey, webhookSecret))
        }
    }

    fun auth(user: User): Authentication<User> = with(runner) { UserAuth.testAuth(user) }

    suspend fun <T : HasId<ID>, ID : Comparable<ID>> save(info: ModelInfo<User, T, ID>, item: T): T {
        runner.execute { info.table().insertOne(item) }
        return item
    }

    suspend fun <T : HasId<ID>, ID : Comparable<ID>> all(info: ModelInfo<User, T, ID>): List<T> =
        runner.execute { info.table().find(Condition.Always).toList() }

    suspend fun purchase(quantity: Int, session: String = "cs_1"): Purchase = save(
        Server.purchases.info, Purchase(
            eventId = event._id,
            stripeCheckoutSessionId = session,
            organizationId = org._id,
            quantity = quantity,
            customerEmail = "buyer@example.com".toEmailAddress(),
            customerName = "Betty Buyer",
            amountTotal = 2500L * quantity,
            currency = "usd",
            purchasedAt = Clock.System.now(),
        )
    )

    suspend fun qr(purchase: Purchase): String = qr(purchase._id)
    suspend fun qr(purchaseId: Uuid): String = runner.execute { generateQRData(purchaseId) }

    val emails: List<Email> get() = with(runner) { (Server.email() as TestEmailService).sentEmails }

    suspend fun buy(vararg query: Pair<String, String>): HttpResponse =
        context(runner) { Server.checkoutBridge.buy.test(queryParameters = QueryParameters(query.toList())) }

    suspend fun webhook(body: String, signature: String? = FakeStripe.sign(body, webhookSecret)): HttpResponse = context(runner) {
        Server.stripeWebhook.webhook.test(
            headers = if (signature == null) HttpHeaders.EMPTY else HttpHeaders("Stripe-Signature" to signature),
            body = TypedData.text(body, MediaType.Application.Json),
        )
    }

    /** Stripe finishes [session] and tells the server. */
    suspend fun complete(session: FakeStripe.CheckoutSession): HttpResponse {
        stripe.sessions += session
        return webhook(FakeStripe.event(session))
    }

    @OptIn(EngineApi::class)
    suspend fun syncStripe() = with(runner) { StripeSyncTask.syncTask.executeWithMetrics() }
}

private object FailingEmail : EmailService {
    override val name = "failing"
    override lateinit var context: SettingContext
    override suspend fun send(email: Email): Unit = throw IllegalStateException("The mail server is down")

    init {
        EmailService.Settings.register("failing") { _, _, context -> also { it.context = context } }
    }
}

fun scenario(emailUrl: String = "test", body: suspend context(TestRunner<Server>) Scenario.() -> Unit) {
    JsonFileDatabase
    FailingEmail
    Server.test(settings = {
        Server.database set Database.Settings("ram")
        Server.email set EmailService.Settings(emailUrl)
    }) {
        val scenario = Scenario(contextOf<TestRunner<Server>>(), FakeStripe())
        runBlocking {
            scenario.setUp()
            body(contextOf<TestRunner<Server>>(), scenario)
        }
    }
}

val HttpResponse.location: String? get() = headers[HttpHeader.Location]?.root

/** Passes only if the server itself says no, not if something else goes wrong. */
suspend fun assertRefused(action: suspend () -> Unit) {
    val problem = runCatching { action() }.exceptionOrNull()
    if (problem !is HttpStatusException) throw AssertionError("Expected a refusal but got $problem", problem)
}

/** For changes that may be refused or silently left out; check the data afterwards. */
suspend fun refusedOrIgnored(action: suspend () -> Unit) {
    try { action() } catch (_: HttpStatusException) {}
}
