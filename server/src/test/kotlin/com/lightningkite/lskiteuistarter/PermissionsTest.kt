package com.lightningkite.lskiteuistarter

import com.lightningkite.lightningserver.HttpStatusException
import com.lightningkite.lightningserver.http.HttpStatus
import com.lightningkite.lightningserver.runtime.test.execute
import com.lightningkite.lightningserver.typed.test
import com.lightningkite.lskiteuistarter.data.AddMemberInput
import com.lightningkite.lskiteuistarter.data.SubmitSurveyInput
import com.lightningkite.lskiteuistarter.data.SetStripeKeyInput
import com.lightningkite.services.data.toEmailAddress
import com.lightningkite.services.database.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PermissionsTest {
    @Test
    fun peopleSeeTheOrganizationsTheyBelongTo() = scenario {
        suspend fun seenBy(user: User) = Server.organizations.rest.query.test(auth(user), Query()).map { it._id }.toSet()
        assertEquals(setOf(org._id), seenBy(orgAdmin))
        assertEquals(setOf(org._id), seenBy(scanner))
        assertEquals(setOf(otherOrg._id), seenBy(otherScanner))
        assertEquals(emptySet(), seenBy(stranger))
        assertEquals(setOf(org._id, otherOrg._id), seenBy(systemAdmin))
    }

    @Test
    fun onlySystemAdminsRenameOrganizations() = scenario {
        val rename = modification<Organization> { it.name assign "Renamed" }
        refusedOrIgnored { Server.organizations.rest.modify.test(org._id, auth(orgAdmin), rename) }
        assertFalse(all(Server.organizations.info).any { it.name == "Renamed" })
        Server.organizations.rest.modify.test(org._id, auth(systemAdmin), rename)
        assertTrue(all(Server.organizations.info).any { it.name == "Renamed" })
    }

    @Test
    fun orgAdminsManageTheirOwnEvents() = scenario {
        suspend fun seenBy(user: User) = Server.events.rest.query.test(auth(user), Query()).map { it._id }
        assertEquals(listOf(event._id), seenBy(orgAdmin))
        assertEquals(listOf(event._id), seenBy(systemAdmin))
        assertEquals(emptyList(), seenBy(scanner))
        assertEquals(emptyList(), seenBy(stranger))

        Server.events.rest.insert.test(auth(orgAdmin), event.copy(_id = "prod_second"))
        assertRefused { Server.events.rest.insert.test(auth(orgAdmin), event.copy(_id = "prod_x", organizationId = otherOrg._id)) }
        assertRefused { Server.events.rest.insert.test(auth(scanner), event.copy(_id = "prod_x")) }
        assertEquals(setOf(event._id, "prod_second"), all(Server.events.info).map { it._id }.toSet())

        val limit = modification<EventWithTickets> { it.ticketLimit assign 99 }
        refusedOrIgnored { Server.events.rest.modify.test(event._id, auth(scanner), limit) }
        assertEquals(10, all(Server.events.info).first { it._id == event._id }.ticketLimit)
        Server.events.rest.modify.test(event._id, auth(orgAdmin), limit)
        assertEquals(99, all(Server.events.info).first { it._id == event._id }.ticketLimit)
    }

    @Test
    fun eventsStayWithTheirOrganization() = scenario {
        val move = Modification<EventWithTickets> { it.organizationId assign otherOrg._id }
        refusedOrIgnored { Server.events.rest.modify.test(event._id, auth(orgAdmin), move) }
        assertEquals(org._id, all(Server.events.info).single().organizationId)
        Server.events.rest.modify.test(event._id, auth(systemAdmin), move)
        assertEquals(otherOrg._id, all(Server.events.info).single().organizationId)
    }

    @Test
    fun orgAdminsSetTheStripeKey() = scenario {
        val input = SetStripeKeyInput(org._id, "sk_test_new", "whsec_new")
        assertRefused { Server.stripeConfig.setKey.test(auth(scanner), input) }
        assertRefused { Server.stripeConfig.setKey.test(auth(otherScanner), input) }
        assertEquals(webhookSecret, all(Server.stripeConfig.info).single().webhookSecret)

        Server.stripeConfig.setKey.test(auth(orgAdmin), input)
        val stored = all(Server.stripeConfig.info).single()
        assertEquals("whsec_new", stored.webhookSecret)
        assertFalse("sk_test_new" in stored.encryptedApiKey)
    }

    @Test
    fun storedStripeKeysAreNotHandedOut() = scenario {
        assertEquals(emptyList(), Server.stripeConfig.rest.query.test(auth(orgAdmin), Query()))
        val seen = Server.stripeConfig.rest.query.test(auth(systemAdmin), Query()).single()
        assertEquals("", seen.encryptedApiKey)
        assertEquals("", seen.webhookSecret)
    }

    @Test
    fun peopleSeeTheirMembershipsAndAdminsTheirOrganizations() = scenario {
        suspend fun seenBy(user: User) = Server.memberships.rest.query.test(auth(user), Query()).map { it.userId }.toSet()
        assertEquals(setOf(orgAdmin._id, scanner._id), seenBy(orgAdmin))
        assertEquals(setOf(scanner._id), seenBy(scanner))
        assertEquals(emptySet(), seenBy(stranger))
        assertEquals(setOf(orgAdmin._id, scanner._id, otherScanner._id), seenBy(systemAdmin))
    }

    @Test
    fun membersSeeWhetherStripeIsConnected() = scenario {
        val seen = Server.stripeConfig.getPublicConfig.test(auth(scanner), org._id)
        assertEquals(org._id, seen.organizationId)
        for (value in listOf(webhookSecret, apiKey)) assertFalse(value in seen.toString())
        assertRefused { Server.stripeConfig.getPublicConfig.test(auth(stranger), org._id) }
    }

    @Test
    fun orgAdminsAddMembers() = scenario {
        val input = AddMemberInput(org._id, "stranger@example.com", OrgRole.Scanner)
        assertRefused { Server.memberships.addMember.test(auth(scanner), input) }
        assertRefused { Server.memberships.addMember.test(auth(stranger), input) }

        val added = Server.memberships.addMember.test(auth(orgAdmin), input)
        assertEquals(stranger._id, added.userId)
        assertEquals(OrgRole.Scanner, added.role)

        assertRefused { Server.memberships.addMember.test(auth(orgAdmin), input) }
        assertRefused { Server.memberships.addMember.test(auth(orgAdmin), input.copy(userEmail = "nobody@example.com")) }
        assertEquals(1, all(Server.memberships.info).count { it.userId == stranger._id })
    }

    @Test
    fun membersSeeTheirOrganizationsPurchases() = scenario {
        val purchase = purchase(quantity = 1)
        for (user in listOf(scanner, orgAdmin, systemAdmin))
            assertEquals(listOf(purchase._id), Server.purchases.rest.query.test(auth(user), Query()).map { it._id })
        for (user in listOf(stranger, otherScanner)) {
            assertEquals(emptyList(), Server.purchases.rest.query.test(auth(user), Query()))
            assertRefused { Server.purchases.rest.detail.test(purchase._id, auth(user), Unit) }
        }
    }

    @Test
    fun purchasesComeOnlyFromStripe() = scenario {
        val purchase = purchase(quantity = 1)
        for (user in listOf(stranger, scanner, orgAdmin)) {
            assertRefused { Server.purchases.rest.insert.test(auth(user), purchase.copy(_id = kotlin.uuid.Uuid.random(), stripeCheckoutSessionId = "cs_fake")) }
            refusedOrIgnored { Server.purchases.rest.modify.test(purchase._id, auth(user), modification { it.quantity assign 100 }) }
            refusedOrIgnored { Server.purchases.rest.deleteItem.test(purchase._id, auth(user), Unit) }
        }
        assertEquals(1, all(Server.purchases.info).single().quantity)
    }

    @Test
    fun peopleManageThemselvesButNotTheirRoleOrEmail() = scenario {
        assertEquals(listOf(stranger._id), Server.users.rest.query.test(auth(stranger), Query()).map { it._id })
        Server.users.rest.modify.test(stranger._id, auth(stranger), modification { it.name assign "Not So Strange" })
        refusedOrIgnored { Server.users.rest.modify.test(stranger._id, auth(stranger), modification { it.role assign UserRole.Admin }) }
        refusedOrIgnored { Server.users.rest.modify.test(stranger._id, auth(stranger), Modification { it.email assign "new@example.com".toEmailAddress() }) }
        refusedOrIgnored { Server.users.rest.modify.test(scanner._id, auth(stranger), modification { it.name assign "Hacked" }) }
        Server.users.rest.modify.test(scanner._id, auth(systemAdmin), Modification { it.email assign "sam@example.com".toEmailAddress() })

        val users = all(Server.users.info).associateBy { it._id }
        assertEquals("Not So Strange", users.getValue(stranger._id).name)
        assertEquals(UserRole.User, users.getValue(stranger._id).role)
        assertEquals("stranger@example.com".toEmailAddress(), users.getValue(stranger._id).email)
        assertEquals("Sam Scanner", users.getValue(scanner._id).name)
        assertEquals("sam@example.com".toEmailAddress(), users.getValue(scanner._id).email)
    }

    @Test
    fun aDeviceBelongsToWhoeverRegisteredIt() = scenario {
        suspend fun owner() = all(Server.fcmTokens.info).single().user
        Server.fcmTokens.registerEndpoint.test(auth(stranger), "token")
        refusedOrIgnored { Server.fcmTokens.rest.modify.test("token", auth(stranger), Modification { it.user assign scanner._id }) }
        assertEquals(stranger._id, owner())
        Server.fcmTokens.registerEndpoint.test(auth(scanner), "token") // someone else signs in on the same phone
        assertEquals(scanner._id, owner())
    }

    @Test
    fun peopleUploadFilesAfterSigningIn() = scenario {
        assertRefused { Server.uploadEarly.endpoint.test(null, Unit) }
        assertTrue(Server.uploadEarly.endpoint.test(auth(orgAdmin), Unit).uploadUrl.isNotBlank())
    }

    @Test
    fun guestsAnswerTheSurveyAndAdminsReadIt() = scenario {
        Server.surveys.submit.test(
            null, SubmitSurveyInput(
                eventId = event._id,
                metExpectations = true,
                topReasons = setOf("Music", "Friends"),
                likedMost = "The band",
                wouldImprove = "More punch",
                likelyToReturn = true,
            )
        )
        val answer = SubmitSurveyInput(event._id, true, setOf("Music"), "The band", "", true)
        assertRefused { Server.surveys.submit.test(null, answer.copy(wouldImprove = "x".repeat(10_001))) }
        assertRefused { Server.surveys.submit.test(null, answer.copy(topReasons = List(51) { "$it" }.toSet())) }
        assertEquals(emptyList(), Server.surveys.rest.query.test(auth(orgAdmin), Query()))
        assertEquals("The band", Server.surveys.rest.query.test(auth(systemAdmin), Query()).single().likedMost)
    }

    @Test
    fun whoeverCreatesAnOrganizationRunsIt() = scenario {
        val created = Organization(name = "Strange Events")
        Server.organizations.rest.insert.test(auth(stranger), created)

        val membership = all(Server.memberships.info).single { it.organizationId == created._id }
        assertEquals(stranger._id to OrgRole.Admin, membership.userId to membership.role)
        assertEquals(listOf(created), Server.organizations.rest.query.test(auth(stranger), Query()))
        Server.events.rest.insert.test(auth(stranger), EventWithTickets("prod_strange", created._id, "Strange Night"))
    }

    @Test
    fun refusalsSayWhy() = scenario {
        suspend fun refusal(action: suspend () -> Unit) =
            assertIs<HttpStatusException>(runCatching { action() }.exceptionOrNull()).let { it.status to it.message }

        val add = AddMemberInput(org._id, "stranger@example.com", OrgRole.Scanner)
        assertEquals(
            HttpStatus.Forbidden to "Only organization admins can add members",
            refusal { Server.memberships.addMember.test(auth(scanner), add) },
        )
        assertEquals(
            HttpStatus.NotFound to "Nobody has signed in as nobody@example.com yet. Ask them to sign in once, then add them.",
            refusal { Server.memberships.addMember.test(auth(orgAdmin), add.copy(userEmail = "nobody@example.com")) },
        )
        assertEquals(
            HttpStatus.BadRequest to "scanner@example.com is already a member of this organization",
            refusal { Server.memberships.addMember.test(auth(orgAdmin), add.copy(userEmail = "scanner@example.com")) },
        )
        assertEquals(
            HttpStatus.BadRequest to "'not an email' is not an email address",
            refusal { Server.memberships.addMember.test(auth(orgAdmin), add.copy(userEmail = "not an email")) },
        )
        assertEquals(
            HttpStatus.Forbidden to "Only organization admins can configure Stripe",
            refusal { Server.stripeConfig.setKey.test(auth(scanner), SetStripeKeyInput(org._id, "sk", "whsec")) },
        )
    }

    @Test
    fun newPeopleAreKnownByTheirEmailUntilTheySetAName() = scenario {
        val new = execute { UserAuth.fetchByProperty("email", "new@example.com") }
        assertEquals("new@example.com", new?.name)
        assertEquals("Stranger", execute { UserAuth.fetchByProperty("email", "stranger@example.com") }?.name)
    }
}
