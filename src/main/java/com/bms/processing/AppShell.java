package com.bms.processing;

import com.vaadin.flow.component.page.AppShellConfigurator;
import com.vaadin.flow.component.page.Inline;
import com.vaadin.flow.component.page.Push;
import com.vaadin.flow.server.AppShellSettings;
import com.vaadin.flow.theme.Theme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

// 10162026 server push so the notification bell updates at once; the bell also polls, so it still works when a proxy blocks websockets
@Push
@Theme("prism-dashboard")
public class AppShell implements AppShellConfigurator {

    private static final Logger log = LoggerFactory.getLogger(AppShell.class);

    /** Read once. Null when it could not be read: the page then simply paints in the default theme first. */
    private static final String THEME_INIT = load("/META-INF/resources/theme-init.js");

    @Override
    public void configurePage(AppShellSettings settings) {
        // 10162026 apply the saved colour theme before the first paint (no light flash for someone who chose dark).
        // A missing script must never break the page, so it is read here and skipped if unavailable.
        if (THEME_INIT != null) {
            settings.addInlineWithContents(Inline.Position.PREPEND, THEME_INIT, Inline.Wrapping.JAVASCRIPT);
        }
    }

    private static String load(String path) {
        try (InputStream in = AppShell.class.getResourceAsStream(path)) {
            if (in == null) {
                log.warn("The theme script {} was not found; pages start in the default theme", path);

                return null;
            }

            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            log.warn("The theme script could not be read ({})", ex.getClass().getSimpleName());

            return null;
        }
    }
}
