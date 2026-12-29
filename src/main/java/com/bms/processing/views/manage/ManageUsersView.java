package com.bms.processing.views.manage;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.PageHeader;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.keycloak.AccountSetupResult;
import com.bms.processing.keycloak.AccountSetupResult.Status;
import com.bms.processing.keycloak.AccountSetupResult.StepName;
import com.bms.processing.keycloak.KeycloakAdminException;
import com.bms.processing.keycloak.KeycloakModels.KeycloakGroup;
import com.bms.processing.keycloak.KeycloakModels.KeycloakUser;
import com.bms.processing.keycloak.KeycloakModels.NewUser;
import com.bms.processing.keycloak.KeycloakUserService;
import com.bms.processing.keycloak.Organization;
import com.bms.processing.layouts.MainLayout;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.checkbox.CheckboxGroup;
import com.vaadin.flow.component.checkbox.CheckboxGroupVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.radiobutton.RadioButtonGroup;
import com.vaadin.flow.component.radiobutton.RadioGroupVariant;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.EmailField;
import com.vaadin.flow.component.textfield.PasswordField;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.security.access.AccessDeniedException;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Administrator-only user management backed by the Keycloak Admin API.
 *
 * The browser never receives credentials or tokens; every action goes through {@link KeycloakUserService},
 * which re-checks authorization and the safety rules. After each change the dialog reloads from Keycloak,
 * so what is shown is what Keycloak actually holds, even when an operation failed part-way.
 *
 * 10192026 Create User asks for the organization and the application role up front, and tells the administrator, step by step,
 * what was done (account, sign-in requirements, role, organization, setup email). When the account exists but a step failed the
 * dialog keeps the result on screen and offers "Retry remaining steps" instead of letting the administrator create it a second time.
 */
@PageTitle("Manage Users")
@RolesAllowed({"ADMIN", "SYSTEM_ADMIN"})
@Route(value = "manage/users", layout = MainLayout.class)
public class ManageUsersView extends VerticalLayout {

    private static final int PAGE_SIZE = 100;

    private final KeycloakUserService users;
    private final Grid<KeycloakUser> grid = new Grid<>(KeycloakUser.class, false);
    private final TextField search = new TextField();

    public ManageUsersView(KeycloakUserService users) {
        this.users = users;

        setSizeFull();
        setPadding(true);
        setSpacing(true);

        Button newUser = new Button("+ New User", e -> openCreateDialog());
        newUser.setId("user-new");
        newUser.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        add(PageHeader.of("User Manager").actions(newUser));

        if (!users.isConfigured()) {
            Span notice = new Span(
                    "User management is not configured. Set the Keycloak admin service-account credentials "
                            + "(prism.keycloak.admin.client-secret) and restart. See docs/DEPLOYMENT_SECURITY_CHECKLIST.md."
            );
            notice.getStyle()
                    .set("color", "var(--lumo-error-text-color)")
                    .set("font-weight", "600");
            newUser.setEnabled(false);
            add(notice);
            return;
        }

        search.setPlaceholder("Search by username, name or email...");
        search.setClearButtonVisible(true);
        search.setWidth("520px");
        search.setValueChangeMode(ValueChangeMode.LAZY);
        search.setValueChangeTimeout(400);
        search.addValueChangeListener(e -> refresh());

        configureGrid();
        add(search, grid);
        expand(grid);

        refresh();
    }

    private void configureGrid() {
        grid.setSizeFull();
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES);

        grid.addColumn(KeycloakUser::username).setHeader("Username").setAutoWidth(true);
        grid.addColumn(KeycloakUser::displayName).setHeader("Name").setAutoWidth(true);
        grid.addColumn(KeycloakUser::email).setHeader("Email").setAutoWidth(true);
        grid.addComponentColumn(user -> {
            Span badge = new Span(user.isEnabled() ? "Enabled" : "Disabled");
            badge.getElement().getThemeList().add(user.isEnabled() ? "badge success" : "badge error");
            return badge;
        }).setHeader("Status").setAutoWidth(true);

