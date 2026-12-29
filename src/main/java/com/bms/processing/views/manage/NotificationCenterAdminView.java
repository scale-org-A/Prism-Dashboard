package com.bms.processing.views.manage;

import com.bms.processing.components.notifications.BuiltInRoutingPanel;
import com.bms.processing.components.notifications.DeliveryPanel;
import com.bms.processing.components.notifications.EarlierEmailPanel;
import com.bms.processing.components.notifications.NotificationDirectory;
import com.bms.processing.components.notifications.RecipientsPanel;
import com.bms.processing.components.notifications.RulesPanel;
import com.bms.processing.components.notifications.TemplatesPanel;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.UserDirectoryService;
import com.bms.processing.service.notification.NotificationAdminService;
import com.bms.processing.service.notification.automation.NotificationRuleService;
import com.bms.processing.service.notification.automation.NotificationRuleService.Filter;
import com.bms.processing.service.notification.automation.NotificationTemplateService;
import com.bms.processing.service.notification.automation.RecipientGroupService;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.Tabs;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Alerts (administration): the workspace where administrators set up who is told what, and how.
 *
 * 10192026 This page was named "Notification Center" in Phase 2.1, which read as the personal inbox. The inbox is Notifications
 * ({@code /notifications}); this is Alerts. The address is now {@code /manage/alerts}; {@code /manage/notifications} still works and
 * forwards here (see LegacyRedirects). Rules, templates, recipient groups and notification history are untouched by the rename.
 *
 * <ul>
 *   <li><b>Automation Rules</b>: "when this happens, tell these people, this way", built with a guided editor and checked before they are switched on</li>
 *   <li><b>Recipients and groups</b>: reusable recipient groups and the list of people who can be notified</li>
 *   <li><b>Email Templates</b>: reusable messages with safe placeholders, a preview built from sample data, and test emails</li>
 *   <li><b>Delivery</b>: what happened to the emails, every attempt, retry and cancel</li>
 * </ul>
 *
 * The page only draws; every action goes through a service that checks the caller again ({@code canManageAutomation}). The route admits
 * ADMIN and SYSTEM_ADMIN accounts, the services admit an ADMIN in the PRISM organization and SYSTEM_ADMIN, and an account that passes the
 * first and not the second sees an explanation instead of the tools.
 */
@PageTitle("Alerts")
@RolesAllowed({"ADMIN", "SYSTEM_ADMIN"})
@Route(value = "manage/alerts", layout = MainLayout.class)
public class NotificationCenterAdminView extends VerticalLayout {

    private final NotificationRuleService rules;
    private final NotificationAdminService admin;

    private final Div stats = new Div();
    private final Map<Tab, Component> panels = new LinkedHashMap<>();
    private final Div content = new Div();

