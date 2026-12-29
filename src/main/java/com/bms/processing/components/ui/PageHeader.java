package com.bms.processing.components.ui;

import com.bms.processing.layouts.MainLayout;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.shared.Tooltip;

/**
 * 10192026 The one page header: a single title, the page's actions on the right, and nothing in between.
 *
 * Pages used to carry a descriptive paragraph under the title, each styled and spaced on its own. The title is now all a page says
 * about itself. Guidance that is still worth having (how a figure is worked out, what a state means) goes in {@link #help}, a small
 * information button beside the title that shows the text on hover and keyboard focus and is announced by screen readers. It adds no
 * text to the page, so nothing sits between the title and the content.
 *
 * Spacing, size and colour come from the theme ({@code .prism-page-header}, {@code .prism-page-title}), which follows the light and the
 * dark theme.
 */
public class PageHeader extends Div {

    public static final String CLASS_NAME = "prism-page-header";

    private final H2 title;
    private final Div titleRow = new Div();
    private final Div actions = new Div();

    public PageHeader(String text) {
        addClassName(CLASS_NAME);

        title = MainLayout.pageTitle(text);
        titleRow.addClassName("prism-page-header__title");
        titleRow.add(title);

        actions.addClassName("prism-page-header__actions");
        actions.setVisible(false);

        add(titleRow, actions);
    }

    public static PageHeader of(String text) {
        return new PageHeader(text);
    }

    /** Controls for the whole page (add, customize, ...). */
    public PageHeader actions(Component... components) {
        actions.add(components);
        actions.setVisible(true);

        return this;
    }

    /**
     * Guidance about the page as a whole, shown as a tooltip on an information button next to the title. Use it for what a reader needs
     * in order to trust a figure or a state, not for a description of what the page is called.
     */
    public PageHeader help(String text) {
        Button button = new Button(VaadinIcon.INFO_CIRCLE_O.create());
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE, ButtonVariant.LUMO_ICON);
        button.addClassName("prism-page-header__help");
        button.setAriaLabel("About " + title.getText());
        Tooltip.forComponent(button).withText(text).setPosition(Tooltip.TooltipPosition.BOTTOM_START);

        titleRow.add(button);

        return this;
    }

    public H2 title() {
        return title;
    }
}
