package com.lightningkite.lskiteuistarter.sdk

import com.lightningkite.lightningserver.db.*
import kotlinx.serialization.builtins.*
import kotlin.time.Duration.Companion.minutes

open class CachedApi(
	val uncached: Api,
	defaultRefreshPolicy: RefreshPolicy = RefreshPolicy.maxAge(5.minutes),
) {
	open val appReleases = ModelCache(uncached.appRelease, com.lightningkite.lskiteuistarter.AppRelease.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val users = ModelCache(uncached.user, com.lightningkite.lskiteuistarter.User.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val sessions = ModelCache(uncached.userAuth, com.lightningkite.lightningserver.sessions.Session.serializer(com.lightningkite.lskiteuistarter.User.serializer(), kotlin.uuid.Uuid.serializer()), defaultRefreshPolicy = defaultRefreshPolicy)
	open val totpSecrets = ModelCache(uncached.userAuth.totp, com.lightningkite.lightningserver.sessions.TotpSecret.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val passwordSecrets = ModelCache(uncached.userAuth.password, com.lightningkite.lightningserver.sessions.PasswordSecret.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val fcmTokens = ModelCache(uncached.fcmToken, com.lightningkite.lskiteuistarter.FcmToken.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val organizations = ModelCache(uncached.organization, com.lightningkite.lskiteuistarter.Organization.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val organizationMemberships = ModelCache(uncached.organizationMembership, com.lightningkite.lskiteuistarter.OrganizationMembership.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val stripeConfigs = ModelCache(uncached.stripeConfig, com.lightningkite.lskiteuistarter.StripeConfig.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val eventWithTickets = ModelCache(uncached.eventWithTickets, com.lightningkite.lskiteuistarter.EventWithTickets.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val purchases = ModelCache(uncached.purchase, com.lightningkite.lskiteuistarter.Purchase.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val ticketRedemptions = ModelCache(uncached.ticketRedemption, com.lightningkite.lskiteuistarter.TicketRedemption.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
	open val eventSurveyResponses = ModelCache(uncached.eventSurvey, com.lightningkite.lskiteuistarter.EventSurveyResponse.serializer(), defaultRefreshPolicy = defaultRefreshPolicy)
}
