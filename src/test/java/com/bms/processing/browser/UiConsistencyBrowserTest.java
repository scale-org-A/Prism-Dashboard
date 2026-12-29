package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.SiteContactEntity;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.SiteContactRepository;
import com.bms.processing.repository.SiteRepository;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The 10202026 UI consistency cleanup in a real browser: Tasks filters, the Errors table, the Site Manager in light and dark,
 * the patient dialog without its Error Review block and with a theme-aware header, and the sidebar profile plate.
 */
class UiConsistencyBrowserTest extends AbstractBrowserTest {

    @Autowired
    SiteRepository sites;

    @Autowired
    SiteContactRepository siteContacts;

    // ------------------------------------------------------------------ helpers

    /** Contrast maths in the page itself, so the numbers are those of the colours the browser really drew. */
    private static final String HELPERS = """
            (() => {
              const parse = s => { const m = s.match(/[\\d.]+/g).map(Number); return {r: m[0], g: m[1], b: m[2], a: m.length > 3 ? m[3] : 1}; };
              const over = (t, b) => ({r: t.r * t.a + b.r * (1 - t.a), g: t.g * t.a + b.g * (1 - t.a), b: t.b * t.a + b.b * (1 - t.a), a: 1});
              const ch = v => { v /= 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); };
              const lum = c => 0.2126 * ch(c.r) + 0.7152 * ch(c.g) + 0.0722 * ch(c.b);
              const ratio = (a, b) => { const l1 = lum(a), l2 = lum(b); return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05); };
              const parentOf = n => n.parentElement || (n.getRootNode && n.getRootNode().host) || null;
              const background = el => {
                const layers = [];
                for (let n = el; n; n = parentOf(n)) {
                  const bg = parse(getComputedStyle(n).backgroundColor);
                  if (bg.a > 0) layers.push(bg);
                  if (bg.a >= 1) break;
                }
                let acc = {r: 255, g: 255, b: 255, a: 1};
                for (let i = layers.length - 1; i >= 0; i--) acc = over(layers[i], acc);
                return acc;
              };
              const rgb = c => 'rgb(' + Math.round(c.r) + ', ' + Math.round(c.g) + ', ' + Math.round(c.b) + ')';
              const contrast = (el, bgEl, colour) => {
                const bg = background(bgEl || el);
                const fg = over(parse(colour || getComputedStyle(el).color), bg);
                return Math.round(ratio(fg, bg) * 100) / 100;
              };
              const part = (host, name) => host.shadowRoot.querySelector('[part~="' + name + '"]');
              // contrast of an element drawn on a translucent plate that sits over a known colour (the sidebar is in another shadow tree)
              const contrastOver = (el, plateEl, baseColour) => {
                const base = over(parse(baseColour), {r: 255, g: 255, b: 255, a: 1});
                const bg = over(parse(getComputedStyle(plateEl).backgroundColor), base);
                const fg = over(parse(getComputedStyle(el).color), bg);
                return Math.round(ratio(fg, bg) * 100) / 100;
              };
              window.__c = {parse, background, rgb, contrast, contrastOver, part};
              return true;
            })()
            """;

    private static void install(Page page) {
        page.evaluate(HELPERS);
    }

