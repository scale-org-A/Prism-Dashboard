package com.bms.processing.views.manage;

import com.bms.processing.components.SiteDialog;
import com.bms.processing.components.SiteContactDialog;
import com.bms.processing.components.ui.Badges;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.service.SiteService;
import com.bms.processing.service.SiteContactService;
import com.bms.processing.entity.SiteContactEntity;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.Tabs;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.orderedlayout.FlexComponent.JustifyContentMode;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.notification.Notification;

/**
 * Site Manager. 10202026 every colour here comes from the theme (the {@code site-*} classes in the Prism Dashboard theme use
 * its design tokens), so the cards, tabs, badges and fields follow the light and the dark theme; none is set inline.
 */
@PageTitle("Manage Sites")
@PermitAll
@Route(value = "manage/sites", layout = MainLayout.class)
public class ManageSitesView extends VerticalLayout {

    private final SiteService siteService;

    private final Grid<SiteEntity> grid =
            new Grid<>(SiteEntity.class, false);

    private final TextField searchField = new TextField();

    //formatting for site management table
    private final VerticalLayout siteList = new VerticalLayout();
    private final VerticalLayout siteDetails = new VerticalLayout();
    private SiteEntity selectedSite;

    //Site contacts
    private final SiteContactService siteContactService;

    public ManageSitesView(
            SiteService siteService,
            SiteContactService siteContactService
    ){
        this.siteService = siteService;
        this.siteContactService = siteContactService;

        setSizeFull();
        setPadding(true);
        setSpacing(true);

        addClassName("site-manager");

        Button addSiteButton = new Button("+ Add Site");
        addSiteButton.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        addSiteButton.addClickListener(event ->
                new SiteDialog(
                        siteService,
                        site -> {
                            selectedSite = site;
                            refreshSiteList();
                            renderSiteDetails(site);
                        }
                ).open()
        );

        com.bms.processing.components.ui.PageHeader header =
                com.bms.processing.components.ui.PageHeader.of("Site Manager").actions(addSiteButton);

        searchField.setPlaceholder("Search sites...");
        searchField.setAriaLabel("Search sites");
        searchField.setClearButtonVisible(true);
        searchField.setWidthFull();
        searchField.addClassName("site-search");
        // search as you type, like the other filters (the default only searched after leaving the field)
        searchField.setValueChangeMode(com.vaadin.flow.data.value.ValueChangeMode.LAZY);
        searchField.addValueChangeListener(event -> refreshSiteList());

        configureGrid();
        refreshGrid();

        //Expanding grid formatting here, updated 6032026
        HorizontalLayout mainLayout = new HorizontalLayout();
        mainLayout.setWidthFull();
        mainLayout.setHeight("620px");
        mainLayout.setSpacing(true);
        mainLayout.addClassName("site-manager__body");

        Span allSitesLabel = new Span("All Sites");
        allSitesLabel.addClassName("site-manager__label");

        // added some styling to allow for scroll after the massive amounts of sites that have been added - updated 7022026
        VerticalLayout leftPanel = new VerticalLayout(searchField, allSitesLabel, siteList);
        leftPanel.setWidth("320px");
        leftPanel.setMinWidth("300px");
        leftPanel.setMaxWidth("360px");

        siteList.setWidthFull();
        siteList.setHeightFull();
        siteList.setPadding(false);
        siteList.setSpacing(true);
        siteList.addClassName("site-list");

        leftPanel.addClassNames("site-panel", "site-panel--list");
        leftPanel.setPadding(true);
        leftPanel.setSpacing(true);
        leftPanel.setHeightFull();
        leftPanel.expand(siteList);

        siteDetails.setWidthFull();
        siteDetails.setPadding(true);
        siteDetails.setSpacing(true);
        siteDetails.addClassNames("site-panel", "site-panel--details");

        mainLayout.add(leftPanel, siteDetails);
        mainLayout.expand(siteDetails);

        add(header, mainLayout);
        expand(mainLayout);

        refreshSiteList();
    }