        grid.addItemClickListener(e -> openDetail(e.getItem().id()));
    }

    private void refresh() {
        guarded(() -> grid.setItems(users.search(search.getValue(), 0, PAGE_SIZE)), null);
    }

    // ---------------------------------------------------------------- create

    private void openCreateDialog() {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("New User");
        dialog.setWidth("540px");
        dialog.setCloseOnOutsideClick(false);

        TextField username = new TextField("Username");
        username.setId("user-username");
        EmailField email = new EmailField("Email");
        email.setId("user-email");
        TextField firstName = new TextField("First name");
        firstName.setId("user-first");
        TextField lastName = new TextField("Last name");
        lastName.setId("user-last");
        for (var field : List.of(username, email, firstName, lastName)) {
            field.setWidthFull();
            field.setRequiredIndicatorVisible(true);
        }

        // exactly one organization, chosen on purpose: there is no default and no "none"
        RadioButtonGroup<Organization> organization = new RadioButtonGroup<>("Organization");
        organization.setId("user-org");
        organization.setItems(users.assignableOrganizations());
        organization.setItemLabelGenerator(Organization::label);
        organization.setRequiredIndicatorVisible(true);
        organization.addThemeVariants(RadioGroupVariant.LUMO_VERTICAL);
        organization.setHelperText("Exactly one. Recorded as the Keycloak group /PRISM or /BMS.");

        Select<String> role = new Select<>();
        role.setId("user-role");
        role.setLabel("Application role");
        role.setPlaceholder("Choose a role");
        role.setItems(users.assignableRoles());
        role.setRequiredIndicatorVisible(true);
        role.setWidthFull();

        // email onboarding stays available, but it is something an administrator asks for: the box starts unticked
        Checkbox sendEmail = new Checkbox("Email the user a link to set their password");
        sendEmail.setId("user-send-email");
        sendEmail.setValue(false);

        // a temporary password: system administrators only, the same service method as "Set Temporary Password", no email involved
        boolean mayPassword = users.canSetTemporaryPasswords();
        PasswordField tempPassword = new PasswordField("Temporary password (optional)");
        tempPassword.setId("user-temp-password");
        tempPassword.setWidthFull();
        tempPassword.setAutocomplete(com.vaadin.flow.component.textfield.Autocomplete.NEW_PASSWORD);
        tempPassword.setHelperText("The person must choose a new password at first sign-in. No email is sent.");
        PasswordField tempConfirm = new PasswordField("Confirm temporary password");
        tempConfirm.setId("user-temp-password-confirm");
        tempConfirm.setWidthFull();
        tempConfirm.setAutocomplete(com.vaadin.flow.component.textfield.Autocomplete.NEW_PASSWORD);
        tempPassword.setVisible(mayPassword);
        tempConfirm.setVisible(mayPassword);
        dialog.addOpenedChangeListener(e -> {
            if (!e.isOpened()) {
                tempPassword.clear();
                tempConfirm.clear();
            }
        });

        Span note = new Span();
        note.setId("user-email-note");
        note.getStyle().set("font-size", "0.85rem").set("color", "var(--prism-text-muted, var(--lumo-secondary-text-color))");

        Runnable explain = () -> note.setText(sendEmail.getValue()
                ? "Keycloak emails the person a secure link to choose their password."
                : "No email is sent.");
        sendEmail.addValueChangeListener(e -> explain.run());
        explain.run();

        Button create = new Button("Create");
        create.setId("user-create");
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        create.addClickListener(e -> {
            organization.setInvalid(false);
            role.setInvalid(false);
            boolean complete = true;

            if (organization.isEmpty()) {
                organization.setErrorMessage("Choose PRISM or BMS.");
                organization.setInvalid(true);
                complete = false;
            }

            if (role.isEmpty()) {
                role.setErrorMessage("Choose an application role.");
                role.setInvalid(true);
                complete = false;
            }

            if (!tempConfirm.getValue().equals(tempPassword.getValue())) {
                tempConfirm.setErrorMessage("The two passwords do not match.");
                tempConfirm.setInvalid(true);
                complete = false;
            }

            if (!complete) {
                return;
            }

            // one request at a time: a second click on a slow Keycloak would otherwise try to create the same account again
            create.setEnabled(false);

            try {
                AccountSetupResult result = users.createUser(
                        new NewUser(username.getValue(), email.getValue(), firstName.getValue(), lastName.getValue()),
                        organization.getValue(),
                        Set.of(role.getValue()),
                        sendEmail.getValue(),
                        tempPassword.getValue()
                );

                refresh(); // the account exists now, whether or not every step worked
                showResult(dialog, result, organization.getValue(), role.getValue(), sendEmail.getValue());
            } catch (KeycloakAdminException | AccessDeniedException ex) {
                create.setEnabled(true);
                error(messageOf(ex));
            } finally {
                // the password is not kept: the fields are emptied whatever happened
                tempPassword.clear();
                tempConfirm.clear();
            }
        });

        VerticalLayout content = new VerticalLayout(username, email, firstName, lastName, organization, role, tempPassword, tempConfirm,
                sendEmail, note);
        content.setPadding(false);
        dialog.add(content);
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), create);
        dialog.open();
    }

    /** What happened to each part of the setup, and what to do about the parts that did not work. */
    private void showResult(Dialog dialog, AccountSetupResult result, Organization organization, String role, boolean sendEmail) {
        dialog.removeAll();
        dialog.getFooter().removeAll();
        dialog.setHeaderTitle(result.complete() ? "Account created" : "Account created, setup incomplete");

        Div steps = new Div();
        steps.setId("user-setup-result");
        steps.getStyle().set("display", "flex").set("flex-direction", "column").set("gap", "0.6rem");

        Span lead = new Span(result.complete()
                ? "'" + result.username() + "' is ready."
                : "'" + result.username() + "' exists in Keycloak. Do not create it again: fix what failed, then retry the remaining steps.");
        lead.getStyle().set("font-weight", "600");
        steps.add(lead);

        result.steps().forEach(step -> {
            Span label = new Span(step.name().label());
            label.getStyle().set("font-weight", "600").set("min-width", "9rem");

            Span badge = switch (step.status()) {
                case DONE -> Badges.of("Done", Tone.SUCCESS);
                case FAILED -> Badges.of("Failed", Tone.ERROR);
                case HELD -> Badges.of("Waiting", Tone.WARNING);
                case SKIPPED -> Badges.of("Not needed", Tone.NEUTRAL);
            };
            Span message = new Span(step.message());

            HorizontalLayout row = new HorizontalLayout(label, badge, message);
            row.setAlignItems(Alignment.BASELINE);
            row.getStyle().set("flex-wrap", "wrap");
            row.getElement().setAttribute("data-step", step.name().name());
            row.getElement().setAttribute("data-status", step.status().name());
            steps.add(row);
        });

        dialog.add(steps);

        Button close = new Button("Close", e -> dialog.close());
        Button open = new Button("Open account", e -> {
            dialog.close();
            openDetail(result.userId());
        });
        open.setId("user-open");
        dialog.getFooter().add(close, open);

        if (result.partial()) {
            Button retry = new Button("Retry remaining steps");
            retry.setId("user-retry");
            retry.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
            retry.addClickListener(e -> {
                retry.setEnabled(false);

                try {
                    // the email is only sent again when it has not gone out yet
                    AccountSetupResult next = users.completeSetup(
                            result.userId(), organization, Set.of(role),
                            sendEmail && result.status(StepName.EMAIL) != Status.DONE);

                    refresh();
                    showResult(dialog, next, organization, role, sendEmail);
                } catch (KeycloakAdminException | AccessDeniedException ex) {
                    retry.setEnabled(true);
                    error(messageOf(ex));
                }
            });
            dialog.getFooter().add(retry);
        }
    }

    /** A temporary password for an existing account. Typed twice, shown only on request (the reveal button), never kept. */
    private void openTemporaryPasswordDialog(KeycloakUser user) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Set Temporary Password");
        dialog.setWidth("460px");
        dialog.setCloseOnOutsideClick(false);

        Span who = new Span("Account: " + user.username());
        who.getStyle().set("font-weight", "600");

        PasswordField password = new PasswordField("Temporary password");
        password.setId("user-pw-new");
        password.setWidthFull();
        password.setRequiredIndicatorVisible(true);
        password.setAutocomplete(com.vaadin.flow.component.textfield.Autocomplete.NEW_PASSWORD);
        password.setHelperText("At least 8 characters. The realm's password policy also applies.");

        PasswordField confirm = new PasswordField("Confirm temporary password");
        confirm.setId("user-pw-confirm");
        confirm.setWidthFull();
        confirm.setRequiredIndicatorVisible(true);
        confirm.setAutocomplete(com.vaadin.flow.component.textfield.Autocomplete.NEW_PASSWORD);

        Span note = new Span("The person must choose a new password at their next sign-in. No email is sent. "
                + "Existing passwords are never shown.");
        note.getStyle().set("font-size", "0.85rem").set("color", "var(--prism-text-muted, var(--lumo-secondary-text-color))");

        Button set = new Button("Set temporary password");
        set.setId("user-pw-set");
        set.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        set.addClickListener(e -> {
            password.setInvalid(false);
            confirm.setInvalid(false);

            if (password.getValue().isBlank()) {
                password.setErrorMessage("Enter a temporary password.");
                password.setInvalid(true);
                return;
            }

            if (!password.getValue().equals(confirm.getValue())) {
                confirm.setErrorMessage("The two passwords do not match.");
                confirm.setInvalid(true);
                return;
            }

            set.setEnabled(false);

            try {
                users.setTemporaryPassword(user.id(), password.getValue());
                UiFormat.success("Temporary password set for " + user.username() + ". They must choose a new one at next sign-in.");
                dialog.close();
            } catch (KeycloakAdminException | AccessDeniedException ex) {
                set.setEnabled(true);
                error(messageOf(ex));
            } finally {
                password.clear();
                confirm.clear();
            }
        });

        dialog.addOpenedChangeListener(e -> {
            if (!e.isOpened()) {
                password.clear();
                confirm.clear();
            }
        });

        VerticalLayout content = new VerticalLayout(who, password, confirm, note);
        content.setPadding(false);
        dialog.add(content);
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), set);
        dialog.open();
    }

    // ---------------------------------------------------------------- detail

    private void openDetail(String userId) {
        Dialog dialog = new Dialog();
        dialog.setWidth("680px");
        dialog.addOpenedChangeListener(e -> {
            if (!e.isOpened()) {
                refresh();
            }
        });

        renderDetail(dialog, userId);
        dialog.open();
    }

    /** Rebuilds the dialog from Keycloak's current state. */
    private void renderDetail(Dialog dialog, String userId) {
        dialog.removeAll();
        dialog.getFooter().removeAll();

        KeycloakUserService.UserDetails details;
        List<KeycloakGroup> allGroups;
        Set<Organization> assignable;

        try {
            details = users.getDetails(userId);
            allGroups = users.listGroups();
            assignable = users.assignableOrganizations();
        } catch (KeycloakAdminException | AccessDeniedException ex) {
            dialog.setHeaderTitle("User");
            dialog.add(new Span(messageOf(ex)));
            dialog.getFooter().add(new Button("Close", e -> dialog.close()));
            return;
        }

        KeycloakUser user = details.user();
        dialog.setHeaderTitle(user.username());

        Span summary = new Span(user.displayName() + (user.email() == null ? "" : " - " + user.email()));
        summary.getStyle().set("font-weight", "600");

        Span status = new Span(user.isEnabled() ? "Enabled" : "Disabled");
        status.setId("user-status-badge");
        status.getElement().getThemeList().add(user.isEnabled() ? "badge success" : "badge error");

        // whether Keycloak will ask this person to verify their address at sign-in is the first thing to look at when login fails on email
        Span verified = Boolean.TRUE.equals(user.emailVerified())
                ? Badges.of("Email verified", Tone.SUCCESS)
                : Badges.of("Email not verified", Tone.WARNING, "Keycloak may ask this person to verify the address at sign-in, which needs its mail server.");
        verified.setId("user-email-verified");

        Button toggle = new Button(user.isEnabled() ? "Disable account" : "Enable account");
        toggle.setId("user-toggle-enabled");
        if (user.isEnabled()) {
            toggle.addThemeVariants(ButtonVariant.LUMO_ERROR);
        }
        toggle.addClickListener(e -> guarded(() -> {
            users.setEnabled(userId, !user.isEnabled());
            renderDetail(dialog, userId);
        }, user.isEnabled() ? "Account disabled." : "Account enabled."));

        // organization: exactly one, changed with confirmation
        Set<Organization> current = details.organizations();
        Span currentOrg = new Span(describe(current));
        currentOrg.setId("user-org-current");
        currentOrg.getElement().getThemeList().add(current.size() == 1 ? "badge" : "badge error");

        RadioButtonGroup<Organization> orgChoice = new RadioButtonGroup<>("Organization");
        orgChoice.setId("user-org-select");
        orgChoice.setItems(assignable);
        orgChoice.setItemLabelGenerator(Organization::label);
        orgChoice.addThemeVariants(RadioGroupVariant.LUMO_VERTICAL);

        if (current.size() == 1 && assignable.containsAll(current)) {
            orgChoice.setValue(current.iterator().next());
        }

        if (assignable.isEmpty()) {
            orgChoice.setHelperText("Your account is not in an organization it may assign people to.");
        } else if (!assignable.containsAll(current)) {
            orgChoice.setHelperText("This person is in an organization your account may not manage.");
        }

        Button changeOrg = new Button("Change organization");
        changeOrg.setId("user-org-change");
        changeOrg.addClickListener(e -> {
            Organization chosen = orgChoice.getValue();

            if (chosen == null || current.equals(Set.of(chosen))) {
                error(chosen == null ? "Choose the organization first." : "That is already their organization.");
                return;
            }

            confirmOrganizationChange(user, current, chosen, () -> guarded(() -> {
                try {
                    users.changeOrganization(userId, current, chosen);
                } finally {
                    renderDetail(dialog, userId);
                }
            }, "Organization changed."));
        });

        // roles
        CheckboxGroup<String> roles = new CheckboxGroup<>("Application roles");
        roles.setId("user-roles");
        roles.setItems(users.managedRoles());
        roles.setValue(details.roles());
        roles.addThemeVariants(CheckboxGroupVariant.LUMO_VERTICAL);

        Button applyRoles = new Button("Apply role changes");
        applyRoles.setId("user-roles-apply");
        applyRoles.addClickListener(e -> {
            Set<String> wanted = new HashSet<>(roles.getValue());
            guarded(() -> {
                try {
                    for (String role : users.managedRoles()) {
                        boolean has = details.roles().contains(role);
                        if (wanted.contains(role) && !has) {
                            users.grantRole(userId, role);
                        } else if (!wanted.contains(role) && has) {
                            users.revokeRole(userId, role);
                        }
                    }
                } finally {
                    renderDetail(dialog, userId); // always show what Keycloak really holds
                }
            }, "Roles updated.");
        });

        // other groups: the organization groups have their own control above, so they are not offered here
        List<KeycloakGroup> otherGroups = allGroups.stream().filter(g -> !Organization.isOrganizationPath(g.path())).toList();
        CheckboxGroup<KeycloakGroup> groups = new CheckboxGroup<>("Other groups");
        groups.setItems(otherGroups);
        groups.setItemLabelGenerator(KeycloakGroup::path);
        Set<String> memberIds = details.groups().stream().map(KeycloakGroup::id).collect(Collectors.toSet());
        groups.setValue(otherGroups.stream().filter(g -> memberIds.contains(g.id())).collect(Collectors.toSet()));
        groups.addThemeVariants(CheckboxGroupVariant.LUMO_VERTICAL);

        Button applyGroups = new Button("Apply group changes");
        applyGroups.addClickListener(e -> {
            Set<String> wanted = groups.getValue().stream().map(KeycloakGroup::id).collect(Collectors.toSet());
            guarded(() -> {
                try {
                    for (KeycloakGroup group : otherGroups) {
                        boolean has = memberIds.contains(group.id());
                        if (wanted.contains(group.id()) && !has) {
                            users.addToGroup(userId, group.id());
                        } else if (!wanted.contains(group.id()) && has) {
                            users.removeFromGroup(userId, group.id());
                        }
                    }
                } finally {
                    renderDetail(dialog, userId);
                }
            }, "Groups updated.");
        });

        // 10202026 Credentials. The temporary-password action is always on the page: an administrator who may not use it sees it
        // disabled with the reason, instead of a page that looks as if the feature did not exist.
        boolean maySetPassword = users.canSetTemporaryPasswords();
        boolean mayEmailReset = user.isEnabled() && user.email() != null && !user.email().isBlank();

        Button setPassword = new Button("Set Temporary Password", e -> openTemporaryPasswordDialog(user));
        setPassword.setId("user-set-temp-password");
        setPassword.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        setPassword.setEnabled(maySetPassword);

        Button reset = new Button("Send password reset email");
        reset.setId("user-send-reset");
        reset.setEnabled(mayEmailReset);
        reset.addClickListener(e -> guarded(
                () -> users.sendPasswordReset(userId),
                "Password reset email sent."
        ));

        Span passwordNote = new Span(maySetPassword
                ? "Set Temporary Password: you choose the password and tell the person yourself. Nothing is emailed, and they must change it at their next sign-in."
                : "Set Temporary Password is for system administrators. Your account does not have that role, so it is switched off here. Ask a system administrator, or use the reset email.");
        passwordNote.setId("user-password-note");
        passwordNote.addClassName("user-section__note");

        Span emailNote = new Span(mayEmailReset
                ? "Send password reset email: Keycloak emails the person a secure link. It needs a working mail server."
                : "Send password reset email needs an enabled account with an email address.");
        emailNote.setId("user-reset-note");
        emailNote.addClassName("user-section__note");

        VerticalLayout profile = section("user-section-profile", "Profile and organization",
                summary,
                new HorizontalLayout(new Span("Organization:"), currentOrg),
                orgChoice, changeOrg);

        VerticalLayout roleSection = section("user-section-roles", "Application roles", roles, applyRoles);

        if (!otherGroups.isEmpty()) {
            roleSection.add(groups, applyGroups);
        }

        VerticalLayout accountStatus = section("user-section-status", "Account status",
                new HorizontalLayout(status, verified), toggle);

        VerticalLayout credentials = section("user-section-credentials", "Credentials and password management",
                new HorizontalLayout(setPassword, reset), passwordNote, emailNote);

        VerticalLayout actions = section("user-section-actions", "Available administrative actions",
                actionRow("SET_TEMPORARY_PASSWORD", "Set a temporary password", maySetPassword, "System administrators only."),
                actionRow("SEND_RESET_EMAIL", "Send a password reset email", mayEmailReset,
                        user.isEnabled() ? "The account has no email address." : "The account is disabled."),
                actionRow("CHANGE_ORGANIZATION", "Change organization", !assignable.isEmpty(),
                        "Your account may not place people in an organization."),
                actionRow("CHANGE_ROLES", "Change application roles", true, ""),
                actionRow("DISABLE_ENABLE", user.isEnabled() ? "Disable the account" : "Enable the account", true, ""));

        VerticalLayout content = new VerticalLayout(profile, roleSection, accountStatus, credentials, actions);
        content.setPadding(false);
        content.setSpacing(true);
        dialog.add(content);
        dialog.getFooter().add(new Button("Close", e -> dialog.close()));
    }

    /** One titled block of the account page. */
    private static VerticalLayout section(String id, String title, com.vaadin.flow.component.Component... children) {
        com.vaadin.flow.component.html.H4 heading = new com.vaadin.flow.component.html.H4(title);
        heading.addClassName("user-section__title");

        VerticalLayout section = new VerticalLayout(heading);
        section.setId(id);
        section.addClassName("user-section");
        section.setPadding(true);
        section.setSpacing(true);
        section.add(children);

        return section;
    }

    /** A line of the "available actions" summary: what the signed-in administrator can do with this account, and why not when they cannot. */
    private static HorizontalLayout actionRow(String key, String label, boolean available, String whyNot) {
        Span name = new Span(label);
        Span state = available ? Badges.of("Available", Tone.SUCCESS) : Badges.of("Not available", Tone.NEUTRAL, whyNot);
        Span reason = new Span(available ? "" : whyNot);
        reason.addClassName("user-section__note");

        HorizontalLayout row = new HorizontalLayout(name, state, reason);
        row.setAlignItems(Alignment.BASELINE);
        row.getElement().setAttribute("data-action", key);
        row.getElement().setAttribute("data-available", Boolean.toString(available));
        row.getStyle().set("flex-wrap", "wrap");

        return row;
    }

    private static String describe(Set<Organization> organizations) {
        if (organizations.isEmpty()) {
            return "None - needs an organization";
        }

        String names = organizations.stream().map(Organization::label).collect(Collectors.joining(" and "));

        return organizations.size() == 1 ? names : names + " - needs attention, choose one";
    }

    private void confirmOrganizationChange(KeycloakUser user, Set<Organization> current, Organization chosen, Runnable onConfirm) {
        ConfirmDialog confirm = new ConfirmDialog();
        confirm.setId("user-org-confirm");
        confirm.setHeader("Change organization?");
        String from = current.isEmpty() ? "no organization" : current.stream().map(Organization::label).collect(Collectors.joining(" and "));

        confirm.setText("Move '" + user.username() + "' from " + from + " to " + chosen.label() + "? "
                + "They will leave their current organization and join " + chosen.label() + ". The change applies the next time they "
                + "sign in, and it is recorded in the audit log.");
        confirm.setCancelable(true);
        confirm.setConfirmText("Change organization");
        confirm.addConfirmListener(e -> onConfirm.run());
        confirm.open();
    }

    // ---------------------------------------------------------------- errors

    /** Runs an action; failures are shown to the administrator and never leave the UI claiming success. */
    private void guarded(Runnable action, String successMessage) {
        try {
            action.run();

            if (successMessage != null) {
                Notification.show(successMessage, 3000, Notification.Position.MIDDLE);
            }
        } catch (KeycloakAdminException | AccessDeniedException ex) {
            error(messageOf(ex));
        }
    }

    private static void error(String message) {
        Notification.show(message, 6000, Notification.Position.MIDDLE)
                .addThemeVariants(NotificationVariant.LUMO_ERROR);
    }

    private String messageOf(RuntimeException ex) {
        return ex instanceof AccessDeniedException
                ? "You are not authorized to manage users."
                : ex.getMessage();
    }
}
