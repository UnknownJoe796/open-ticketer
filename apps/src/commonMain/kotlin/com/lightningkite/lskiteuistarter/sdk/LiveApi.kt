package com.lightningkite.lskiteuistarter.sdk

import com.lightningkite.lightningserver.HttpMethod
import com.lightningkite.lightningserver.typed.Fetcher
import com.lightningkite.lightningserver.typed.RequestMetadata
import kotlinx.serialization.ContextualSerializer
import kotlinx.serialization.builtins.*
import kotlinx.serialization.ExperimentalSerializationApi

@OptIn(ExperimentalSerializationApi::class)
class LiveApi(val fetcher: Fetcher) : Api {
	override fun withMetadata(block: suspend RequestMetadata.() -> Unit): LiveApi =
		LiveApi(fetcher.withMetadata(block))

	override val appRelease = com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "app-releases", com.lightningkite.lskiteuistarter.AppRelease.serializer(), kotlin.uuid.Uuid.serializer())

	inner class LiveCheckoutBridgeEndpointApi : Api.CheckoutBridgeEndpointApi {
	}
	override val checkoutBridgeEndpoint = LiveCheckoutBridgeEndpointApi()

	inner class LiveEventSurveyApi : Api.EventSurveyApi, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.EventSurveyResponse, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "surveys", com.lightningkite.lskiteuistarter.EventSurveyResponse.serializer(), kotlin.uuid.Uuid.serializer()) {
		override suspend fun submitEventSurveyResponse(input: com.lightningkite.lskiteuistarter.data.SubmitSurveyInput) =
			fetcher("surveys/submit", HttpMethod.POST, com.lightningkite.lskiteuistarter.data.SubmitSurveyInput.serializer(), input, kotlin.Unit.serializer())
	}
	override val eventSurvey = LiveEventSurveyApi()

	override val eventWithTickets = com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "events", com.lightningkite.lskiteuistarter.EventWithTickets.serializer(), kotlin.String.serializer())

	inner class LiveFcmTokenApi : Api.FcmTokenApi, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.FcmToken, kotlin.String> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "fcmTokens", com.lightningkite.lskiteuistarter.FcmToken.serializer(), kotlin.String.serializer()) {
		override suspend fun registerToken(input: kotlin.String): com.lightningkite.services.database.EntryChange<com.lightningkite.lskiteuistarter.FcmToken> =
			fetcher("fcmTokens/register", HttpMethod.POST, kotlin.String.serializer(), input, com.lightningkite.services.database.EntryChange.serializer(com.lightningkite.lskiteuistarter.FcmToken.serializer()))
		override suspend fun testInAppNotifications(id: kotlin.String): kotlin.String =
			fetcher("fcmTokens/${fetcher.url(id, kotlin.String.serializer())}/test", HttpMethod.POST, kotlin.Unit.serializer(), kotlin.Unit, kotlin.String.serializer())
		override suspend fun clearToken(id: kotlin.String): kotlin.Boolean =
			fetcher("fcmTokens/${fetcher.url(id, kotlin.String.serializer())}/clear", HttpMethod.POST, kotlin.Unit.serializer(), kotlin.Unit, kotlin.Boolean.serializer())
	}
	override val fcmToken = LiveFcmTokenApi()

	override val globalUpload = com.lightningkite.lightningserver.files.LiveClientFileUploadEndpoints(fetcher, "upload-early", )

	inner class LiveMetaApi : Api.MetaApi {
		override suspend fun getServerHealth(): com.lightningkite.lightningserver.typed.ServerHealth =
			fetcher("meta/health", HttpMethod.GET, kotlin.Unit.serializer(), kotlin.Unit, com.lightningkite.lightningserver.typed.ServerHealth.serializer())
		override suspend fun bulkRequest(input: Map<String, com.lightningkite.lightningserver.typed.BulkRequest>): Map<String, com.lightningkite.lightningserver.typed.BulkResponse> =
			fetcher("meta/bulk", HttpMethod.POST, MapSerializer(String.serializer(), com.lightningkite.lightningserver.typed.BulkRequest.serializer()), input, MapSerializer(String.serializer(), com.lightningkite.lightningserver.typed.BulkResponse.serializer()))
	}
	override val meta = LiveMetaApi()

	override val organization = com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "organizations", com.lightningkite.lskiteuistarter.Organization.serializer(), kotlin.uuid.Uuid.serializer())

	inner class LiveOrganizationMembershipApi : Api.OrganizationMembershipApi, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.OrganizationMembership, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "memberships", com.lightningkite.lskiteuistarter.OrganizationMembership.serializer(), kotlin.uuid.Uuid.serializer()) {
		override suspend fun addMemberToOrganization(input: com.lightningkite.lskiteuistarter.data.AddMemberInput): com.lightningkite.lskiteuistarter.OrganizationMembership =
			fetcher("memberships/add-member", HttpMethod.POST, com.lightningkite.lskiteuistarter.data.AddMemberInput.serializer(), input, com.lightningkite.lskiteuistarter.OrganizationMembership.serializer())
	}
	override val organizationMembership = LiveOrganizationMembershipApi()

	inner class LivePurchaseApi : Api.PurchaseApi, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.Purchase, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "purchases", com.lightningkite.lskiteuistarter.Purchase.serializer(), kotlin.uuid.Uuid.serializer()) {
		override suspend fun resendAllTickets(): kotlin.Int =
			fetcher("purchases/resend-tickets", HttpMethod.POST, kotlin.Unit.serializer(), kotlin.Unit, kotlin.Int.serializer())
		override suspend fun resendTickets(id: kotlin.uuid.Uuid) =
			fetcher("purchases/${fetcher.url(id, kotlin.uuid.Uuid.serializer())}/resend-ticket", HttpMethod.POST, kotlin.Unit.serializer(), kotlin.Unit, kotlin.Unit.serializer())
	}
	override val purchase = LivePurchaseApi()

	inner class LiveStripeConfigApi : Api.StripeConfigApi, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.StripeConfig, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "stripe-config", com.lightningkite.lskiteuistarter.StripeConfig.serializer(), kotlin.uuid.Uuid.serializer()) {
		override suspend fun getStripeConfigWithoutAPIKey(input: kotlin.uuid.Uuid): com.lightningkite.lskiteuistarter.data.StripeConfigPublic =
			fetcher("stripe-config/public", HttpMethod.GET, kotlin.uuid.Uuid.serializer(), input, com.lightningkite.lskiteuistarter.data.StripeConfigPublic.serializer())
		override suspend fun setStripeAPIKey(input: com.lightningkite.lskiteuistarter.data.SetStripeKeyInput): com.lightningkite.lskiteuistarter.data.StripeConfigPublic =
			fetcher("stripe-config/set-key", HttpMethod.POST, com.lightningkite.lskiteuistarter.data.SetStripeKeyInput.serializer(), input, com.lightningkite.lskiteuistarter.data.StripeConfigPublic.serializer())
	}
	override val stripeConfig = LiveStripeConfigApi()

	inner class LiveStripeSyncTaskApi : Api.StripeSyncTaskApi {
	}
	override val stripeSyncTask = LiveStripeSyncTaskApi()

	inner class LiveStripeWebhookEndpointApi : Api.StripeWebhookEndpointApi {
	}
	override val stripeWebhookEndpoint = LiveStripeWebhookEndpointApi()

	inner class LiveTicketRedemptionApi : Api.TicketRedemptionApi, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.TicketRedemption, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "redemptions", com.lightningkite.lskiteuistarter.TicketRedemption.serializer(), kotlin.uuid.Uuid.serializer()) {
		override suspend fun redeemTicket(input: com.lightningkite.lskiteuistarter.data.RedeemTicketInput): com.lightningkite.lskiteuistarter.data.RedeemTicketResult =
			fetcher("redemptions/redeem", HttpMethod.POST, com.lightningkite.lskiteuistarter.data.RedeemTicketInput.serializer(), input, com.lightningkite.lskiteuistarter.data.RedeemTicketResult.serializer())
	}
	override val ticketRedemption = LiveTicketRedemptionApi()

	inner class LiveTicketScannerEndpointApi : Api.TicketScannerEndpointApi {
		override suspend fun verifyQRCode(input: com.lightningkite.lskiteuistarter.data.VerifyQRInput): com.lightningkite.lskiteuistarter.data.VerifyQRResult =
			fetcher("scanner/verify", HttpMethod.POST, com.lightningkite.lskiteuistarter.data.VerifyQRInput.serializer(), input, com.lightningkite.lskiteuistarter.data.VerifyQRResult.serializer())
	}
	override val ticketScannerEndpoint = LiveTicketScannerEndpointApi()

	override val user = com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "users", com.lightningkite.lskiteuistarter.User.serializer(), kotlin.uuid.Uuid.serializer())

	inner class LiveUserAuthApi : Api.UserAuthApi, com.lightningkite.lightningserver.sessions.proofs.AuthClientEndpoints<com.lightningkite.lskiteuistarter.User, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.sessions.proofs.LiveAuthClientEndpoints(fetcher, "auth/session", com.lightningkite.lskiteuistarter.User.serializer(), kotlin.uuid.Uuid.serializer()), com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lightningserver.sessions.Session<com.lightningkite.lskiteuistarter.User, kotlin.uuid.Uuid>, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "auth/session/sessions", com.lightningkite.lightningserver.sessions.Session.serializer(com.lightningkite.lskiteuistarter.User.serializer(), kotlin.uuid.Uuid.serializer()), kotlin.uuid.Uuid.serializer()) {

		override val backupCode = com.lightningkite.lightningserver.sessions.proofs.LiveProofClientEndpoints.BackupCode(fetcher, "auth/proof/backup-codes", )

		inner class LiveEmailApi : Api.UserAuthApi.EmailApi, com.lightningkite.lightningserver.sessions.proofs.ProofClientEndpoints.Email by com.lightningkite.lightningserver.sessions.proofs.LiveProofClientEndpoints.Email(fetcher, "auth/proof/email", ) {
			override suspend fun verifyNewEmail(input: com.lightningkite.services.data.EmailAddress): kotlin.String =
				fetcher("auth/proof/email/verify-new-email", HttpMethod.POST, com.lightningkite.services.data.EmailAddress.serializer(), input, kotlin.String.serializer())
		}
		override val email = LiveEmailApi()

		inner class LivePasswordProof : Api.UserAuthApi.PasswordProof, com.lightningkite.lightningserver.sessions.proofs.ProofClientEndpoints.Password by com.lightningkite.lightningserver.sessions.proofs.LiveProofClientEndpoints.Password(fetcher, "auth/proof/password", ), com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lightningserver.sessions.PasswordSecret, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "auth/proof/password/secrets", com.lightningkite.lightningserver.sessions.PasswordSecret.serializer(), kotlin.uuid.Uuid.serializer()) {
		}
		override val password = LivePasswordProof()

		inner class LiveTimeBasedOTPProof : Api.UserAuthApi.TimeBasedOTPProof, com.lightningkite.lightningserver.sessions.proofs.ProofClientEndpoints.TimeBasedOTP by com.lightningkite.lightningserver.sessions.proofs.LiveProofClientEndpoints.TimeBasedOTP(fetcher, "auth/proof/totp", ), com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lightningserver.sessions.TotpSecret, kotlin.uuid.Uuid> by com.lightningkite.lightningserver.typed.LiveClientModelRestEndpoints(fetcher, "auth/proof/totp/secrets", com.lightningkite.lightningserver.sessions.TotpSecret.serializer(), kotlin.uuid.Uuid.serializer()) {
		}
		override val totp = LiveTimeBasedOTPProof()
	}
	override val userAuth = LiveUserAuthApi()
}
