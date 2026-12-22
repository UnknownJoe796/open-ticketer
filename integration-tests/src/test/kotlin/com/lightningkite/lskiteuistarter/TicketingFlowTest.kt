package com.lightningkite.lskiteuistarter

import com.lightningkite.kiteui.testing.UiTestScope
import com.lightningkite.lightningserver.auth.GrantedScope
import com.lightningkite.lightningserver.runtime.ServerRuntime
import com.lightningkite.lightningserver.runtime.test.execute
import com.lightningkite.lskiteuistarter.sdk.sessionToken
import com.lightningkite.lskiteuistarter.utils.generateQRData
import com.lightningkite.services.data.toEmailAddress
import com.lightningkite.services.database.Condition
import com.lightningkite.services.database.deleteOneById
import com.lightningkite.services.database.insertOne
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

class TicketingFlowTest {
    private val org = Organization(name = "Ball Committee")
    private val event = EventWithTickets(_id = "prod_ball", organizationId = org._id, name = "Spring Ball", ticketLimit = 10)
    private val purchase = Purchase(
        eventId = event._id,
        stripeCheckoutSessionId = "cs_1",
        organizationId = org._id,
        quantity = 3,
        customerEmail = "betty@example.com".toEmailAddress(),
        customerName = "Betty Buyer",
        amountTotal = 7550,
        currency = "usd",
        purchasedAt = Clock.System.now(),
    )

    context(_: ServerRuntime)
    private suspend fun seedOrganization(member: User, role: OrgRole) {
        Server.organizations.info.table().insertOne(org)
        Server.memberships.info.table().insertOne(OrganizationMembership(userId = member._id, organizationId = org._id, role = role))
        Server.events.info.table().insertOne(event)
        Server.purchases.info.table().insertOne(purchase)
    }

    private suspend fun UiTestScope.press(label: String) {
        waitFor(description = "'$label' button") { findClickable(label).isNotEmpty() }
        click(findClickable(label).last().path)
    }

    // A field takes its initial value from its signal slightly after it appears, which undoes earlier typing.
    private suspend fun UiTestScope.type(path: String, value: String) = waitFor(description = "'$value' typed") {
        setValue(path, value)
        delay(100)
        "= \"$value\"" in snapshot(path)
    }

    @Test
    fun createsAnOrganizationAndAnEvent() = integrationTest(
        initialPage = CreateOrganizationPage(),
        setup = { loginAs(createUser("Olivia Organizer")) },
    ) { server ->
        waitForText("Organization Name")
        type(findAll("TextInput").single().path, "Ball Committee")
        press("Create Organization")
        waitForText("Olivia Organizer")

        press("Manage Events")
        waitForText("No events yet")
        press("Create Event")
        waitForText("Stripe Product ID")
        val (product, name, limit) = findAll("TextInput").map { it.path }
        type(product, "prod_ball")
        type(name, "Spring Ball")
        type(limit, "250")
        press("Create Event")
        waitForText("Ticket limit: 250")

        val saved = server.execute { Server.events.info.table().find(Condition.Always).toList() }.single()
        assertEquals("Spring Ball" to 250, saved.name to saved.ticketLimit)
    }

    @Test
    fun savingAnEventLeavesAFormOpenedFromItsAddress() = integrationTest(
        initialPage = CreateEventPage(org._id),
        setup = {
            val admin = createUser("Olivia Organizer")
            seedOrganization(admin, OrgRole.Admin)
            loginAs(admin)
        },
    ) {
        waitForText("Stripe Product ID")
        val (product, name, _) = findAll("TextInput").map { it.path }
        type(product, "prod_gala")
        type(name, "Winter Gala")
        press("Create Event")
        waitForText("Ticket limit: Unlimited")
    }

