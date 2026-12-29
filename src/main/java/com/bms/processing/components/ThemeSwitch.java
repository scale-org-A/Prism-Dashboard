package com.bms.processing.components;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.VaadinIcon;

/**
 * Light, dark, or follow the operating system. The choice lives in this browser's local storage (a per-viewer
 * convenience: it is not an account setting and nothing is sent to the server except the label shown here). The same
 * rule is applied before the page paints by {@code theme-init.js}, so a saved dark theme does not flash light first.
 */
public class ThemeSwitch extends Div {

    enum Mode {
        SYSTEM("System", VaadinIcon.DESKTOP), LIGHT("Light", VaadinIcon.SUN_O), DARK("Dark", VaadinIcon.MOON_O);

        final String label;
        final VaadinIcon icon;

        Mode(String label, VaadinIcon icon) {
            this.label = label;
            this.icon = icon;
        }

        Mode next() {
            return values()[(ordinal() + 1) % values().length];
        }

        static Mode of(String value) {
            for (Mode m : values()) {
                if (m.name().equalsIgnoreCase(value)) {
                    return m;
                }
            }

            return SYSTEM;
        }
    }

    private static final String APPLY = "(function(mode){"
            + "try{localStorage.setItem('prism-theme',mode);}catch(e){}"
            + "var mq=window.matchMedia?window.matchMedia('(prefers-color-scheme: dark)'):null;"
            + "var dark=mode==='dark'||(mode==='system'&&mq&&mq.matches);"
            + "if(dark){document.documentElement.setAttribute('theme','dark');}else{document.documentElement.removeAttribute('theme');}"
            + "})($0)";

    private final Button button = new Button();
    private Mode mode = Mode.SYSTEM;

    public ThemeSwitch() {
        setId("theme-switch");

        button.setId("theme-switch-button");
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY, ButtonVariant.LUMO_ICON);
        button.addClickListener(e -> {
            mode = mode.next();
            apply();
            render();
        });

        add(button);
        render();
    }

    @Override
    protected void onAttach(AttachEvent event) {
        UI ui = event.getUI();

        ui.getPage().executeJs("try{return localStorage.getItem('prism-theme')||'system';}catch(e){return 'system';}")
                .then(String.class, value -> {
                    mode = Mode.of(value);
                    render();
                });
    }

    private void apply() {
        UI.getCurrent().getPage().executeJs(APPLY, mode.name().toLowerCase());
    }

    private void render() {
        button.setIcon(new Icon(mode.icon));
        button.setAriaLabel("Colour theme: " + mode.label + ". Activate to switch to " + mode.next().label + ".");
        button.getElement().setAttribute("title", "Theme: " + mode.label);
        button.getElement().setAttribute("data-mode", mode.name().toLowerCase());
    }
}
