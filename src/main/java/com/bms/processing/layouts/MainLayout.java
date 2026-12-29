package com.bms.processing.layouts;

import com.bms.processing.service.CurrentUserService;
import com.vaadin.flow.component.applayout.AppLayout;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Hr;
import com.vaadin.flow.component.html.Header;
import com.vaadin.flow.component.html.Image;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.Scroller;
import com.vaadin.flow.component.sidenav.SideNav;
import com.vaadin.flow.component.sidenav.SideNavItem;
import com.vaadin.flow.theme.lumo.LumoUtility;
import jakarta.annotation.security.PermitAll;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.core.GrantedAuthority;

//user imports for keycloak
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.core.GrantedAuthority;
//vaadin auth context for logging out
import com.vaadin.flow.spring.security.AuthenticationContext;


@PermitAll
public class MainLayout extends AppLayout implements com.vaadin.flow.router.AfterNavigationObserver {

    private final AuthenticationContext authenticationContext;
    private final CurrentUserService currentUserService;

    /** The menu sections of this account and their items, so the section holding the current page can be opened. */
    private final Map<SideNav, List<SideNavItem>> sectionItems = new LinkedHashMap<>();
    private List<NavigationAccess.Entry> visibleEntries = List.of();

    public MainLayout(
                AuthenticationContext authenticationContext,
                CurrentUserService currentUserService,
                com.bms.processing.service.UserDirectoryService userDirectoryService,
                com.bms.processing.service.notification.NotificationQueryService notificationQuery,
                com.bms.processing.service.notification.NotificationBroadcaster notificationBroadcaster,
                java.time.Clock clock,
                com.bms.processing.config.FeatureFlags featureFlags,
                com.bms.processing.navigation.DeepLinkNavigator deepLinks
        ) {
                this.authenticationContext = authenticationContext;
                this.currentUserService = currentUserService;

                // 10162026 remember who is signed in (assignee picker, notification addressing)
                userDirectoryService.recordCurrentUser();

                visibleEntries = NavigationAccess.entriesFor(NavigationAccess.Principals.of(currentUserService), featureFlags.protocolRulesEnabled());

                setPrimarySection(Section.DRAWER);
                addDrawerContent();

                // 10162026 top bar: drawer toggle (small screens) and the notification bell
                com.vaadin.flow.component.applayout.DrawerToggle toggle = new com.vaadin.flow.component.applayout.DrawerToggle();
                toggle.setAriaLabel("Menu");

                // keyboard users can jump past the menu to the page
                com.vaadin.flow.component.html.Anchor skip = new com.vaadin.flow.component.html.Anchor("#main-content", "Skip to main content");
                skip.addClassName("skip-link");
                skip.setId("skip-link");
                skip.setRouterIgnore(true);
                // a relative #hash would resolve against the page's base address and reload the app: move focus instead
                skip.getElement().setAttribute("onclick", "event.preventDefault();var m=document.getElementById('main-content');if(m){m.focus();}");

                Div spacer = new Div();
                spacer.getStyle().set("flex", "1");
                Div bellHolder = new Div(
                        new com.bms.processing.components.ThemeSwitch(),
                        new com.bms.processing.components.NotificationBell(notificationQuery, notificationBroadcaster, currentUserService, clock, deepLinks));
                bellHolder.getStyle().set("padding-right", "1rem").set("display", "flex").set("align-items", "center").set("gap", "0.25rem");
                addToNavbar(true, skip, toggle, spacer, bellHolder);
        //commenting below out since it is kind of redudant, can do something with it later
        //addHeaderContent();
    }

    /** The page the router put in the content area is the main landmark, and the target of the skip link. */
    @Override
    public void afterNavigation(com.vaadin.flow.router.AfterNavigationEvent event) {
        // a collapsed section that holds the page being viewed opens, so the current entry is never hidden
        String path = event.getLocation().getPath();

        sectionItems.forEach((nav, items) -> {
            if (items.stream().anyMatch(item -> isCurrent(item.getPath(), path))) {
                nav.setExpanded(true);
            }
        });

        if (getContent() != null) {
            getContent().getElement().setAttribute("id", "main-content");
            getContent().getElement().setAttribute("role", "main");
            getContent().getElement().setAttribute("tabindex", "-1");
        }
    }

    //universal formatting for H2, didnt like vaadin default 7062026
    // 10192026 size, spacing and colour now live in the theme (.prism-page-title); pages use components.ui.PageHeader
    public static H2 pageTitle(String text) {
        H2 title = new H2(text);
        title.addClassName("prism-page-title");
        return title;
    }

    private void addHeaderContent() {
        Header header = new Header();
        header.addClassNames(
                LumoUtility.Display.FLEX,
                LumoUtility.AlignItems.CENTER,
                LumoUtility.Padding.MEDIUM,
                LumoUtility.BoxSizing.BORDER
        );

        Span title = new Span("Prism Dashboard");
        title.addClassNames(LumoUtility.FontSize.XLARGE, LumoUtility.FontWeight.SEMIBOLD);

        header.add(title);
        addToNavbar(header);
    }

