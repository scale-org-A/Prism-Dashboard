package com.bms.processing.views.analytics;

import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.service.analytics.AnalyticsService;
import com.bms.processing.service.analytics.AnalyticsService.IssueWeek;
import com.bms.processing.service.analytics.AnalyticsService.Report;
import com.bms.processing.service.sla.SlaDashboardService.Dashboard;
import com.bms.processing.service.sla.SlaDashboardService.DashboardFilter;
import com.bms.processing.service.sla.SlaDashboardService.SiteSummary;
import com.bms.processing.service.sla.SlaDashboardService.StageSummary;
import com.bms.processing.service.sla.SlaDashboardService.VendorSummary;
import com.bms.processing.service.sla.SlaDashboardService.WeekCount;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;

import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * How the operation has performed over time: throughput, turnaround, SLA compliance, vendors, sites and error trends.
 * What is overdue or needs someone right now is on the Summary page, not here. Administrators only (the service enforces
 * the same rule). Figures come from recorded history; where history is missing the page says "unknown" or "partial" and
 * leaves the case out of averages rather than guessing.
 */
@PageTitle("Analytics")
@RolesAllowed("ADMIN")
@Route(value = "analytics", layout = MainLayout.class)
public class AnalyticsView extends VerticalLayout {

    private static final DateTimeFormatter WEEK = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    private final AnalyticsService service;

    private final TextField site = new TextField("Site");
    private final DatePicker from = new DatePicker("Completed from");
    private final DatePicker to = new DatePicker("to");
    private final Div body = new Div();

    public AnalyticsView(AnalyticsService service) {
        this.service = service;

        addClassName("prism-page");
        setSizeFull();
        setPadding(false);
        setSpacing(true);

        site.setClearButtonVisible(true);
        site.setValueChangeMode(ValueChangeMode.LAZY);
        site.addValueChangeListener(e -> reload());
        from.addValueChangeListener(e -> reload());
        to.addValueChangeListener(e -> reload());

        Button refresh = new Button("Refresh", e -> reload());
        refresh.setId("analytics-refresh");
        HorizontalLayout filters = new HorizontalLayout(site, from, to, refresh);
        filters.setAlignItems(FlexComponent.Alignment.END);
        filters.getStyle().set("flex-wrap", "wrap");


        body.setId("analytics-body");
        body.addClassName("prism-stack");

        // 10192026 how the figures are worked out (never estimated) stays one hover away instead of a paragraph under the title
        add(com.bms.processing.components.ui.PageHeader.of("Analytics")
                .help("Historical performance. Averages use only cases whose durations are fully recorded; cases that moved before "
                        + "workflow history was recorded are counted as partial or unknown, never estimated. For what needs attention now, see Summary."),
                filters, body);
        reload();
    }

    private void reload() {
        Report report = service.build(new DashboardFilter(site.getValue(), from.getValue(), to.getValue()));
        Dashboard d = report.dashboard();

        body.removeAll();
        body.add(cards(d));
        body.add(section("Case throughput", "Cases completed per week", throughput(d.weeklyCompletions())));
        body.add(section("Case turnaround against the 30 operating hour target",
                "From acquired to processed, in operating time (Monday to Friday, 8 AM to 6 PM Central, federal holidays closed). "
                        + "Time spent blocked by a case issue is reported separately and does not count against the target.",
                turnaround(report.turnaround())));
        body.add(section("Turnaround and SLA compliance (" + d.completedCases() + " completed cases)", null,
                tableWrap(stageGrid(d.stages(), d.businessCalendarUsed()))));

        if (!d.bottlenecks().isEmpty()) {
            body.add(section("Where time goes", "Median time in each stage", bottlenecks(d.bottlenecks())));
        }

        body.add(section("Site comparison", null, tableWrap(siteGrid(d.sites()))));
        body.add(section("Vendor performance", null, tableWrap(vendorGrid(d.vendors()))));
        body.add(section("Error trends", "Case issues raised per week, the last " + report.trendWeeks() + " weeks", errorTrend(report.errorTrend())));
    }

    // ------------------------------------------------------------------ pieces