    @Test
    fun scansATicketAndChecksItIn() {
        lateinit var qr: String
        integrationTest(
            initialPage = ScannerPage(org._id),
            setup = {
                val scanner = createUser("Sam Scanner")
                seedOrganization(scanner, OrgRole.Scanner)
                qr = generateQRData(purchase)
                loginAs(scanner)
            },
        ) { server ->
            press("Enter manually")
            waitForText("Paste the QR code data below.")
            type(findAll("TextArea").first().path, qr)
            press("Verify Ticket")
            waitForText("Valid Ticket")
            waitForText("Betty Buyer")

            press("Check In (1)")
            waitForText("Check in 1 ticket?")
            press("Confirm Check-In")
            waitForText("Check-In Complete!")

            press("View Purchase")
            waitForText("1x checked in")
            waitForText("by Sam Scanner")

            val redemption = server.execute { Server.redemptions.info.table().find(Condition.Always).toList() }.single()
            assertEquals(purchase._id to 1, redemption.purchaseId to redemption.quantityRedeemed)
        }
    }

    @Test
    fun refusesATicketThatIsNotReal() = integrationTest(
        initialPage = ScannerPage(org._id),
        setup = {
            val scanner = createUser("Sam Scanner")
            seedOrganization(scanner, OrgRole.Scanner)
            loginAs(scanner)
        },
    ) {
        press("Enter manually")
        waitForText("Paste the QR code data below.")
        type(findAll("TextArea").first().path, "not a ticket")
        press("Verify Ticket")
        waitForText("Invalid Ticket")
    }

    @Test
    fun aTicketUsedAtAnotherDoorIsRefused() {
        lateinit var scanner: User
        lateinit var qr: String
        integrationTest(
            initialPage = ScannerPage(org._id),
            setup = {
                scanner = createUser("Sam Scanner")
                seedOrganization(scanner, OrgRole.Scanner)
                qr = generateQRData(purchase)
                loginAs(scanner)
            },
        ) { server ->
            press("Enter manually")
            waitForText("Paste the QR code data below.")
            type(findAll("TextArea").first().path, qr)
            press("Verify Ticket")
            press("Check In (1)")
            waitForText("Confirm Check-In")

            val otherDoor = TicketRedemption(eventId = event._id, purchaseId = purchase._id, quantityRedeemed = 3, scannedByUserId = scanner._id, scannedByName = "Other Door")
            server.execute { Server.redemptions.info.table().insertOne(otherDoor) }
            press("Confirm Check-In")
            delay(1000)
            assertEquals(emptyList(), findAll("Check-In Complete!"))
            assertEquals(listOf(otherDoor), server.execute { Server.redemptions.info.table().find(Condition.Always).toList() })

            // The same button works once the ticket is free again.
            server.execute { Server.redemptions.info.table().deleteOneById(otherDoor._id) }
            press("Confirm Check-In")
            waitForText("Check-In Complete!")
        }
    }

    @Test
    fun everyPageOpensFromItsAddress() {
        val pages = listOf(
            LandingPage(), LoginPage(), HomePage(), OrganizationsPage(), CreateOrganizationPage(), OrganizationDetailsPage(org._id),
            AddMemberPage(org._id), StripeConfigPage(org._id), EventsListPage(org._id), CreateEventPage(org._id),
            ScannerPage(org._id), CheckInPage(org._id, "aGFsZg.c2lnbmF0dXJl_-"), PurchaseDetailsPage(purchase._id),
        )
        for (page in pages) {
            val address = AutoRoutes.render(page)!!.urlLikePath
            assertEquals(page::class, AutoRoutes.parse(address)?.let { it::class }, address.render())
        }
    }

    @Test
    fun someoneWhoseAccountWasDeletedIsAskedToSignIn() = integrationTest(
        initialPage = LandingPage(),
        setup = {
            val gone = createUser("Gone Already")
            sessionToken set UserAuth.session.newSession(subjectId = gone._id, scopes = setOf(GrantedScope.root)).second.string
            Server.users.info.table().deleteOneById(gone._id)
        },
    ) {
        waitForText("Sign in to get started")
    }

    @Test
    fun someoneWithADamagedSessionIsAskedToSignIn() = integrationTest(
        initialPage = LandingPage(),
        setup = { sessionToken set "damaged" },
    ) {
        waitForText("Sign in to get started")
    }
}