    private void addDrawerContent() {
        //image should be found in ...prism-dashboard\src\main\resources\META-INF\resources\graphics\ as Logo.png
        Image logo = new Image("graphics/Logo.png", "NO IMAGE FOUND");
            logo.setWidth("64px");
            logo.setHeight("64px");

                H2 appName = new H2("Prism Clinical Imaging");
                appName.getStyle()
                        .set("margin", "0")
                        .set("font-size", "1.15rem")
                        .set("font-weight", "700")
                        .set("color", "#ffffff");

            HorizontalLayout branding = new HorizontalLayout(
                    logo,
                    appName
            );

            branding.setAlignItems(Alignment.CENTER);
            branding.setSpacing(true);
            branding.getStyle()
                    .set("padding", "1rem")
                    .set("border-bottom", "1px solid rgba(125, 255, 245, 0.45)");

        // 10162026 Phase 2.1: three expandable sections. What each account sees is decided in NavigationAccess; hiding an
        // entry never grants or removes access, every page and service enforces its own rule.
        Div navGroups = new Div();

        for (NavigationAccess.Section section : NavigationAccess.Section.values()) {
            List<NavigationAccess.Entry> entries = visibleEntries.stream().filter(e -> e.section() == section).toList();

            if (entries.isEmpty()) {
                continue;
            }

            SideNav nav = group(section.label());
            nav.setExpanded(section.expandedByDefault());
            List<SideNavItem> items = new ArrayList<>();

            for (NavigationAccess.Entry entry : entries) {
                SideNavItem item = new SideNavItem(entry.label(), entry.view(), new Icon(entry.icon()));
                item.addClassName("prism-nav-item");
                nav.addItem(item);
                items.add(item);
            }

            sectionItems.put(nav, items);
            navGroups.add(nav);
        }

        navGroups.getElement().setAttribute("role", "navigation");
        navGroups.getElement().setAttribute("aria-label", "Main menu");

        Scroller scroller = new Scroller(navGroups);
        scroller.setSizeFull();

        //all things keycloak user card
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

                String displayName = "Unknown User";
                String email = "";
                String initials = "??";
                UserProfileLabel.Label roleLabel = UserProfileLabel.of(
                        authentication == null ? List.of() : authentication.getAuthorities());

                if (authentication != null && authentication.getPrincipal() instanceof OidcUser oidcUser) {
                        displayName = oidcUser.getFullName() != null
                                ? oidcUser.getFullName()
                                : oidcUser.getPreferredUsername();

                        email = oidcUser.getEmail() != null
                                ? oidcUser.getEmail()
                                : "";

                String[] nameParts = displayName.trim().split("\\s+");

                //replacing the first name initials code with first and last initials
                if (nameParts.length >= 2) {
                        initials =
                                nameParts[0].substring(0, 1).toUpperCase()
                                + nameParts[nameParts.length - 1].substring(0, 1).toUpperCase();
                } else if (!displayName.isBlank()) {
                        initials = displayName.substring(0, 1).toUpperCase();
                } else {
                        initials = "??";
                }
        }

        // 10202026 the profile plate: avatar, name and a human-readable role, and Logout. Every colour, size and state is in the
        // theme (.prism-profile*), built on the drawer tokens, so it matches the sidebar and never relies on inline styling.
        Div userCard = new Div();
        userCard.addClassName("prism-profile");
        userCard.setId("user-profile");

        Div avatar = new Div();
        avatar.setText(initials);
        avatar.addClassName("prism-profile__avatar");
        avatar.getElement().setAttribute("aria-hidden", "true");

        Span userName = new Span(displayName);
        userName.addClassName("prism-profile__name");
        userName.getElement().setAttribute("title", displayName);

        Span userRole = new Span(roleLabel.text());
        userRole.addClassName("prism-profile__role");
        userRole.setId("user-profile-role");
        userRole.getElement().setAttribute("title", roleLabel.detail());

        Div userText = new Div(userName, userRole);
        userText.addClassName("prism-profile__text");

        Div userTopRow = new Div(avatar, userText);
        userTopRow.addClassName("prism-profile__who");

        Button logoutButton = new Button("Logout", new Icon(VaadinIcon.SIGN_OUT));
        logoutButton.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE);
        logoutButton.addClassName("sidebar-logout-button");
        logoutButton.setId("user-profile-logout");
        logoutButton.addClickListener(event ->
                authenticationContext.logout()
        );

        userCard.add(userTopRow, logoutButton);


        VerticalLayout drawerLayout =
            new VerticalLayout(branding, scroller, userCard);
        drawerLayout.setPadding(false);
        drawerLayout.setSpacing(false);
        drawerLayout.setSizeFull();

        drawerLayout.setDefaultHorizontalComponentAlignment(
                Alignment.CENTER
        );

        addToDrawer(drawerLayout);
    }

    /** One labelled, collapsible group of the menu. */
    private static SideNav group(String label) {
        SideNav nav = new SideNav(label);
        nav.setCollapsible(true);
        nav.getElement().setAttribute("data-group", label);

        return nav;
    }

    /** True when the location is the item's page or one beneath it. The root path matches only the root. */
    static boolean isCurrent(String itemPath, String locationPath) {
        String item = itemPath == null ? "" : itemPath.replaceAll("^/+|/+$", "");
        String location = locationPath == null ? "" : locationPath.replaceAll("^/+|/+$", "");

        return item.isEmpty() ? location.isEmpty() : location.equals(item) || location.startsWith(item + "/");
    }
}