    private Div cards(Dashboard d) {
        StageSummary total = d.stages().stream().filter(s -> s.stage().name().equals("TOTAL")).findFirst().orElse(null);
        Div row = new Div();
        row.addClassName("prism-auto-grid");
        row.setId("analytics-cards");

        row.add(card("Completed cases", String.valueOf(d.completedCases())));
        row.add(card("Median total turnaround", total == null ? "—" : UiFormat.duration(total.calendar().median())));
        row.add(card("Total turnaround against policy",
                total == null || total.met() + total.missed() == 0 ? "No policy" : total.met() + " met / " + total.missed() + " missed"));
        row.add(card("On hold now", String.valueOf(d.onHold())));
        row.add(card("Cases considered", String.valueOf(d.casesConsidered())));

        return row;
    }

    private static Div card(String label, String value) {
        Div card = new Div();
        card.addClassName("prism-card");
        Span number = new Span(value);
        number.getStyle().set("font-size", "var(--lumo-font-size-xl)").set("font-weight", "700").set("display", "block")
                .set("color", "var(--prism-text-strong)");
        Span text = new Span(label);
        text.addClassName("prism-muted");
        card.add(number, text);
        return card;
    }

    private static Div section(String title, String subtitle, com.vaadin.flow.component.Component content) {
        Div section = new Div();
        section.addClassName("prism-card");
        H3 heading = new H3(title);
        heading.getStyle().set("margin", "0 0 0.25rem 0");
        section.add(heading);

        if (subtitle != null) {
            Span sub = new Span(subtitle);
            sub.addClassName("prism-muted");
            sub.getStyle().set("display", "block").set("margin-bottom", "0.5rem");
            section.add(sub);
        }

        section.add(content);
        return section;
    }

    private static Div tableWrap(Grid<?> grid) {
        Div wrap = new Div(grid);
        wrap.addClassName("prism-table-wrap");
        return wrap;
    }

    private static Div turnaround(AnalyticsService.Turnaround t) {
        Div box = new Div();
        box.setId("analytics-turnaround");
        box.addClassName("prism-auto-grid");

        box.add(card("Processed within the target",
                t.finished() == 0 ? "—" : t.met() + " of " + t.finished() + " (" + Math.round(100.0 * t.met() / t.finished()) + "%)"));
        box.add(card("Median actionable time", t.finished() == 0 ? "—" : UiFormat.duration(t.actionable().median())));
        box.add(card("Median operating time elapsed", t.finished() == 0 ? "—" : UiFormat.duration(t.elapsed().median())));
        box.add(card("Time spent blocked", UiFormat.duration(t.totalBlocked()) + " across " + t.finishedWithBlockedTime()
                + (t.finishedWithBlockedTime() == 1 ? " case" : " cases")));
        box.add(card("Overdue now", String.valueOf(t.overdueNow())));
        box.add(card("Paused by a blocking issue now", String.valueOf(t.blockedNow())));

        if (t.unknown() > 0 || t.blockedTimeDerived() > 0) {
            Span note = new Span((t.unknown() > 0 ? t.unknown() + " case(s) have no recorded start and are not judged. " : "")
                    + (t.blockedTimeDerived() > 0 ? t.blockedTimeDerived() + " finished case(s) have blocked time worked out from the "
                            + "issue's own times because it was not recorded when it happened." : ""));
            note.addClassName("prism-muted");
            note.getStyle().set("grid-column", "1 / -1");
            box.add(note);
        }

        return box;
    }

    private Div throughput(List<WeekCount> weeks) {
        Div box = new Div();
        box.setId("analytics-throughput");

        if (weeks.isEmpty()) {
            box.add(new Span("No completed case has a recorded completion date in this range."));
            return box;
        }

        int max = weeks.stream().mapToInt(WeekCount::completed).max().orElse(1);

        for (WeekCount w : weeks) {
            box.add(barRow("Week of " + WEEK.format(w.weekStart()), w.completed(), max, String.valueOf(w.completed())));
        }

        return box;
    }

    private Div errorTrend(List<IssueWeek> weeks) {
        Div box = new Div();
        box.setId("analytics-errors");
        int max = Math.max(1, weeks.stream().mapToInt(IssueWeek::raised).max().orElse(1));

        for (IssueWeek w : weeks) {
            box.add(barRow("Week of " + WEEK.format(w.weekStart()), w.raised(), max, w.raised() + " raised, " + w.blocking() + " blocking"));
        }

        return box;
    }