    private void configureGrid() {
        grid.setSizeFull();

        grid.addColumn(SiteEntity::getFacilityName)
                .setHeader("Facility Name")
                .setSortable(true)
                .setAutoWidth(true);

        grid.addColumn(site ->
                String.join(", ",
                        java.util.stream.Stream.of(
                                site.getAddressLine1(),
                                site.getCity(),
                                site.getState()
                        )
                        .filter(value -> value != null && !value.isBlank())
                        .toList()
                )
        )
        .setHeader("Location")
        .setAutoWidth(true);

        grid.addColumn(SiteEntity::getTransferMethod)
                .setHeader("Transfer Method")
                .setAutoWidth(true);

        grid.addColumn(site ->
                        Boolean.TRUE.equals(site.getImekaCertified())
                                ? "Yes"
                                : "No"
                )
                .setHeader("IMEKA Certified")
                .setAutoWidth(true);

        grid.addColumn(SiteEntity::getScannerBrand)
                .setHeader("Scanner Brand")
                .setAutoWidth(true);

        grid.addColumn(SiteEntity::getMagnetStrength)
                .setHeader("Magnet Strength")
                .setAutoWidth(true);

        grid.addItemClickListener(event ->
                com.vaadin.flow.component.notification.Notification.show(
                        "Site edit dialog coming next.",
                        3000,
                        com.vaadin.flow.component.notification.Notification.Position.BOTTOM_END
                )
        );
    }

    private void refreshGrid() {
        String filter = searchField.getValue() == null
                ? ""
                : searchField.getValue().trim().toLowerCase();

        grid.setItems(
                siteService.getAllSites().stream()
                        .filter(site ->
                                filter.isEmpty()
                                        || contains(site.getFacilityName(), filter)
                                        || contains(site.getAddressLine1(), filter)
                                        || contains(site.getAddressLine2(), filter)
                                        || contains(site.getCity(), filter)
                                        || contains(site.getState(), filter)
                                        || contains(site.getZipCode(), filter)
                                        || contains(site.getTransferMethod(), filter)
                                        || contains(site.getScannerBrand(), filter)
                                        || contains(site.getMagnetStrength(), filter)
                        )
                        .toList()
        );
    }

    private boolean contains(String value, String filter) {
        return value != null && value.toLowerCase().contains(filter);
    }

    //
    private void refreshSiteList() {
        siteList.removeAll();

        String filter = searchField.getValue() == null
                ? ""
                : searchField.getValue().trim().toLowerCase();

        siteService.getAllSites().stream()
                .filter(site ->
                        filter.isEmpty()
                                || contains(site.getFacilityName(), filter)
                                || contains(site.getAddressLine1(), filter)
                                || contains(site.getAddressLine2(), filter)
                                || contains(site.getCity(), filter)
                                || contains(site.getState(), filter)
                                || contains(site.getZipCode(), filter)
                                || contains(site.getTransferMethod(), filter)
                                || contains(site.getScannerBrand(), filter)
                                || contains(site.getMagnetStrength(), filter)
                )
                .forEach(site -> {
                    //Changing button style for site list, didn't like the "button" look, wanted a seemless list look 6042026
                    Component siteCard = buildSiteListCard(site);

                    Runnable select = () -> {
                        selectedSite = site;
                        refreshSiteList();
                        renderSiteDetails(site);
                    };

                    siteCard.getElement().addEventListener("click", event -> select.run());
                    // reachable and usable from the keyboard as well
                    siteCard.getElement().addEventListener("keydown", event -> select.run())
                            .setFilter("event.key === 'Enter' || event.key === ' '");

                    siteList.add(siteCard);
                });

        if (siteList.getComponentCount() == 0) {
            Div empty = new Div(new Span(filter.isEmpty() ? "No sites yet." : "No sites match your search."));
            empty.addClassName("site-empty");
            siteList.add(empty);
        }

        if (selectedSite == null && !siteService.getAllSites().isEmpty()) {
            SiteEntity firstSite = siteService.getAllSites().get(0);
            selectedSite = firstSite;
            renderSiteDetails(firstSite);
        }
    }

    private Component buildSiteListCard(SiteEntity site) {
        boolean selected = selectedSite != null
                && selectedSite.getId() != null
                && selectedSite.getId().equals(site.getId());

        boolean active = !Boolean.FALSE.equals(site.getActive());

        Div card = new Div();
        card.addClassName("site-card");
        card.addClassName(selected ? "site-card--selected" : "site-card--idle");
        card.getElement().setAttribute("role", "button");
        card.getElement().setAttribute("tabindex", "0");
        card.getElement().setAttribute("aria-pressed", String.valueOf(selected));

        Span name = new Span(site.getFacilityName() == null ? "Unnamed Site" : site.getFacilityName());
        name.addClassName("site-card__name");

        Div topRow = new Div(name, activeBadge(active));
        topRow.addClassName("site-card__top");

        Span location = new Span(buildLocation(site));
        location.addClassName("site-card__location");

        Span transfer = new Span(site.getTransferMethod() == null || site.getTransferMethod().isBlank()
                ? "Transfer method not set"
                : site.getTransferMethod());
        transfer.addClassName("site-card__transfer");

        card.add(topRow, location, transfer);

        return card;
    }

