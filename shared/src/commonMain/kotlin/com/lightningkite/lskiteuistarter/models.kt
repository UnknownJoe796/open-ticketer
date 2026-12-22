package com.lightningkite.lskiteuistarter

import com.lightningkite.services.data.*
import com.lightningkite.services.data.IndexUniqueness
import com.lightningkite.services.database.HasId
import com.lightningkite.services.files.ServerFile
import kotlinx.datetime.*
import kotlinx.serialization.Serializable
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid


@Serializable
enum class AppPlatform {
    iOS,
    Android,
    Web,
    Desktop,
    ;

    companion object
}

@Queryable
data class AppRelease(
    override val _id: Uuid = Uuid.random(),
    val version: String,
    val platform: AppPlatform,
    val releaseDate: LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault()),
    val requiredUpdate: Boolean,
) : HasId<Uuid>

@Queryable
data class User(
    override val _id: Uuid = Uuid.random(),
    val email: EmailAddress,
    val name: String = "No Name Specified",
    val role: UserRole = UserRole.User,
) : HasId<Uuid>

@Serializable
enum class UserRole {
    NoOne,
    User,
    Admin,
    Developer,
    Root
}

@Queryable
data class FcmToken(
    @MaxLength(160, 142) override val _id: String,
    @Index @References(User::class) val user: Uuid,
    val active: Boolean = true,
    val created: Instant = Clock.System.now(),
    val lastRegisteredAt: Instant = created,
    val userAgent: String? = null,
) : HasId<String>

// by Claude - Open Ticketer models

@Queryable
data class Organization(
    override val _id: Uuid = Uuid.random(),
    val name: String,
    val domain: String? = null, // e.g. "example.com" — used to validate checkout redirect URLs // by Claude
    @Index val created: Instant = Clock.System.now(),
    val active: Boolean = true,
) : HasId<Uuid>

@Queryable
data class OrganizationMembership(
    override val _id: Uuid = Uuid.random(),
    @Index @References(User::class) val userId: Uuid,
    @Index @References(Organization::class) val organizationId: Uuid,
    val role: OrgRole = OrgRole.Scanner,
    val created: Instant = Clock.System.now(),
) : HasId<Uuid>

@Serializable
enum class OrgRole {
    Scanner,  // Can scan tickets
    Admin,    // Can manage org, configure Stripe
}

@Queryable
data class StripeConfig(
    override val _id: Uuid = Uuid.random(),
    @Index(unique = IndexUniqueness.Unique) @References(Organization::class) val organizationId: Uuid,
    @MaxLength(500) val encryptedApiKey: String,
    val webhookSecret: String,
    val lastSyncedAt: Instant? = null,
    @Description("When each checkout whose bank payment hasn't arrived was opened, by session ID")
    val awaitingPayment: Map<String, Instant> = emptyMap(),
    val created: Instant = Clock.System.now(),
) : HasId<Uuid>

@Queryable
data class EventWithTickets(
    @Description("The Stripe product ID of the event")
    override val _id: String,
    @Index @References(Organization::class) val organizationId: Uuid,
    val name: String,
    val description: String? = null,
    val dateTime: LocalDateTime? = null,
    val location: Address? = null,
    val image: ServerFile? = null,
    val ticketLimit: Int = Int.MAX_VALUE,
    val taxRateId: String? = null,
    @Description("Full URL buyers are sent to when there aren't enough tickets left.  '?remaining=N' is added to it.")
    val soldOutUrl: String? = null,
): HasId<String>

@Queryable
data class Address(
    val name: String? = null,
    val line1: String,
    val city: String,
    val state: String,
    val zip: String? = null,
) {
    override fun toString(): String = listOfNotNull(name, line1, city, state).joinToString(", ") + (zip?.let { " $it" } ?: "")
}


@Queryable
data class Purchase(
    override val _id: Uuid = Uuid.random(),
    @Index @References(EventWithTickets::class) val eventId: String,
    @Index(unique = IndexUniqueness.Unique) val stripeCheckoutSessionId: String,
    @Index @References(Organization::class) val organizationId: Uuid,
    val quantity: Int,
    @Index val customerEmail: EmailAddress,
    val customerName: String?,
    val amountTotal: Long, // cents
    val currency: String,
    @Index val purchasedAt: Instant,
    val qrCodeData: String? = null,  // JSON payload
    val emailSent: Boolean = false,
    val heardAboutUsFrom: String? = null,
    val created: Instant = Clock.System.now(),
) : HasId<Uuid> {
    /** The total for people to read, such as "$75.50" or "75.50 EUR". */
    fun totalText(): String {
        val amount = "${amountTotal / 100}.${(amountTotal % 100).toString().padStart(2, '0')}"
        return if (currency.equals("usd", ignoreCase = true)) "$$amount" else "$amount ${currency.uppercase()}"
    }
}

@Queryable
data class EventSurveyResponse(
    override val _id: Uuid = Uuid.random(),
    @Index @References(EventWithTickets::class) val eventId: String,
    val metExpectations: Boolean,
    val topReasons: Set<String>,
    val likedMost: String,
    val wouldImprove: String,
    val likelyToReturn: Boolean,
    val submittedAt: Instant = Clock.System.now(),
) : HasId<Uuid>

@Queryable
data class TicketRedemption(
    override val _id: Uuid = Uuid.random(),
    @Index @References(EventWithTickets::class) val eventId: String,
    @Index @References(Purchase::class) val purchaseId: Uuid,
    val quantityRedeemed: Int,
    @Index @References(User::class) val scannedByUserId: Uuid,
    val scannedByName: String,
    @Index val scannedAt: Instant = Clock.System.now(),
    val notes: String? = null,
    @Description("Chosen by the scanner's app, so that a check-in it sends again is not counted twice.")
    val attempt: Uuid? = null,
) : HasId<Uuid>
