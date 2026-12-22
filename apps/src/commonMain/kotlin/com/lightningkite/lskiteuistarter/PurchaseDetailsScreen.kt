package com.lightningkite.lskiteuistarter

import com.lightningkite.kiteui.Routable
import com.lightningkite.kiteui.exceptions.PlainTextException
import com.lightningkite.kiteui.models.*
import com.lightningkite.kiteui.navigation.Page
import com.lightningkite.kiteui.navigation.pageNavigator
import com.lightningkite.kiteui.reactive.*
import com.lightningkite.kiteui.views.*
import com.lightningkite.kiteui.views.direct.*
import com.lightningkite.kiteui.views.l2.field
import com.lightningkite.lskiteuistarter.data.RedeemTicketInput
import com.lightningkite.lskiteuistarter.data.RedeemTicketResult
import com.lightningkite.lskiteuistarter.sdk.currentSession
import com.lightningkite.lskiteuistarter.sdk.currentSessionNotNull
import com.lightningkite.reactive.context.await
import com.lightningkite.reactive.context.invoke
import com.lightningkite.reactive.context.reactive
import com.lightningkite.reactive.core.*
import com.lightningkite.services.database.*
import kotlin.uuid.Uuid

@Routable("/purchase/{purchaseId}")
class PurchaseDetailsPage(val purchaseId: Uuid) : Page {
    override val title: Reactive<String> get() = Constant("Purchase Details")

    override fun ElementWriter.CanAddTheme.render() {
        reactive {
            if (currentSession() == null)
                context.pageNavigator.reset(LandingPage())
        }

        val purchase = remember { currentSessionNotNull().purchases.ref(purchaseId)() }
        val eventName = remember {
            val p = purchase() ?: return@remember ""
            currentSessionNotNull().eventWithTickets.ref(p.eventId)()?.name ?: "Unknown Event"
        }
        val redemptions = remember {
            currentSessionNotNull().ticketRedemptions.query(
                Query(TicketRedemption.purchaseId eq purchaseId)
            )()
        }
        val sortedRedemptions = remember { redemptions().sortedByDescending { it.scannedAt } }
        val totalRedeemed = remember { redemptions().sumOf { it.quantityRedeemed } }
        val remaining = remember { (purchase()?.quantity ?: 0) - totalRedeemed() }

        col {
            row {
                button {
                    icon({ Icon.arrowBack }, "Back")
                    onClick { context.pageNavigator.goBack() }
                }
                centered.expanding.h2("Purchase Details")
                space()
            }

            expanding.shownWhen { purchase() != null }.scrolling.col {
                // Purchase info
                card.col {
                    h3 { ::content { eventName() } }

                    separator()

                    row {
                        bold.text("Customer:")
                        expanding.text { ::content { purchase()?.customerName ?: "N/A" } }
                    }
                    row {
                        bold.text("Email:")
                        expanding.text { ::content { purchase()?.customerEmail?.toString() ?: "" } }
                    }
                    row {
                        bold.text("Purchased:")
                        expanding.text { ::content { purchase()?.purchasedAt?.toString() ?: "" } }
                    }
                    row {
                        bold.text("Amount:")
                        expanding.text {
                            ::content {
                                purchase()?.let { "$${it.amountTotal / 100.0} ${it.currency.uppercase()}" } ?: ""
                            }
                        }
                    }

                    separator()

                    row {
                        bold.text("Quantity:")
                        expanding.text { ::content { purchase()?.quantity?.toString() ?: "" } }
                    }
                    row {
                        bold.text("Redeemed:")
                        expanding.text { ::content { totalRedeemed().toString() } }
                    }
                    row {
                        bold.text("Remaining:")
                        shownWhen { remaining() > 0 }.affirmative.text { ::content { remaining().toString() } }
                        shownWhen { remaining() <= 0 }.danger.text("0")
                    }
                }

                // Redemption history
                card.col {
                    h4("Check-in History")

                    centered.shownWhen { redemptions().isEmpty() }.text("No check-ins yet")

                    colOfExpensive(sortedRedemptions) { redemption ->
                        separator()
                        row {
                            col {
                                bold.text("${redemption.quantityRedeemed}x checked in")
                                text("by ${redemption.scannedByName}")
                                if (!redemption.notes.isNullOrBlank()) {
                                    text("Note: ${redemption.notes}")
                                }
                            }
                            expanding.space()
                            text(redemption.scannedAt.toString())
                        }
                    }
                }

                // Check-in button (only when tickets remain)
                shownWhen { remaining() > 0 }.col {
                    separator()
                    important.button {
                        centered.text("Check In")
                        onClick {
                            val p = purchase.await() ?: return@onClick
                            val qrData = p.qrCodeData
                                ?: throw PlainTextException("This purchase has no ticket yet, because its email could not be sent.")
                            context.pageNavigator.navigate(CheckInPage(p.organizationId, qrData))
                        }
                    }
                }
            }
        }
    }
}

@Routable("/checkin/{organizationId}/{qrData}")
class CheckInPage(val organizationId: Uuid, val qrData: String) : Page {
    override val title: Reactive<String> get() = Constant("Check In")

    override fun ElementWriter.CanAddTheme.render() {
        val checkedIn = Signal<RedeemTicketResult?>(null)
        val notes = Signal("")

        reactive {
            if (currentSession() == null)
                context.pageNavigator.reset(LandingPage())
        }

        col {
            shownWhen { checkedIn() == null }.col {
                card.col {
                    centered.h3("Check in 1 ticket?")

                    separator()

                    field("Notes (optional)") {
                        textArea {
                            hint = "Add any notes..."
                            keyboardHints = KeyboardHints.paragraph
                            content bind notes
                        }
                    }
                }

                important.button {
                    centered.text("Confirm Check-In")
                    action = Action("Confirm Check-In") {
                        val session = currentSession.await() ?: throw PlainTextException("Not logged in")
                        val result = session.api.ticketRedemption.redeemTicket(
                            RedeemTicketInput(qrData = qrData, notes = notes.value.takeIf { it.isNotBlank() })
                        )
                        val redemption = result.redemption ?: throw PlainTextException(result.message)
                        session.ticketRedemptions.localUpsert(redemption)
                        checkedIn.value = result
                    }
                }

                button {
                    centered.text("Cancel")
                    onClick { context.pageNavigator.goBack() }
                }
            }

            shownWhen { checkedIn() != null }.card.col {
                centered.affirmative.h2("Check-In Complete!")
                centered.text { ::content { "Tickets left on this purchase: ${checkedIn()?.remainingQuantity}" } }

                separator()

                important.button {
                    centered.text("Scan Another")
                    onClick { context.pageNavigator.navigate(ScannerPage(organizationId)) }
                }

                button {
                    centered.text("View Purchase")
                    onClick {
                        val purchase = checkedIn.value?.purchase ?: return@onClick
                        context.pageNavigator.navigate(PurchaseDetailsPage(purchase._id))
                    }
                }
            }
        }
    }
}
