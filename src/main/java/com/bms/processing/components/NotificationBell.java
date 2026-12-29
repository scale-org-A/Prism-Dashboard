package com.bms.processing.components;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.navigation.DeepLink;
import com.bms.processing.navigation.DeepLinkNavigator;
import com.bms.processing.navigation.DeepLinks;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationQueryService;
import com.bms.processing.service.notification.NotificationQueryService.Item;
import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.popover.Popover;
import com.vaadin.flow.shared.Registration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.util.List;

/**
 * The bell in the top bar: how many notifications are unread, and the latest few. It is told about new notifications
 * over server push (see {@link NotificationBroadcaster}) and also polls once a minute, so it keeps working through a proxy
 * that blocks websockets or when the application runs on several servers. Only counts and the generic notification
 * text are shown; patient details are never part of a notification.
 */
public class NotificationBell extends Div {

    private static final int POLL_MILLIS = 60_000;
    private static final int LATEST = 6;

    private final NotificationQueryService notifications;
    private final NotificationBroadcaster broadcaster;
    private final CurrentUserService currentUser;
    private final Clock clock;
    private final DeepLinkNavigator navigator;

    private final Button button = new Button(new Icon(VaadinIcon.BELL_O));
    private final Span count = new Span();
    private final Popover popover = new Popover();
    private final VerticalLayout list = new VerticalLayout();

    private Runnable unregister;
    private Registration pollRegistration;
    private SecurityContext securityContext;
    private int previousPollInterval = -1;

    public NotificationBell(
            NotificationQueryService notifications,
            NotificationBroadcaster broadcaster,
            CurrentUserService currentUser,
            Clock clock,
            DeepLinkNavigator navigator
    ) {
        this.navigator = navigator;
        this.notifications = notifications;
        this.broadcaster = broadcaster;
        this.currentUser = currentUser;
        this.clock = clock;

        setId("notification-bell");
        getStyle().set("position", "relative").set("display", "inline-block");

        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY, ButtonVariant.LUMO_ICON);
        button.setId("notification-bell-button");

        count.setId("notification-count");
        count.getElement().getThemeList().add("badge");
        count.getElement().getThemeList().add("error");
        count.getElement().getThemeList().add("primary");
        count.getElement().getThemeList().add("pill");
        count.getStyle().set("position", "absolute").set("top", "-2px").set("right", "-2px").set("pointer-events", "none")
                .set("font-size", "0.7rem").set("min-width", "1.1rem").set("text-align", "center");

        list.setPadding(false);
        list.setSpacing(false);
        list.setWidth("360px");
        list.setMaxWidth("90vw");

        popover.setTarget(button);
        popover.setOpenOnClick(true);
        popover.setModal(false);
        popover.setAriaLabel("Notifications");
        popover.add(list);

        add(button, count, popover);
        refresh();
    }

    @Override
    protected void onAttach(AttachEvent event) {
        // push callbacks run on another thread, where the signed-in person is unknown: carry the context across
        securityContext = SecurityContextHolder.getContext();
        UI ui = event.getUI();
        String userId = currentUser.getActorId();

        unregister = broadcaster.register(userId, () -> ui.access(this::refreshAsUser));

        previousPollInterval = ui.getPollInterval();

        if (previousPollInterval <= 0 || previousPollInterval > POLL_MILLIS) {
            ui.setPollInterval(POLL_MILLIS);
        }

        pollRegistration = ui.addPollListener(poll -> refresh());
        refresh();
    }

    @Override
    protected void onDetach(DetachEvent event) {
        if (unregister != null) {
            unregister.run();
            unregister = null;
        }

        if (pollRegistration != null) {
            pollRegistration.remove();
            pollRegistration = null;
        }
    }

    private void refreshAsUser() {
        SecurityContext previous = SecurityContextHolder.getContext();

        try {
            SecurityContextHolder.setContext(securityContext);
            refresh();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    void refresh() {
        long unread;
        List<Item> latest;

        try {
            unread = notifications.unreadCount();
            latest = notifications.latest(LATEST);
        } catch (AccessDeniedException ex) {
            setVisible(false); // an account without an application role has no notifications
            return;
        } catch (RuntimeException ex) {
            return; // the bell must never break the page it sits on
        }

        setVisible(true);
        count.setText(unread > 99 ? "99+" : String.valueOf(unread));
        count.setVisible(unread > 0);
        button.setAriaLabel(unread == 0 ? "Notifications, none unread" : "Notifications, " + unread + " unread");

        list.removeAll();

        if (latest.isEmpty()) {
            Span none = new Span("No notifications yet.");
            none.getStyle().set("padding", "0.75rem").set("color", "var(--lumo-secondary-text-color)");
            list.add(none);
        }

        for (Item item : latest) {
            list.add(row(item));
        }

        Button all = new Button("View all", e -> {
            popover.close();
            UI.getCurrent().navigate("notifications");
        });
        all.addThemeVariants(ButtonVariant.LUMO_TERTIARY);
        all.setId("notification-open-center");
        list.add(all);
    }

    private Div row(Item item) {
        NotificationEntity n = item.notification();
        Div row = new Div();
        row.addClassName("notification-bell-row");
        row.getStyle().set("padding", "0.5rem 0.75rem").set("border-bottom", "1px solid var(--lumo-contrast-10pct)")
                .set("width", "100%").set("box-sizing", "border-box");
        row.getElement().setAttribute("data-notification-id", String.valueOf(n.getId()));
        row.getElement().setAttribute("data-severity", n.getSeverity().name());

        // 10202026 a row opens what the notification is about (the same navigation as the Notifications page and Tasks). Opening marks it
        // read and nothing else: it never acknowledges, dismisses or resolves anything.
        DeepLink link = DeepLinks.forNotification(n);

        if (link.isNavigable()) {
            row.getElement().setAttribute("role", "button");
            row.getElement().setAttribute("tabindex", "0");
            row.getElement().setAttribute("aria-label", n.getTitle() + ". Open.");
            row.getStyle().set("cursor", "pointer");
            Runnable open = () -> {
                try {
                    notifications.markRead(item.id());
                } catch (RuntimeException ex) {
                    // reading state must never stop the link
                }

                popover.close();
                navigator.open(link, this::refresh);
                refresh();
            };
            row.addClickListener(e -> open.run());
            row.getElement().addEventListener("keydown", e -> open.run()).setFilter("event.key === 'Enter' || event.key === ' '");
        }

        Span title = new Span(n.getTitle());
        title.getStyle().set("font-weight", item.unread() ? "600" : "400").set("display", "block");

        Span meta = new Span(UiFormat.ago(n.getCreatedAt(), clock.instant()));
        meta.getStyle().set("color", "var(--lumo-secondary-text-color)").set("font-size", "var(--lumo-font-size-xs)");

        Div top = new Div(severity(n.getSeverity()), title);
        top.getStyle().set("display", "flex").set("gap", "0.5rem").set("align-items", "center");

        row.add(top, meta);

        return row;
    }

    static Span severity(NotificationSeverity severity) {
        return Badges.severity(severity);
    }
}
