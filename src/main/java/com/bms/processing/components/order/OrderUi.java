package com.bms.processing.components.order;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.SecureShareService;
import com.bms.processing.service.sla.PrismBusinessCalendar;
import com.vaadin.flow.component.html.Span;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Shared pieces of the order screens: the services they use, who may see which action, and how times are shown. */
@Component
public class OrderUi {

    private static final DateTimeFormatter CENTRAL = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)
            .withZone(PrismBusinessCalendar.ZONE);

    private final com.bms.processing.service.order.PatientOrderService orders;
    private final com.bms.processing.service.order.OrderFileService files;
    private final SecureShareService shares;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public OrderUi(
            com.bms.processing.service.order.PatientOrderService orders,
            com.bms.processing.service.order.OrderFileService files,
            SecureShareService shares,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.orders = orders;
        this.files = files;
        this.shares = shares;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    public com.bms.processing.service.order.PatientOrderService orders() {
        return orders;
    }

    public com.bms.processing.service.order.OrderFileService files() {
        return files;
    }

    public SecureShareService shares() {
        return shares;
    }

    public CurrentUserService currentUser() {
        return currentUser;
    }

    public Clock clock() {
        return clock;
    }

    // ------------------------------------------------------------ who is offered what (a courtesy: the service decides)

    /** BMS or an administrator may place and complete orders. */
    public boolean mayRequest() {
        return currentUser.isAdmin() || currentUser.isBms();
    }

    /** Prism staff who edit cases, or an administrator, may fulfil orders. */
    public boolean mayFulfil() {
        return currentUser.isAdmin() || (currentUser.isPrism() && currentUser.canEdit());
    }

    public boolean isHolder(PatientOrderEntity order) {
        return order.getClaimedByUserId() != null && order.getClaimedByUserId().equals(currentUser.getActorId());
    }

    /** The holder or an administrator may work the order once it is claimed. */
    public boolean mayWork(PatientOrderEntity order) {
        return mayFulfil() && (currentUser.isAdmin() || isHolder(order));
    }

    public boolean mayCancel(PatientOrderEntity order) {
        return order.getStatus().isOpen() && mayRequest()
                && (currentUser.isAdmin() || currentUser.getActorId().equals(order.getRequestedByUserId()));
    }

    // ------------------------------------------------------------ showing things

    /** "Tue Oct 20, 6:00 PM CT". */
    public static String central(Instant instant) {
        return instant == null ? "—" : CENTRAL.format(instant) + " CT";
    }

    public static Span statusBadge(OrderStatus status) {
        Tone tone = switch (status) {
            case REQUESTED -> Tone.NEUTRAL;
            case IN_PROGRESS, READY_FOR_BMS -> Tone.INFO;
            case BLOCKED -> Tone.WARNING;
            case COMPLETED -> Tone.SUCCESS;
            case CANCELLED -> Tone.NEUTRAL;
        };

        return Badges.of(status.label(), tone);
    }

    public static Span overdueBadge() {
        return Badges.of("Overdue", Tone.ERROR);
    }

    public String shareStatus(CaseSecureShareEntity share) {
        return shares.describeStatus(share);
    }
}