    /** Active / Inactive as a theme badge, so both themes keep its contrast. */
    private static Span activeBadge(boolean active) {
        Span badge = Badges.of(active ? "ACTIVE" : "INACTIVE", active ? Badges.Tone.SUCCESS : Badges.Tone.NEUTRAL);
        badge.addClassName("site-badge");

        return badge;
    }

    private String buildLocation(SiteEntity site) {
        String city = site.getCity();
        String state = site.getState();

        if (city == null || city.isBlank()) {
            return "Location not set";
        }

        if (state == null || state.isBlank()) {
            return city;
        }

        return city + ", " + state;
    }

    private void renderSiteDetails(SiteEntity site) {
        siteDetails.removeAll();

        if (site == null) {
            Div empty = new Div(new Span("Select a site to view details."));
            empty.addClassName("site-empty");
            siteDetails.add(empty);
            return;
        }

        H2 siteTitle = new H2(site.getFacilityName());
        siteTitle.addClassName("site-title");

        Button editButton = new Button("Edit Site");
        editButton.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        editButton.addClickListener(event ->
                new SiteDialog(
                        siteService,
                        site,
                        savedSite -> {
                            selectedSite = savedSite;
                            refreshSiteList();
                            renderSiteDetails(savedSite);
                        }
                ).open()
        );

        Button archiveButton = new Button("Archive Site");
        archiveButton.addThemeVariants(ButtonVariant.LUMO_ERROR);
        archiveButton.addClickListener(event -> {
            site.setActive(false);
            SiteEntity saved = siteService.save(site);
            selectedSite = saved;
            refreshSiteList();
            renderSiteDetails(saved);
        });

        boolean active = !Boolean.FALSE.equals(site.getActive());

        HorizontalLayout titleGroup = new HorizontalLayout(siteTitle, activeBadge(active));
        titleGroup.setAlignItems(Alignment.CENTER);

        HorizontalLayout actionGroup = new HorizontalLayout(editButton, archiveButton);
        actionGroup.setSpacing(true);

        HorizontalLayout headerRow = new HorizontalLayout(titleGroup, actionGroup);
        headerRow.setWidthFull();
        headerRow.setAlignItems(Alignment.CENTER);
        headerRow.setJustifyContentMode(JustifyContentMode.BETWEEN);

        //notes tab details
        Tab overviewTab = new Tab("Overview");
        Tab contactsTab = new Tab("Contacts");
        Tab notesTab = new Tab("Notes");

        Tabs tabs = new Tabs(
                overviewTab,
                contactsTab,
                notesTab
        );

        tabs.addClassName("site-tabs");

        Div tabContent = new Div();
        tabContent.setWidthFull();

        tabs.addSelectedChangeListener(event -> {
            tabContent.removeAll();

            if (event.getSelectedTab() == overviewTab) {
                tabContent.add(buildOverviewContent(site));
            } else if (event.getSelectedTab() == contactsTab) {
                tabContent.add(buildContactsContent(site));
            } else {
                tabContent.add(buildNotesContent(site));
            }
        });

        tabContent.add(buildOverviewContent(site));

        siteDetails.add(headerRow, tabs, tabContent);
    }

    //Moving overview card
    private Component buildOverviewContent(SiteEntity site) {
        Div cardRow = new Div();
        cardRow.addClassName("site-overview");
        cardRow.setWidthFull();

        cardRow.add(
                buildInfoCard(
                        "Facility Information",
                        "Facility Name", site.getFacilityName(),
                        "Address", site.getAddressLine1(),
                        "City", site.getCity(),
                        "State", site.getState(),
                        "ZIP", site.getZipCode()
                ),
                buildInfoCard(
                        "Scanner Information",
                        "Vendor", site.getScannerBrand(),
                        "Magnet Strength", site.getMagnetStrength(),
                        "IMEKA Certified", Boolean.TRUE.equals(site.getImekaCertified()) ? "Yes" : "No"
                ),
                buildInfoCard(
                        "Transfer Information",
                        "Transfer Method", site.getTransferMethod()
                ),
                buildInfoCard(
                        "Status / Dates",
                        "Status", Boolean.FALSE.equals(site.getActive()) ? "Inactive" : "Active",
                        "Date Added", "-",
                        "Last Updated", "-"
                )
        );

        return cardRow;
    }

