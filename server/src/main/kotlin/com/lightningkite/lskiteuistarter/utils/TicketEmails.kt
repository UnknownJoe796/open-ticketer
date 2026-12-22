package com.lightningkite.lskiteuistarter.utils

import com.lightningkite.lightningserver.files.externalFile
import com.lightningkite.lightningserver.runtime.ServerRuntime
import com.lightningkite.lskiteuistarter.*
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.database.*
import com.lightningkite.services.email.Email
import com.lightningkite.services.email.EmailAddressWithName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.format
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.format.Padding
import kotlinx.datetime.format.char
import kotlinx.datetime.format.optional
import kotlinx.html.*
import kotlinx.html.stream.createHTML

private const val qrFilename = "ticket-qr.png"
private const val eventFilename = "event.png"

/**
 * Generates a signed QR code for a purchase and sends it via email.
 * Updates the purchase record to mark the email as sent and store the QR data.
 */
context(runtime: ServerRuntime)
suspend fun generateAndSendTicket(purchase: Purchase) {
    val event = Server.events.info.table().get(purchase.eventId)
    val eventName = event?.name ?: "Unknown Event"

    // Generate QR code
    val qrData = generateQRData(purchase)
    val qrImage = generateQRImage(qrData)

    val eventImage = try {
        event?.image?.externalFile?.get()
    } catch (e: Exception) {
        println("Sending the ticket for purchase ${purchase._id} without the event's picture: ${e.message}")
        e.printStackTrace()
        null
    }

    // Before the email, so that staff can still check the buyer in if it fails.
    Server.purchases.info.table().updateOneById(purchase._id, Modification { it.qrCodeData assign qrData })

    Server.email().send(Email(
        subject = "Your Ticket - $eventName",
        to = listOf(EmailAddressWithName(purchase.customerEmail, purchase.customerName)),
        html = {
            ticketEmailHtml(event, purchase, qrImageUrl = "cid:$qrFilename", eventImageUrl = eventImage?.let { "cid:$eventFilename" })
        },
        attachments = listOfNotNull(
            Email.Attachment(
                inline = true,
                filename = qrFilename,
                typedData = TypedData.bytes(qrImage, MediaType.Image.PNG)
            ),
            eventImage?.let {
                Email.Attachment(
                    inline = true,
                    filename = eventFilename,
                    typedData = it
                )
            }
        )
    ))

    Server.purchases.info.table().updateOneById(purchase._id, Modification { it.emailSent assign true })
}

fun HTML.ticketEmailHtml(
    event: EventWithTickets?,
    purchase: Purchase,
    qrImageUrl: String,
    eventImageUrl: String?,
) {
    emailBase {
        // Personalized greeting
        greeting(
            "You've got tickets!",
            "Thank you for your purchase.",
        )

        // Hero event image
        if (event?.image != null && eventImageUrl != null) heroImage(eventImageUrl, event.name)

        // Event name
        header(event?.name ?: "Your Event")

        // Event description
        event?.description?.let { paragraph(it) }

        divider()

        // Structured event details
        subheader("Event Details")
        event?.dateTime?.let { detailRow("Date", it.format(customFormat)) }
        event?.location?.let { detailRow("Location", it.toString()) }
        detailRow("Quantity", "${purchase.quantity}")
        detailRow("Total", purchase.totalText())

        divider()

        // QR code section
        subheader("Your Ticket")
        note("Present this QR code at the door for entry.")
        inlineImage(qrImageUrl, "Ticket QR Code", "250px", "250px")
    }
}


val customFormat = LocalDateTime.Format {
    date(LocalDate.Format {
        monthName(MonthNames.ENGLISH_FULL)
        char(' ')
        day(Padding.NONE)
        chars(", ")
        year(Padding.NONE)
    })
    chars(" at ")
    amPmHour(Padding.NONE)
    char(':')
    minute()
    char(' ')
    amPmMarker("AM", "PM")
}