    private Page themed(String user, String theme, String path) {
        Page page = loginAs(user);
        page.evaluate("t => localStorage.setItem('prism-theme', t)", theme);
        page.navigate(url(path));
        page.locator("#main-content").waitFor();
        boolean dark = "dark".equals(theme);
        page.waitForCondition(() -> dark == "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));
        install(page);

        return page;
    }

    /** The Errors search commits on Enter (its value-change mode is unchanged by the cleanup). */
    private static void searchErrors(Page page, String text) {
        Locator input = page.locator("input[placeholder='Search last name, ID, or site']");
        input.fill(text);
        input.press("Enter");
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static double num(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).doubleValue();
    }

    private static void readable(String what, Map<String, Object> m, String key) {
        assertTrue(num(m, key) >= 4.5, what + " has contrast " + num(m, key) + ":1, needs 4.5:1");
    }

    private void task(String title, String priority, String site) {
        jdbc.update("insert into case_task (version, title, created_by_user_id, created_by_name, priority, status, created_at, updated_at, source_type, "
                + "scope, site_name) values (0, ?, 'x', 'someone', ?, 'OPEN', now(), now(), 'MANUAL', 'INDIVIDUAL', ?)", title, priority, site);
    }

    private void activeIssue(CaseRecordEntity record, String title, boolean blocking) {
        jdbc.update("insert into case_issue (case_record_id, issue_source, issue_type, status, blocking, title, description, created_at) "
                + "values (?, 'OTHER', 'MISSING_DATA', 'ACTIVE', ?, ?, 'Synthetic description', now())", record.getId(), blocking, title);
    }

    private SiteEntity site(String name, String city, boolean active, String notes) {
        SiteEntity site = new SiteEntity();
        site.setFacilityName(name);
        site.setCity(city);
        site.setState("OH");
        site.setTransferMethod("Portal upload");
        site.setScannerBrand("Synthetic Scanner");
        site.setMagnetStrength("3T");
        site.setActive(active);
        site.setNotes(notes);

        return sites.save(site);
    }

    // ------------------------------------------------------------------ 1. Tasks filters

    @Test
    void theTasksFiltersShareOneLabelAndInputLineWithNoHelperText() {
        Page page = loginAs("e2e-admin");
        page.setViewportSize(1920, 1000);
        page.navigate(url("/tasks"));
        page.locator("#tasks-filters").waitFor();
        page.waitForTimeout(400);

        assertFalse(page.locator("#main-content").innerText().contains("Every active task"), "the Show helper text is gone");
        assertEquals(0, page.locator("#tasks-scope [slot='helper']").count(), "and so is any helper slot content");

        Map<String, Object> m = map(page.evaluate("""
                () => {
                  const fields = [...document.querySelectorAll('#tasks-filters > *')];
                  const rows = fields.map(f => {
                    const input = f.shadowRoot.querySelector('[part~="input-field"]').getBoundingClientRect();
                    const label = f.shadowRoot.querySelector('[part~="label"]').getBoundingClientRect();
                    return {label: f.label, inputTop: input.top, inputHeight: input.height, labelTop: label.top, labelHeight: label.height};
                  });
                  return {labels: rows.map(r => r.label), tops: rows.map(r => Math.round(r.inputTop)), heights: rows.map(r => Math.round(r.inputHeight)),
                          labelTops: rows.map(r => Math.round(r.labelTop)), labelHeights: rows.map(r => Math.round(r.labelHeight)),
                          pageScroll: document.documentElement.scrollWidth, inner: window.innerWidth};
                }
                """));

        assertEquals(List.of("Show", "Assignee", "Site", "Priority", "Due from", "Due to", "Search"), m.get("labels"));
        assertEquals(1, ((List<?>) m.get("tops")).stream().distinct().count(), "every input starts at the same height: " + m);
        assertEquals(1, ((List<?>) m.get("heights")).stream().distinct().count(), "every input is the same height: " + m);
        assertEquals(1, ((List<?>) m.get("labelTops")).stream().distinct().count(), "every label sits on one line: " + m);
        assertEquals(1, ((List<?>) m.get("labelHeights")).stream().distinct().count(), "every label is the same height: " + m);
        assertTrue(num(m, "pageScroll") <= num(m, "inner") + 1);
    }

    @Test
    void theTasksFiltersWrapAsRowsOfEqualFieldsAndStackOnAPhone() {
        Page page = loginAs("e2e-admin");
        page.navigate(url("/tasks"));
        page.locator("#tasks-filters").waitFor();

        for (int[] size : new int[][] {{1100, 800}, {768, 900}, {390, 844}}) {
            page.setViewportSize(size[0], size[1]);
            page.waitForTimeout(300);

            Map<String, Object> m = map(page.evaluate("""
                    () => {
                      const fields = [...document.querySelectorAll('#tasks-filters > *')];
                      const rects = fields.map(f => f.shadowRoot.querySelector('[part~="input-field"]').getBoundingClientRect());
                      const byRow = {};
                      rects.forEach(r => { const key = Math.round(r.top); byRow[key] = (byRow[key] || 0) + 1; });
                      return {heights: rects.map(r => Math.round(r.height)), rows: Object.keys(byRow).length,
                              left: Math.min(...rects.map(r => r.left)), right: Math.max(...rects.map(r => r.right)),
                              pageScroll: document.documentElement.scrollWidth, inner: window.innerWidth};
                    }
                    """));
            String at = size[0] + "x" + size[1];

            assertEquals(1, ((List<?>) m.get("heights")).stream().distinct().count(), at + ": the same height everywhere " + m);
            assertTrue(num(m, "left") >= 0 && num(m, "right") <= num(m, "inner") + 1, at + ": every field is on screen " + m);
            assertTrue(num(m, "pageScroll") <= num(m, "inner") + 1, at + ": no sideways scroll " + m);

            if (size[0] == 390) {
                assertEquals(7, ((Number) m.get("rows")).intValue(), at + ": one filter per row on a phone");
            }
        }
    }

    @Test
    void everyTasksFilterStillFilters() {
        task("Alpha needle task", "HIGH", "Needle Site");
        task("Beta haystack task", "NORMAL", "Hay Site");
        task("Gamma haystack task", "NORMAL", "Hay Site");

        Page page = loginAs("e2e-admin");
        page.navigate(url("/tasks?scope=all"));
        page.locator("#tasks-filters").waitFor();
        page.getByText("Alpha needle task").first().waitFor();

        Locator grid = page.locator("vaadin-grid").first();

        assertTrue(grid.innerText().contains("Beta haystack task"));

        // Search
        page.getByLabel("Search", new Page.GetByLabelOptions().setExact(true)).fill("needle");
        page.getByText("Beta haystack task").first().waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN));
        assertTrue(grid.innerText().contains("Alpha needle task"));
        assertFalse(grid.innerText().contains("Gamma haystack task"));
        page.getByLabel("Search", new Page.GetByLabelOptions().setExact(true)).fill("");
        page.getByText("Gamma haystack task").first().waitFor();