    public NotificationCenterAdminView(
            NotificationRuleService rules,
            NotificationTemplateService templates,
            RecipientGroupService groups,
            NotificationAdminService admin,
            com.bms.processing.service.notification.legacy.LegacyEmailService earlierEmails,
            UserDirectoryService people,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.rules = rules;
        this.admin = admin;

        setPadding(true);
        setSpacing(false);
        addClassName("nc-page");
        setWidthFull();

        if (!NavigationAccessCheck.allowed(currentUser)) {
            add(com.bms.processing.components.ui.PageHeader.of("Alerts"), new Paragraph("Your account can open this page but does not manage alerts. "
                    + "Ask an administrator in the Prism organization."));

            return;
        }

        NotificationDirectory directory = new NotificationDirectory(people, groups, rules, templates);
        String myEmail = people.findBySubject(currentUser.getActorId()).map(u -> u.getEmail()).orElse(null);

        // the paragraph that sat under the title is the help beside it. Alerts decide who is told what; each person's own inbox is Notifications.
        com.bms.processing.components.ui.PageHeader header = com.bms.processing.components.ui.PageHeader.of("Alerts")
                .help("Decide who is told what and how: automation rules, the people and groups they address, and the emails they send. "
                        + "Notifications never contain patient details unless the installation allows it. "
                        + "What has been sent to you is under Notifications (Management menu).");
        header.setId("alerts-header");

        stats.addClassName("nc-stats");
        stats.setId("nc-stats");

        Runnable changed = this::refreshStats;

        Tab rulesTab = new Tab("Automation Rules");
        rulesTab.setId("nc-tab-rules");
        Tab recipientsTab = new Tab("Recipients & Groups");
        recipientsTab.setId("nc-tab-recipients");
        Tab templatesTab = new Tab("Email Templates");
        templatesTab.setId("nc-tab-templates");
        Tab deliveryTab = new Tab("Delivery");
        deliveryTab.setId("nc-tab-delivery");

        panels.put(rulesTab, new RulesPanel(rules, templates, directory, clock, changed));
        panels.put(recipientsTab, new RecipientsPanel(groups, rules, directory, changed));
        panels.put(templatesTab, new TemplatesPanel(templates, directory, myEmail, clock, changed));
        // 10202026 the earlier email setup and the built-in routing and escalation (the retired Notification Routing page) are administered here
        com.vaadin.flow.component.details.Details earlierSetup = new com.vaadin.flow.component.details.Details("Earlier email setup",
                new EarlierEmailPanel(earlierEmails, changed));
        earlierSetup.setId("nc-earlier-details");
        com.vaadin.flow.component.details.Details routing = new com.vaadin.flow.component.details.Details("Built-in routing and escalation",
                new BuiltInRoutingPanel(admin, people, currentUser));
        routing.setId("nc-routing-details");

        panels.put(deliveryTab, new DeliveryPanel(admin, rules, clock, changed, List.of(earlierSetup, routing)));

        Tabs tabs = new Tabs(panels.keySet().toArray(new Tab[0]));
        tabs.setWidthFull();
        tabs.getElement().setAttribute("aria-label", "Alerts sections");
        tabs.addSelectedChangeListener(e -> show(tabs.getSelectedTab()));

        content.setWidthFull();
        panels.values().forEach(content::add);

        add(header, stats, tabs, content);
        show(rulesTab);
        refreshStats();
    }

    private void show(Tab selected) {
        panels.forEach((tab, panel) -> panel.setVisible(tab == selected));

        Component panel = panels.get(selected);

        if (panel instanceof RulesPanel p) {
            p.reload();
        } else if (panel instanceof DeliveryPanel p) {
            p.reload();
        } else if (panel instanceof TemplatesPanel p) {
            p.reload();
        } else if (panel instanceof RecipientsPanel p) {
            p.reload();
        }
    }

    private void refreshStats() {
        stats.removeAll();

        long on = rules.list(Filter.none()).stream().filter(r -> r.rule().isEnabled()).count();
        long total = rules.list(Filter.none()).size();
        Map<EmailOutboxStatus, Long> mail = admin.outboxCounts();

        stats.add(stat("Rules on", String.valueOf(on), "nc-stat-on"),
                stat("Rules off", String.valueOf(total - on), "nc-stat-off"),
                stat("Emails waiting", String.valueOf(mail.getOrDefault(EmailOutboxStatus.PENDING, 0L)), "nc-stat-waiting"),
                stat("Emails failed", String.valueOf(mail.getOrDefault(EmailOutboxStatus.FAILED, 0L)), "nc-stat-failed"));
    }

    private static Div stat(String label, String value, String id) {
        Span v = new Span(value);
        v.addClassName("nc-stat__value");
        Span l = new Span(label);
        l.addClassName("nc-stat__label");

        Div box = new Div(v, new Div(l));
        box.addClassName("nc-stat");
        box.setId(id);

        return box;
    }

    /** Same door as the services, asked once so the page can explain instead of showing tools that would all be refused. */
    static final class NavigationAccessCheck {
        private NavigationAccessCheck() {
        }

        static boolean allowed(CurrentUserService current) {
            return com.bms.processing.layouts.NavigationAccess.Principals.of(current).canUseAdminNotifications();
        }
    }
}