    private Component buildInfoCard(
            String title,
            String... labelValues
    ) {
        Div card = new Div();
        card.addClassName("site-info-card");

        Span titleSpan = new Span(title);
        titleSpan.addClassName("site-info-card__title");

        card.add(titleSpan);

        for (int i = 0; i < labelValues.length; i += 2) {
            String label = labelValues[i];
            String value = i + 1 < labelValues.length ? labelValues[i + 1] : "";

            Div row = new Div();
            row.addClassName("site-info-row");

            Span labelSpan = new Span(label);
            labelSpan.addClassName("site-info-row__label");

            Span valueSpan = new Span(value == null || value.isBlank() ? "-" : value);
            valueSpan.addClassName("site-info-row__value");

            row.add(labelSpan, valueSpan);
            card.add(row);
        }

        return card;
    }

    //Notes response and save feedback
    private Component buildNotesContent(SiteEntity site) {
        VerticalLayout wrapper = new VerticalLayout();
        wrapper.setPadding(false);
        wrapper.setSpacing(true);
        wrapper.setWidthFull();

        TextArea notesArea = new TextArea("Site Notes");

        notesArea.addClassName("site-notes");
        notesArea.setPlaceholder("No notes yet. Add anything the team should know about this site.");
        notesArea.setWidthFull();
        notesArea.setMinHeight("220px");
        notesArea.setValue(site.getNotes() == null ? "" : site.getNotes());

        Button saveNotesButton = new Button("Save Notes");
        saveNotesButton.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        saveNotesButton.addClickListener(event -> {
            site.setNotes(notesArea.getValue());
            SiteEntity saved = siteService.save(site);
            selectedSite = saved;
            Notification.show("Site notes saved.", 2500, Notification.Position.BOTTOM_END);
        });

        wrapper.add(notesArea, saveNotesButton);
        return wrapper;
    }

    //Contact information for sites
    private Component buildContactsContent(SiteEntity site) {

        VerticalLayout wrapper = new VerticalLayout();
        wrapper.setPadding(false);
        wrapper.setSpacing(true);
        wrapper.setWidthFull();

        Button addContactButton = new Button("+ Add Contact");

        addContactButton.addClickListener(event ->
                new SiteContactDialog(
                        siteContactService,
                        site,
                        null,
                        savedContact -> {
                            siteDetails.removeAll();
                            renderSiteDetails(site);
                        }
                ).open()
        );

        wrapper.add(addContactButton);

        var contacts = siteContactService.getContactsForSite(site);

        if (contacts.isEmpty()) {
            Div empty = new Div(new Span("No contacts for this site yet."));
            empty.addClassName("site-empty");
            wrapper.add(empty);
        }

        for (SiteContactEntity contact : contacts) {

            Div card = new Div();
            card.addClassName("site-contact-card");

            Span name = new Span(
                    contact.getContactName() == null
                            ? "Unnamed Contact"
                            : contact.getContactName()
            );

            name.addClassName("site-contact-card__name");

            Span title = new Span(
                    contact.getTitle() == null
                            ? "-"
                            : contact.getTitle()
            );

            title.addClassName("site-contact-card__title");

            Span email = new Span(
                    contact.getEmail() == null
                            ? "-"
                            : contact.getEmail()
            );

            Span phone = new Span(
                    contact.getPhone() == null
                            ? "-"
                            : contact.getPhone()
            );

            Button editButton = new Button("Edit");
            editButton.addThemeVariants(ButtonVariant.LUMO_SMALL);

            editButton.addClickListener(event ->
                    new SiteContactDialog(
                            siteContactService,
                            site,
                            contact,
                            savedContact -> {
                                siteDetails.removeAll();
                                renderSiteDetails(site);
                            }
                    ).open()
            );

            Button deleteButton = new Button("Delete");
            deleteButton.addThemeVariants(
                    ButtonVariant.LUMO_SMALL,
                    ButtonVariant.LUMO_ERROR
            );

            deleteButton.addClickListener(event -> {
                siteContactService.delete(contact);
                siteDetails.removeAll();
                renderSiteDetails(site);
            });

            HorizontalLayout buttonRow = new HorizontalLayout(editButton, deleteButton);
            buttonRow.setSpacing(true);

            card.add(name, title, email, phone, buttonRow);

            wrapper.add(card);
        }

        return wrapper;
    }
}
