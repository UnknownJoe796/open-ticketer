package com.lightningkite.lskiteuistarter.sdk

import com.lightningkite.lightningserver.typed.RequestMetadata

interface Api {
	fun withMetadata(block: suspend RequestMetadata.() -> Unit): Api
	@Deprecated("Use withMetadata, which can also keep or remove existing metadata", ReplaceWith("withMetadata { clear(); for ((name, value) in calculator()) append(name, value) }"))
	fun withHeaderCalculator(calculator: suspend () -> List<Pair<String, String>>): Api =
		withMetadata { clear(); for ((name, value) in calculator()) append(name, value) }

	val appRelease: com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.AppRelease, kotlin.uuid.Uuid>

	interface CheckoutBridgeEndpointApi {
	}
	val checkoutBridgeEndpoint: CheckoutBridgeEndpointApi

	interface EventSurveyApi : com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.EventSurveyResponse, kotlin.uuid.Uuid> {
		/**
		 * Submit event survey response
		 * 
		 * 
		 * **Auth Requirements:** No Requirements
		 * */
		suspend fun submitEventSurveyResponse(input: com.lightningkite.lskiteuistarter.data.SubmitSurveyInput)
	}
	val eventSurvey: EventSurveyApi

	val eventWithTickets: com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.EventWithTickets, kotlin.String>

	interface FcmTokenApi : com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.FcmToken, kotlin.String> {
		/**
		 * Register Token
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun registerToken(input: kotlin.String): com.lightningkite.services.database.EntryChange<com.lightningkite.lskiteuistarter.FcmToken>
		/**
		 * Test In-App Notifications
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun testInAppNotifications(id: kotlin.String): kotlin.String
		/**
		 * Clear Token
		 * 
		 * 
		 * **Auth Requirements:** No Requirements
		 * */
		suspend fun clearToken(id: kotlin.String): kotlin.Boolean
	}
	val fcmToken: FcmTokenApi

	val globalUpload: com.lightningkite.lightningserver.files.ClientFileUploadEndpoints

	interface MetaApi {
		/**
		 * Get Server Health
		 * 
		 * Gets the current status of the server
		 * 
		 * **Auth Requirements:** No Requirements
		 * */
		suspend fun getServerHealth(): com.lightningkite.lightningserver.typed.ServerHealth
		/**
		 * Bulk Request
		 * 
		 * Performs multiple requests at once, returning the results in the same order.
		 * 
		 * **Auth Requirements:** No Requirements
		 * */
		suspend fun bulkRequest(input: Map<String, com.lightningkite.lightningserver.typed.BulkRequest>): Map<String, com.lightningkite.lightningserver.typed.BulkResponse>
	}
	val meta: MetaApi

	val organization: com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.Organization, kotlin.uuid.Uuid>

	interface OrganizationMembershipApi : com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.OrganizationMembership, kotlin.uuid.Uuid> {
		/**
		 * Add member to organization
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun addMemberToOrganization(input: com.lightningkite.lskiteuistarter.data.AddMemberInput): com.lightningkite.lskiteuistarter.OrganizationMembership
	}
	val organizationMembership: OrganizationMembershipApi

	interface PurchaseApi : com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.Purchase, kotlin.uuid.Uuid> {
		/**
		 * Resend All Tickets
		 * 
		 * 
		 * **Auth Requirements:** User with root access and an additional requirement
		 * */
		suspend fun resendAllTickets(): kotlin.Int
		/**
		 * Resend Tickets
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun resendTickets(id: kotlin.uuid.Uuid)
	}
	val purchase: PurchaseApi

	interface StripeConfigApi : com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.StripeConfig, kotlin.uuid.Uuid> {
		/**
		 * Get Stripe config (without API key)
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun getStripeConfigWithoutAPIKey(input: kotlin.uuid.Uuid): com.lightningkite.lskiteuistarter.data.StripeConfigPublic
		/**
		 * Set Stripe API key
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun setStripeAPIKey(input: com.lightningkite.lskiteuistarter.data.SetStripeKeyInput): com.lightningkite.lskiteuistarter.data.StripeConfigPublic
	}
	val stripeConfig: StripeConfigApi

	interface StripeSyncTaskApi {
	}
	val stripeSyncTask: StripeSyncTaskApi

	interface StripeWebhookEndpointApi {
	}
	val stripeWebhookEndpoint: StripeWebhookEndpointApi

	interface TicketRedemptionApi : com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.TicketRedemption, kotlin.uuid.Uuid> {
		/**
		 * Redeem ticket
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun redeemTicket(input: com.lightningkite.lskiteuistarter.data.RedeemTicketInput): com.lightningkite.lskiteuistarter.data.RedeemTicketResult
	}
	val ticketRedemption: TicketRedemptionApi

	interface TicketScannerEndpointApi {
		/**
		 * Verify QR code
		 * 
		 * 
		 * **Auth Requirements:** User with root access
		 * */
		suspend fun verifyQRCode(input: com.lightningkite.lskiteuistarter.data.VerifyQRInput): com.lightningkite.lskiteuistarter.data.VerifyQRResult
	}
	val ticketScannerEndpoint: TicketScannerEndpointApi

	val user: com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lskiteuistarter.User, kotlin.uuid.Uuid>

	interface UserAuthApi : com.lightningkite.lightningserver.sessions.proofs.AuthClientEndpoints<com.lightningkite.lskiteuistarter.User, kotlin.uuid.Uuid>, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lightningserver.sessions.Session<com.lightningkite.lskiteuistarter.User, kotlin.uuid.Uuid>, kotlin.uuid.Uuid> {

		val backupCode: com.lightningkite.lightningserver.sessions.proofs.ProofClientEndpoints.BackupCode

		interface EmailApi : com.lightningkite.lightningserver.sessions.proofs.ProofClientEndpoints.Email {
			/**
			 * Verify New Email
			 * 
			 * Sends a verification passcode to a new email.
			 * 
			 * **Auth Requirements:** User with root access
			 * */
			suspend fun verifyNewEmail(input: com.lightningkite.services.data.EmailAddress): kotlin.String
		}
		val email: EmailApi

		interface PasswordProof : com.lightningkite.lightningserver.sessions.proofs.ProofClientEndpoints.Password, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lightningserver.sessions.PasswordSecret, kotlin.uuid.Uuid> {
		}
		val password: PasswordProof

		interface TimeBasedOTPProof : com.lightningkite.lightningserver.sessions.proofs.ProofClientEndpoints.TimeBasedOTP, com.lightningkite.lightningserver.typed.ClientModelRestEndpoints<com.lightningkite.lightningserver.sessions.TotpSecret, kotlin.uuid.Uuid> {
		}
		val totp: TimeBasedOTPProof
	}
	val userAuth: UserAuthApi
}