    private Grid<StageSummary> stageGrid(List<StageSummary> stages, boolean business) {
        Grid<StageSummary> grid = new Grid<>(StageSummary.class, false);
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        grid.addColumn(StageSummary::label).setHeader("Stage").setAutoWidth(true);
        grid.addColumn(s -> s.calendar().count()).setHeader("Measured").setAutoWidth(true);
        grid.addColumn(s -> UiFormat.duration(s.calendar().mean())).setHeader("Average (calendar)").setAutoWidth(true);
        grid.addColumn(s -> UiFormat.duration(s.calendar().median())).setHeader("Median (calendar)").setAutoWidth(true);

        if (business) {
            grid.addColumn(s -> UiFormat.duration(s.business().median())).setHeader("Median (working time)").setAutoWidth(true);
        }

        grid.addColumn(StageSummary::partial).setHeader("Partial").setAutoWidth(true);
        grid.addColumn(StageSummary::unknown).setHeader("Unknown").setAutoWidth(true);
        grid.addColumn(s -> s.met() + s.missed() == 0 ? "—" : s.met() + " met / " + s.missed() + " missed").setHeader("Against policy").setAutoWidth(true);
        grid.setItems(stages);
        grid.setAllRowsVisible(true);
        grid.setMinWidth("40rem");
        return grid;
    }

    private Div bottlenecks(List<StageSummary> ranked) {
        Div box = new Div();
        Duration max = ranked.get(0).calendar().median();

        for (StageSummary s : ranked) {
            int pct = max.isZero() ? 0 : (int) Math.max(2, s.calendar().median().toMillis() * 100 / max.toMillis());
            box.add(barRow(s.label(), pct, 100, "median " + UiFormat.duration(s.calendar().median())));
        }

        return box;
    }

    private Grid<SiteSummary> siteGrid(List<SiteSummary> sites) {
        Grid<SiteSummary> grid = new Grid<>(SiteSummary.class, false);
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        grid.addColumn(SiteSummary::site).setHeader("Site").setAutoWidth(true).setSortable(true);
        grid.addColumn(SiteSummary::completed).setHeader("Completed").setAutoWidth(true).setSortable(true);
        grid.addColumn(s -> s.total().count()).setHeader("Turnaround measured").setAutoWidth(true);
        grid.addColumn(s -> UiFormat.duration(s.total().median())).setHeader("Median total turnaround").setAutoWidth(true);
        grid.addColumn(s -> UiFormat.duration(s.total().max())).setHeader("Slowest").setAutoWidth(true);
        grid.setItems(sites);
        grid.setAllRowsVisible(true);
        grid.setMinWidth("32rem");
        return grid;
    }

    private Grid<VendorSummary> vendorGrid(List<VendorSummary> vendors) {
        Grid<VendorSummary> grid = new Grid<>(VendorSummary.class, false);
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        grid.addColumn(v -> v.vendor().name()).setHeader("Vendor").setAutoWidth(true);
        grid.addColumn(v -> v.calendar().count()).setHeader("Results measured").setAutoWidth(true);
        grid.addColumn(v -> UiFormat.duration(v.calendar().mean())).setHeader("Average sent to result").setAutoWidth(true);
        grid.addColumn(v -> UiFormat.duration(v.calendar().median())).setHeader("Median").setAutoWidth(true);
        grid.addColumn(v -> UiFormat.duration(v.calendar().max())).setHeader("Slowest").setAutoWidth(true);
        grid.addColumn(VendorSummary::pending).setHeader("Waiting now").setAutoWidth(true);
        grid.addColumn(VendorSummary::errors).setHeader("In error now").setAutoWidth(true);
        grid.addColumn(VendorSummary::unknown).setHeader("Result time unknown").setAutoWidth(true);
        grid.setItems(vendors);
        grid.setAllRowsVisible(true);
        grid.setMinWidth("40rem");
        return grid;
    }

    /** A labelled bar whose length is {@code value / max}; the text beside it states the number, so colour and length are not the only signal. */
    private static Div barRow(String label, int value, int max, String valueText) {
        Div row = new Div();
        row.addClassName("prism-bar-row");

        Span name = new Span(label);
        Div track = new Div();
        track.addClassName("prism-bar-track");
        Div fill = new Div();
        fill.addClassName("prism-bar-fill");
        fill.getStyle().set("width", (max <= 0 ? 0 : Math.min(100, Math.max(value > 0 ? 2 : 0, value * 100 / max))) + "%");
        track.add(fill);
        Span text = new Span(valueText);
        text.addClassName("prism-muted");

        row.add(name, track, text);
        return row;
    }
}