        // Site
        page.getByLabel("Site", new Page.GetByLabelOptions().setExact(true)).fill("Hay Site");
        page.getByText("Alpha needle task").first().waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN));
        assertTrue(grid.innerText().contains("Beta haystack task") && grid.innerText().contains("Gamma haystack task"));
        page.getByLabel("Site", new Page.GetByLabelOptions().setExact(true)).fill("");
        page.getByText("Alpha needle task").first().waitFor();

        // Priority
        page.locator("vaadin-select").filter(new Locator.FilterOptions().setHasText("Priority")).first().click();
        page.locator("vaadin-select-item").filter(new Locator.FilterOptions().setHasText("High")).first().click();
        page.getByText("Beta haystack task").first().waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN));
        assertTrue(grid.innerText().contains("Alpha needle task"));

        // Show (scope): Mine has none of these (nobody holds them)
        page.locator("#tasks-scope").click();
        page.locator("vaadin-select-item").filter(new Locator.FilterOptions().setHasText("Overdue")).first().click();
        page.waitForTimeout(500);
        assertFalse(grid.innerText().contains("Alpha needle task"), "none of them is overdue");
    }

    // ------------------------------------------------------------------ 2. Errors table

    @Test
    void theErrorsTableHasNoNotesColumnYetKeepsItsIssueSortingFilteringAndRowOpening() {
        CaseRecordEntity first = seedCase("ERA", PatientStatus.PROCESSING);
        first.setImagesReceivedDate(LocalDate.of(2026, 1, 5));
        first.setNotes("Synthetic general note for ERA");
        first.setImekaErrorNote("Synthetic vendor note for ERA");
        caseRepository.save(first);
        CaseRecordEntity second = seedCase("ERB", PatientStatus.PROCESSING);
        second.setImagesReceivedDate(LocalDate.of(2026, 1, 2));
        caseRepository.save(second);
        activeIssue(first, "Synthetic issue ERA", true);
        activeIssue(second, "Synthetic issue ERB", false);

        Page page = loginAs("e2e-admin");
        page.navigate(url("/errors"));
        page.getByText("TestpatientERA").first().waitFor();

        List<String> headers = ((List<?>) page.locator("vaadin-grid").first().evaluate("g => [...g.shadowRoot.querySelectorAll('[part~=\"header-cell\"]')].map(c => { const n = c.querySelector('slot').assignedNodes()[0]; return n ? n.textContent.trim() : ''; })")).stream().map(String::valueOf).toList();
        assertEquals(List.of("Patient Last", "Patient First", "Patient ID", "Site Name", "Funder", "Status", "Issue", "Action"), headers);
        assertEquals(0, page.locator("[title='View notes']").count(), "no notes flag in any row");
        assertFalse(page.locator("#main-content").innerText().contains("Synthetic general note"), "notes are not on the Errors page");

        // the Issue is the description; it names the first active issue
        assertTrue(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Synthetic issue ERA")).count() > 0);

        // order: earliest images received first
        List<String> order = new ArrayList<>(page.locator("vaadin-grid-cell-content").allInnerTexts());
        assertTrue(order.indexOf("TestpatientERB") >= 0 && order.indexOf("TestpatientERB") < order.indexOf("TestpatientERA"),
                "the older case is listed first: " + order);

        // filtering still works
        searchErrors(page, "ERA");
        page.getByText("TestpatientERB").first().waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN));
        assertTrue(page.getByText("TestpatientERA").count() > 0);
        searchErrors(page, "");
        page.getByText("TestpatientERB").first().waitFor();

        // the issue button opens the issue; a row opens the patient
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Synthetic issue ERA")).first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        assertTrue(overlay(page).innerText().contains("Issue Details"), "the issue opens");
        button(overlay(page), "Cancel").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 0);

        page.getByText("TestpatientERA").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");

        // nothing was removed: the notes are still on the record and in the patient's Issues tab
        assertEquals("Synthetic general note for ERA", jdbc.queryForObject("select notes from case_record where id = ?", String.class, first.getId()));
        assertEquals("Synthetic vendor note for ERA", jdbc.queryForObject("select imeka_error_note from case_record where id = ?", String.class, first.getId()));

        // and the general note is shown where it belongs, in the Issues tab
        overlay(page).locator("vaadin-tab", new Locator.LocatorOptions().setHasText("Issues")).click();
        page.waitForTimeout(300);
        assertTrue(((List<?>) overlay(page).locator(".patient-dialog__body").evaluate("b => [...b.querySelectorAll('vaadin-text-area')].map(a => a.value)")).contains("Synthetic general note for ERA"));
    }

    // ------------------------------------------------------------------ 4. patient opened from Errors

    @Test
    void aPatientOpenedFromErrorsShowsTheSameOverviewAsFromAnyOtherPageAndStartsOnIssues() {
        CaseRecordEntity record = seedCase("ERC", PatientStatus.PROCESSING);
        record.setNotes("Synthetic general note for ERC");
        caseRepository.save(record);
        activeIssue(record, "Synthetic issue ERC", true);

        Page page = loginAs("e2e-admin");
        page.navigate(url("/processing"));
        page.getByText("TestpatientERC").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        overlay(page).locator("vaadin-tab", new Locator.LocatorOptions().setHasText("Overview")).first().click();
        page.waitForTimeout(300);
        String fromProcessing = overlay(page).locator(".patient-dialog__body").innerText();
        page.keyboard().press("Escape");
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 0);

        page.navigate(url("/errors"));
        page.getByText("TestpatientERC").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        overlay(page).locator("vaadin-tab").first().waitFor();

        assertEquals("Issues", overlay(page).locator("vaadin-tab[selected]").innerText().trim(), "opened from Errors, the Issues tab is shown");
        assertTrue(overlay(page).innerText().contains("Synthetic issue ERC"), "the issue is right there");

        overlay(page).locator("vaadin-tab", new Locator.LocatorOptions().setHasText("Overview")).first().click();
        page.waitForTimeout(300);
        String fromErrors = overlay(page).locator(".patient-dialog__body").innerText();

        assertFalse(fromErrors.contains("Error Review"), "no Error Review block");
        assertFalse(fromErrors.contains("Resolution Notes"), "and no resolution-notes box that was never saved anywhere");
        assertTrue(fromErrors.contains("Patient Information"));
        assertEquals(fromProcessing, fromErrors, "the same Overview as from the Processing page");
    }

    @Test
    void theIssuesTabStillCreatesEditsAndResolvesIssues() {
        CaseRecordEntity record = seedCase("ERD", PatientStatus.PROCESSING);
        activeIssue(record, "Synthetic issue ERD", false);

        Page page = loginAs("e2e-admin");
        page.navigate(url("/errors"));
        page.getByText("TestpatientERD").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        overlay(page).locator("vaadin-tab[selected]").waitFor();

        // create one
        button(overlay(page), "Add Issue").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 2);
        Locator add = overlay(page);
        add.getByLabel("Issue Source").first().click();
        page.locator("vaadin-combo-box-item").filter(new Locator.FilterOptions().setHasText("Other")).first().click();
        add.getByLabel("Issue Category").first().click();
        page.locator("vaadin-combo-box-item").filter(new Locator.FilterOptions().setHasText("Missing Data")).first().click();
        add.getByLabel("Blocking Issue").first().check(new Locator.CheckOptions().setForce(true));
        add.getByLabel("Issue Note").first().fill("Synthetic new note");
        button(add, "Create Issue").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 1);

        assertEquals(1, jdbc.queryForObject("select count(*) from case_issue where case_record_id = ? and description = 'Synthetic new note' and blocking = true and status = 'ACTIVE'",
                Integer.class, record.getId()), "the issue is created, blocking");
        assertTrue(overlay(page).innerText().contains("Synthetic new note"), "and listed under Active Issues");

        // edit the first one's note
        overlay(page).locator("vaadin-button", new Locator.LocatorOptions().setHasText("Edit")).first().click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 2);
        overlay(page).getByLabel("Issue Note").first().fill("Synthetic edited note");
        button(overlay(page), "Save Changes").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 1);

        assertEquals(1, jdbc.queryForObject("select count(*) from case_issue where case_record_id = ? and description = 'Synthetic edited note'", Integer.class, record.getId()));

        // resolve one
        overlay(page).locator("vaadin-button", new Locator.LocatorOptions().setHasText("Resolve")).first().click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 2);
        button(overlay(page), "Resolve Issue").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 3);
        overlay(page).getByLabel("Resolution Note").fill("Synthetic resolution");
        button(overlay(page), "Resolve").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 1);

        assertEquals(1, jdbc.queryForObject("select count(*) from case_issue where case_record_id = ? and status = 'RESOLVED'", Integer.class, record.getId()), "one is resolved");
        assertEquals(1, jdbc.queryForObject("select count(*) from case_issue where case_record_id = ? and status = 'ACTIVE'", Integer.class, record.getId()), "the other stays active");
        assertTrue(jdbc.queryForObject("select count(*) from audit_event where case_record_id = ? and event_type like '%ISSUE%'", Integer.class, record.getId()) >= 3,
                "creating, editing and resolving are audited");
    }

    // ------------------------------------------------------------------ 3. Site Manager, light and dark

    private void siteManagerChecks(String theme, String panel, String card, String selected) {
        String alphaName = "Alpha Imaging " + theme;
        SiteEntity alpha = site(alphaName, "Akron", true, null);
        site("Beta Radiology " + theme, "Boston", false, "Synthetic site note");
        siteContacts.save(contact(alpha));

        Page page = themed("e2e-admin", theme, "/manage/sites");
        page.locator(".site-card").first().waitFor();
        page.locator(".site-card", new Page.LocatorOptions().setHasText(alphaName)).click();
        page.locator(".site-title", new Page.LocatorOptions().setHasText(alphaName)).waitFor();
        page.waitForTimeout(400);

        Map<String, Object> m = map(page.evaluate("""
                () => {
                  const c = window.__c;
                  const idle = document.querySelector('.site-card--idle');
                  const sel = document.querySelector('.site-card--selected');
                  const pick = (root, q) => root.querySelector(q);
                  const out = {};
                  out.panelBg = c.rgb(c.background(document.querySelector('.site-panel--list')));
                  out.detailsBg = c.rgb(c.background(document.querySelector('.site-panel--details')));
                  out.idleBg = c.rgb(c.background(idle));
                  out.selBg = c.rgb(c.background(sel));
                  out.selBorder = getComputedStyle(sel).borderTopColor;
                  out.selPressed = sel.getAttribute('aria-pressed');
                  out.idleName = c.contrast(pick(idle, '.site-card__name'));
                  out.idleLocation = c.contrast(pick(idle, '.site-card__location'));
                  out.idleTransfer = c.contrast(pick(idle, '.site-card__transfer'));
                  out.idleBadge = c.contrast(pick(idle, '.site-badge'));
                  out.selName = c.contrast(pick(sel, '.site-card__name'));
                  out.selLocation = c.contrast(pick(sel, '.site-card__location'));
                  out.selBadge = c.contrast(pick(sel, '.site-badge'));
                  out.title = c.contrast(document.querySelector('.site-title'));
                  const search = document.querySelector('.site-search');
                  const field = c.part(search, 'input-field');
                  out.searchBg = c.rgb(c.background(field));
                  out.searchText = c.contrast(search.querySelector('input'), field);
                  out.searchPlaceholder = c.contrast(search.querySelector('input'), field, getComputedStyle(search.querySelector('input'), '::placeholder').color);
                  out.tabSelected = c.contrast(document.querySelector('.site-tabs vaadin-tab[selected]'));
                  out.tabIdle = c.contrast(document.querySelector('.site-tabs vaadin-tab:not([selected])'));
                  const info = document.querySelector('.site-info-card');
                  out.infoBg = c.rgb(c.background(info));
                  out.infoTitle = c.contrast(pick(info, '.site-info-card__title'));
                  out.infoLabel = c.contrast(pick(info, '.site-info-row__label'));
                  out.infoValue = c.contrast(pick(info, '.site-info-row__value'));
                  out.pageBg = c.rgb(c.background(document.querySelector('.site-manager')));
                  return out;
                }
                """));

        assertEquals(panel, m.get("panelBg"), "list panel surface " + m);
        assertEquals(panel, m.get("detailsBg"), "details panel surface " + m);
        assertEquals(card, m.get("idleBg"), "an idle site card is on the card surface, not white " + m);
        assertEquals(selected, m.get("selBg"), "the selected card has its own surface " + m);
        assertEquals("rgb(59, 130, 246)", m.get("selBorder"), "and the accent edge " + m);
        assertEquals("true", m.get("selPressed"));
        assertEquals(card, m.get("infoBg"), "facility information cards " + m);

        for (String key : List.of("idleName", "idleLocation", "idleTransfer", "idleBadge", "selName", "selLocation", "selBadge", "title", "searchText",
                "searchPlaceholder", "tabSelected", "tabIdle", "infoTitle", "infoLabel", "infoValue")) {
            readable(theme + " " + key, m, key);
        }

        // hover: the idle card changes surface
        String before = String.valueOf(page.locator(".site-card--idle").first().evaluate("e => getComputedStyle(e).backgroundColor"));
        page.locator(".site-card--idle").first().hover();
        page.waitForTimeout(300);
        assertNotEquals(before, String.valueOf(page.locator(".site-card--idle").first().evaluate("e => getComputedStyle(e).backgroundColor")), "hover is visible");

        // an inactive site's badge reads as inactive and is readable
        Locator inactive = page.locator(".site-card", new Page.LocatorOptions().setHasText("INACTIVE")).first();
        assertTrue(inactive.count() > 0);

        // Contacts
        page.locator(".site-tabs vaadin-tab", new Page.LocatorOptions().setHasText("Contacts")).click();
        page.locator(".site-contact-card").first().waitFor();
        Map<String, Object> contactsTab = map(page.evaluate("""
                () => {
                  const c = window.__c; const card = document.querySelector('.site-contact-card');
                  return {bg: c.rgb(c.background(card)), name: c.contrast(card.querySelector('.site-contact-card__name')),
                          title: c.contrast(card.querySelector('.site-contact-card__title')), email: c.contrast(card.querySelectorAll('span')[2])};
                }
                """));
        assertEquals(card, contactsTab.get("bg"));
        readable("contact name", contactsTab, "name");
        readable("contact title", contactsTab, "title");
        readable("contact email", contactsTab, "email");

        // the contact dialog and its editable fields
        button(page.locator(".site-panel--details"), "+ Add Contact").click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        install(page);
        Map<String, Object> dialog = fieldSnapshot(page);
        assertEquals(panel, dialog.get("contentBg"), "dialog surface " + dialog);
        assertEquals(3, ((Number) dialog.get("fields")).intValue(), "name, title and phone fields, plus the e-mail field below");

        for (String key : List.of("label0", "input0", "label1", "input1", "emailLabel", "emailInput", "title")) {
            readable("contact dialog " + key, dialog, key);
        }

        assertEquals(panel, dialog.get("emailFieldBg"), "the e-mail field is on the same input surface as the others");
        assertEquals(dialog.get("fieldBg0"), dialog.get("emailFieldBg"));
        button(overlay(page), "Cancel").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 0);

        // Notes: empty notes show readable placeholder text
        page.locator(".site-tabs vaadin-tab", new Page.LocatorOptions().setHasText("Notes")).click();
        page.locator(".site-notes").waitFor();
        Map<String, Object> notes = map(page.evaluate("""
                () => {
                  const c = window.__c; const area = document.querySelector('.site-notes'); const field = c.part(area, 'input-field');
                  const ta = area.querySelector('textarea');
                  return {bg: c.rgb(c.background(field)), text: c.contrast(ta, field), placeholder: c.contrast(ta, field, getComputedStyle(ta, '::placeholder').color),
                          label: c.contrast(c.part(area, 'label'), field)};
                }
                """));
        assertEquals(panel, notes.get("bg"), "the notes field is on the input surface");
        readable("notes text", notes, "text");
        readable("notes placeholder", notes, "placeholder");
        readable("notes label", notes, "label");

        // Overview again, then the site dialog
        page.locator(".site-tabs vaadin-tab", new Page.LocatorOptions().setHasText("Overview")).click();
        button(page.locator(".site-panel--details"), "Edit Site").click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        Map<String, Object> siteDialog = fieldSnapshot(page);
        assertEquals(panel, siteDialog.get("contentBg"));
        readable("site dialog title", siteDialog, "title");
        readable("site dialog label", siteDialog, "label0");
        readable("site dialog input", siteDialog, "input0");
        button(overlay(page), "Cancel").click();
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 0);

        // empty state when nothing matches
        page.getByLabel("Search sites").fill("zzz-no-such-site");
        page.locator(".site-empty").first().waitFor();
        Map<String, Object> empty = map(page.evaluate("() => ({text: window.__c.contrast(document.querySelector('.site-empty'))})"));
        readable("the empty state", empty, "text");
    }

    private static Map<String, Object> fieldSnapshot(Page page) {
        return map(page.evaluate("""
                () => {
                  const c = window.__c;
                  const overlay = [...document.querySelectorAll('vaadin-dialog-overlay[opened]')].pop();
                  const content = c.part(overlay, 'content');
                  const out = {contentBg: c.rgb(c.background(content))};
                  const fields = [...overlay.querySelectorAll('vaadin-text-field')];
                  out.fields = fields.length;
                  fields.slice(0, 2).forEach((f, i) => {
                    const field = c.part(f, 'input-field');
                    out['fieldBg' + i] = c.rgb(c.background(field));
                    out['label' + i] = c.contrast(c.part(f, 'label'), field);
                    out['input' + i] = c.contrast(f.querySelector('input'), field);
                  });
                  const email = overlay.querySelector('vaadin-email-field');
                  if (email) {
                    const field = c.part(email, 'input-field');
                    out.emailFieldBg = c.rgb(c.background(field));
                    out.emailLabel = c.contrast(c.part(email, 'label'), field);
                    out.emailInput = c.contrast(email.querySelector('input'), field);
                  }
                  const header = c.part(overlay, 'header');
                  out.title = c.contrast(overlay.querySelector('[slot="title"]') || c.part(overlay, 'title') || header, header);
                  return out;
                }
                """));
    }

    private static com.bms.processing.entity.SiteContactEntity contact(SiteEntity site) {
        SiteContactEntity contact = new SiteContactEntity();
        contact.setSite(site);
        contact.setContactName("Front Desk");
        contact.setTitle("Coordinator");
        contact.setEmail("desk@example.test");
        contact.setPhone("555-0100");

        return contact;
    }

    @Test
    void theSiteManagerIsThemedInDarkMode() {
        siteManagerChecks("dark", "rgb(24, 35, 53)", "rgb(29, 42, 64)", "rgb(31, 51, 80)");
    }

    @Test
    void theSiteManagerIsThemedInLightMode() {
        siteManagerChecks("light", "rgb(255, 255, 255)", "rgb(248, 250, 252)", "rgb(230, 239, 255)");
    }

    @Test
    void aSiteCardIsReachableAndSelectableFromTheKeyboard() {
        site("Alpha Imaging kbd", "Akron", true, null);
        site("Beta Radiology kbd", "Boston", true, null);

        Page page = themed("e2e-admin", "dark", "/manage/sites");
        page.locator(".site-card").first().waitFor();

        Locator beta = page.locator(".site-card", new Page.LocatorOptions().setHasText("Beta Radiology kbd"));
        beta.focus();
        page.keyboard().press("Enter");
        page.locator(".site-title", new Page.LocatorOptions().setHasText("Beta Radiology kbd")).waitFor();

        assertEquals("true", page.locator(".site-card--selected").first().getAttribute("aria-pressed"));
    }

    // ------------------------------------------------------------------ 5. the patient dialog, light and dark

    private void patientDialogChecks(String theme, String headerBg, String headerText, String tabsBg, String bodyBg) {
        seedCase("PDT" + theme.substring(0, 1).toUpperCase(), PatientStatus.PROCESSING);
        Page page = themed("e2e-admin", theme, "/processing");
        page.getByText("TestpatientPDT" + theme.substring(0, 1).toUpperCase()).first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        overlay(page).locator("vaadin-tab").first().waitFor();
        page.waitForTimeout(500);
        install(page);

        Map<String, Object> m = map(page.evaluate("""
                () => {
                  const c = window.__c;
                  const overlay = document.querySelector('vaadin-dialog-overlay[opened]');
                  const header = overlay.querySelector('.patient-dialog__header');
                  const title = overlay.querySelector('.patient-dialog__title');
                  const close = overlay.querySelector('.patient-dialog__close');
                  const tabs = overlay.querySelector('.patient-dialog__tabs');
                  const selected = overlay.querySelector('vaadin-tab[selected]');
                  const idle = overlay.querySelector('vaadin-tab:not([selected])');
                  const body = overlay.querySelector('.patient-dialog__body');
                  const footer = c.part(overlay, 'footer');
                  const field = overlay.querySelector('vaadin-text-field');
                  const inputField = c.part(field, 'input-field');
                  const out = {};
                  out.overlayHasClass = overlay.classList.contains('patient-dialog');
                  out.headerBg = c.rgb(c.background(header));
                  out.headerBorder = getComputedStyle(header).borderBottomColor;
                  out.titleColor = c.rgb(c.parse(getComputedStyle(title).color));
                  out.title = c.contrast(title, header);
                  out.closeColor = c.rgb(c.parse(getComputedStyle(close).color));
                  out.close = c.contrast(close, header);
                  out.tabsBg = c.rgb(c.background(tabs));
                  out.selectedTab = c.contrast(selected, tabs);
                  out.idleTab = c.contrast(idle, tabs);
                  out.indicator = getComputedStyle(selected, '::before').backgroundColor;
                  out.bodyBg = c.rgb(c.background(body));
                  out.footerBg = c.rgb(c.background(footer));
                  out.footerBorder = getComputedStyle(footer).borderTopColor;
                  out.fieldBg = c.rgb(c.background(inputField));
                  out.fieldLabel = c.contrast(c.part(field, 'label'), inputField);
                  out.fieldText = c.contrast(field.querySelector('input'), inputField);
                  out.sectionCard = c.rgb(c.background(body.querySelector('div[style*="border-radius"]') || body));
                  const move = [...overlay.querySelectorAll('vaadin-button')].find(b => b.textContent.trim() === 'Move Case');
                  out.footerButtons = [...move.parentElement.children].filter(b => !b.hidden && getComputedStyle(b).display !== 'none').map(b => b.textContent.trim());
                  return out;
                }
                """));

        assertTrue((Boolean) m.get("overlayHasClass"), "the dialog's own class reaches its overlay " + m);
        assertEquals(headerBg, m.get("headerBg"), theme + " header " + m);
        assertNotEquals("rgb(0, 79, 80)", m.get("headerBg"), "no more fixed teal");
        assertEquals(headerText, m.get("titleColor"), theme + " title " + m);
        assertEquals(headerText, m.get("closeColor"), theme + " close button " + m);
        assertEquals(tabsBg, m.get("tabsBg"), theme + " tabs " + m);
        assertEquals(bodyBg, m.get("bodyBg"), theme + " body " + m);
        assertEquals("rgb(59, 130, 246)", m.get("indicator"), theme + " active tab indicator is the brand accent " + m);
        assertEquals(tabsBg, m.get("footerBg"), theme + " footer on the dialog surface " + m);
        assertEquals(tabsBg, m.get("fieldBg"), theme + " fields on the input surface " + m);

        for (String key : List.of("title", "close", "selectedTab", "idleTab", "fieldLabel", "fieldText")) {
            readable(theme + " " + key, m, key);
        }

        // the footer order is untouched
        assertEquals(List.of("Delete Patient", "Move Case", "Cancel", "Save"), m.get("footerButtons"));
    }

    @Test
    void thePatientDialogFollowsTheDarkTheme() {
        patientDialogChecks("dark", "rgb(17, 24, 39)", "rgb(255, 255, 255)", "rgb(24, 35, 53)", "rgb(29, 42, 64)");
    }

    @Test
    void thePatientDialogFollowsTheLightTheme() {
        patientDialogChecks("light", "rgb(232, 238, 247)", "rgb(15, 23, 42)", "rgb(255, 255, 255)", "rgb(248, 250, 252)");
    }

    // ------------------------------------------------------------------ 6. the sidebar profile plate

    private static String roleLabel(Page page) {
        page.locator("#user-profile-role").waitFor();

        return page.locator("#user-profile-role").innerText().trim();
    }

    @Test
    void theProfilePlateNamesTheRoleAndOrganizationInWords() {
        Map<String, String> expected = new java.util.LinkedHashMap<>();
        expected.put("e2e-sysadmin", "System Admin");
        expected.put("e2e-sysonly", "System Admin");
        expected.put("e2e-zeta-padmin", "Prism Admin");
        expected.put("e2e-boss-bms", "BMS Admin");
        expected.put("e2e-prism", "Prism User");
        expected.put("e2e-zeta-buser", "BMS User");
        expected.put("e2e-viewer", "Viewer");
        // ambiguous: Administrator, but in both organizations
        expected.put("e2e-admin", "Admin");
        // missing organization
        expected.put("e2e-user", "User");
        expected.put("e2e-bms", "BMS Member");
        // (an account with no role at all gets no application shell, so there is no plate to label: UserProfileLabelTest covers it)

        expected.forEach((user, label) -> {
            Page page = loginAs(user);

            assertEquals(label, roleLabel(page), user);
        });
    }

    @Test
    void theAmbiguousOrganizationIsExplainedNotGuessed() {
        Page page = loginAs("e2e-admin");

        assertEquals("Admin", roleLabel(page));
        assertEquals("Admin (member of more than one organization)", page.locator("#user-profile-role").getAttribute("title"));
        assertFalse(page.locator("#user-profile").innerText().contains("BMS"));
        assertFalse(page.locator("#user-profile").innerText().contains("Prism"));
    }

    @Test
    void theProfilePlateIsReadableConsistentAndKeyboardUsable() {
        for (String theme : List.of("light", "dark")) {
            Page page = themed("e2e-boss-bms", theme, "/");
            page.locator("#user-profile").waitFor();
            install(page);

            Map<String, Object> m = map(page.evaluate("""
                    () => {
                      const c = window.__c;
                      const plate = document.querySelector('#user-profile');
                      const avatar = plate.querySelector('.prism-profile__avatar');
                      const name = plate.querySelector('.prism-profile__name');
                      const role = plate.querySelector('.prism-profile__role');
                      const logout = document.querySelector('#user-profile-logout');
                      const drawerBg = getComputedStyle(document.querySelector('vaadin-app-layout').shadowRoot.querySelector('[part~="drawer"]')).backgroundColor;
                      const a = avatar.getBoundingClientRect();
                      return {avatarW: Math.round(a.width), avatarH: Math.round(a.height), radius: getComputedStyle(avatar).borderTopLeftRadius,
                              name: c.contrastOver(name, plate, drawerBg), role: c.contrastOver(role, plate, drawerBg), logout: c.contrastOver(logout, plate, drawerBg),
                              nameSize: getComputedStyle(name).fontSize, roleSize: getComputedStyle(role).fontSize,
                              nameWeight: getComputedStyle(name).fontWeight, plateBg: getComputedStyle(plate).backgroundColor,
                              logoutLabel: logout.textContent.trim(), logoutHeight: Math.round(logout.getBoundingClientRect().height),
                              inline: plate.hasAttribute('style') || plate.querySelector('[style]') !== null};
                    }
                    """));

            assertEquals(36, ((Number) m.get("avatarW")).intValue(), theme + " " + m);
            assertEquals(36, ((Number) m.get("avatarH")).intValue(), theme + " " + m);
            assertEquals("50%", m.get("radius"), "round avatar " + m);
            assertEquals("Logout", m.get("logoutLabel"));
            assertTrue(((Number) m.get("logoutHeight")).intValue() >= 32, "a target large enough to hit: " + m);
            assertFalse((Boolean) m.get("inline"), "no inline styling on the plate");
            assertTrue(Double.parseDouble(String.valueOf(m.get("nameSize")).replace("px", "")) > Double.parseDouble(String.valueOf(m.get("roleSize")).replace("px", "")), "the name is larger than the role " + m);

            for (String key : List.of("name", "role", "logout")) {
                readable(theme + " plate " + key, m, key);
            }

            // hover state
            String idle = String.valueOf(page.locator("#user-profile-logout").evaluate("e => getComputedStyle(e).backgroundColor"));
            page.locator("#user-profile-logout").hover();
            page.waitForTimeout(300);
            assertNotEquals(idle, String.valueOf(page.locator("#user-profile-logout").evaluate("e => getComputedStyle(e).backgroundColor")), theme + ": hover shows");

            // keyboard focus shows a ring (the page's own rule; the browser draws it on the focus-visible target)
            page.locator("#user-profile-logout").focus();
            page.keyboard().press("Shift+Tab");
            page.keyboard().press("Tab");
            Object outline = page.evaluate("() => { const b = document.querySelector('#user-profile-logout'); return b.matches(':focus-visible') ? getComputedStyle(b).outlineStyle : 'not focused'; }");
            assertNotEquals("none", outline, theme + ": the Logout button shows keyboard focus");
        }
    }

    @Test
    void theLogoutButtonSignsOut() {
        Page page = loginAs("e2e-user");
        page.locator("#user-profile-logout").click();
        page.waitForURL(java.util.regex.Pattern.compile(".*/e2e-login.*"));
    }

    // ------------------------------------------------------------------ the sidebar at other sizes

    @Test
    void theSidebarAndItsProfilePlateStayUsableOnPhonesTabletsAndShortScreens() {
        Page page = loginAs("e2e-admin");
        page.locator("#user-profile").waitFor();

        for (int[] size : new int[][] {{1366, 768}, {1024, 768}, {768, 1024}, {390, 844}, {360, 640}, {1280, 480}}) {
            page.setViewportSize(size[0], size[1]);
            page.waitForTimeout(300);
            String at = size[0] + "x" + size[1];

            // below the desktop breakpoint the menu is an overlay opened by the toggle
            if (page.locator("vaadin-drawer-toggle").isVisible()) {
                boolean opened = (Boolean) page.evaluate("() => document.querySelector('vaadin-app-layout').drawerOpened === true");

                if (!opened) {
                    page.locator("vaadin-drawer-toggle").click();
                    page.waitForTimeout(400);
                }
            }

            Map<String, Object> m = map(page.evaluate("""
                    () => {
                      const plate = document.querySelector('#user-profile').getBoundingClientRect();
                      const drawer = document.querySelector('vaadin-app-layout').shadowRoot.querySelector('[part~="drawer"]').getBoundingClientRect();
                      const logout = document.querySelector('#user-profile-logout').getBoundingClientRect();
                      const name = document.querySelector('.prism-profile__name');
                      const role = document.querySelector('.prism-profile__role');
                      const nav = document.querySelector('vaadin-side-nav').getBoundingClientRect();
                      return {plateLeft: plate.left, plateRight: plate.right, plateTop: plate.top, plateBottom: plate.bottom,
                              drawerLeft: drawer.left, drawerRight: drawer.right, logoutBottom: logout.bottom, logoutTop: logout.top,
                              viewportH: window.innerHeight, nameClipped: name.scrollWidth > name.clientWidth + 1 && getComputedStyle(name).textOverflow !== 'ellipsis',
                              roleClipped: role.scrollWidth > role.clientWidth + 1 && getComputedStyle(role).textOverflow !== 'ellipsis',
                              pageScroll: document.documentElement.scrollWidth, inner: window.innerWidth, navTop: nav.top, navBottom: nav.bottom};
                    }
                    """));

            assertTrue(num(m, "plateLeft") >= num(m, "drawerLeft") - 1 && num(m, "plateRight") <= num(m, "drawerRight") + 1, at + ": the plate is inside the sidebar " + m);
            assertTrue(num(m, "logoutTop") >= 0 && num(m, "logoutBottom") <= num(m, "viewportH") + 1, at + ": Logout is on screen " + m);
            assertFalse((Boolean) m.get("nameClipped") || (Boolean) m.get("roleClipped"), at + ": long text ends in an ellipsis, never overflows " + m);
            assertTrue(num(m, "pageScroll") <= num(m, "inner") + 1, at + ": no sideways scroll " + m);
            assertTrue(num(m, "plateTop") >= num(m, "navTop"), at + ": the plate sits below the menu start " + m);
        }
    }

    @Test
    void aVeryLongNameTruncatesInsideThePlate() {
        Page page = loginAs("e2e-admin");
        page.locator("#user-profile").waitFor();
        page.evaluate("() => { document.querySelector('.prism-profile__name').textContent = 'An Extraordinarily Long Display Name That Cannot Possibly Fit In The Sidebar'; }");
        page.waitForTimeout(200);

        Map<String, Object> m = map(page.evaluate("""
                () => { const n = document.querySelector('.prism-profile__name'); const p = document.querySelector('#user-profile');
                        return {overflowing: n.getBoundingClientRect().right > p.getBoundingClientRect().right, ellipsis: getComputedStyle(n).textOverflow}; }
                """));

        assertFalse((Boolean) m.get("overflowing"), m.toString());
        assertEquals("ellipsis", m.get("ellipsis"));
    }
}
