package com.bms.processing;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reads the theme's design tokens and checks, for the light and the dark theme, that every pair the screens use for text
 * reaches the WCAG AA ratio (4.5:1) and that form-control borders reach 3:1. A token change that makes text hard to read
 * fails here instead of being noticed by a person.
 */
class ThemeContrastTest {

    private static final Path CSS = Path.of("src/main/frontend/themes/prism-dashboard/styles.css");
    private static final Pattern TOKEN = Pattern.compile("--prism-([a-z-]+):\\s*([^;]+);");

    private static String block(String css, String selector) {
        int start = css.indexOf(selector + " {");
        assertTrue(start >= 0, "no block for " + selector);
        int end = css.indexOf("\n}", start);

        return css.substring(start, end);
    }

    private static Map<String, String> tokens(String block) {
        Map<String, String> map = new LinkedHashMap<>();
        Matcher m = TOKEN.matcher(block);

        while (m.find()) {
            map.put(m.group(1), m.group(2).trim());
        }

        return map;
    }

    /** The dark theme only overrides some tokens: the rest are the light ones. */
    private static Map<String, String> theme(boolean dark) throws Exception {
        String css = Files.readString(CSS);
        Map<String, String> result = tokens(block(css, "html"));

        if (dark) {
            result.putAll(tokens(block(css, "html[theme~=\"dark\"]")));
        }

        return result;
    }

    // ------------------------------------------------------------ colour maths

    private record Rgba(double r, double g, double b, double a) {
    }

    private static Rgba parse(String value) {
        String v = value.trim();

        if (v.startsWith("#")) {
            String hex = v.substring(1);

            if (hex.length() == 3) {
                hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
            }

            return new Rgba(Integer.parseInt(hex.substring(0, 2), 16), Integer.parseInt(hex.substring(2, 4), 16),
                    Integer.parseInt(hex.substring(4, 6), 16), 1);
        }

        Matcher m = Pattern.compile("rgba?\\(\\s*([\\d.]+)\\s*,\\s*([\\d.]+)\\s*,\\s*([\\d.]+)\\s*(?:,\\s*([\\d.]+))?\\s*\\)").matcher(v);
        assertTrue(m.matches(), "cannot read colour: " + value);

        return new Rgba(Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)), Double.parseDouble(m.group(3)),
                m.group(4) == null ? 1 : Double.parseDouble(m.group(4)));
    }

    /** A translucent colour over an opaque background. */
    private static Rgba over(Rgba top, Rgba bottom) {
        double a = top.a();

        return new Rgba(top.r() * a + bottom.r() * (1 - a), top.g() * a + bottom.g() * (1 - a), top.b() * a + bottom.b() * (1 - a), 1);
    }

    private static double channel(double c) {
        double s = c / 255.0;

        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static double luminance(Rgba c) {
        return 0.2126 * channel(c.r()) + 0.7152 * channel(c.g()) + 0.0722 * channel(c.b());
    }

    static double ratio(Rgba a, Rgba b) {
        double l1 = luminance(a);
        double l2 = luminance(b);

        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    private static void atLeast(double minimum, Map<String, String> t, String foreground, String background, String theme) {
        Rgba bg = parse(t.get(background));
        Rgba fg = over(parse(t.get(foreground)), bg);
        double ratio = ratio(fg, bg);

        assertTrue(ratio >= minimum, String.format("%s theme: %s on %s is %.2f:1, needs %.1f:1", theme, foreground, background, ratio, minimum));
    }

    // ------------------------------------------------------------ the checks

    @Test
    void theColourMathMatchesKnownValues() {
        assertEquals(21.0, ratio(parse("#000000"), parse("#ffffff")), 0.01);
        assertEquals(1.0, ratio(parse("#777777"), parse("#777777")), 0.001);
        assertEquals(4.48, ratio(parse("#777777"), parse("#ffffff")), 0.02, "the classic #777 on white, just under AA");
    }

    @Test
    void textOnEverySurfaceReachesAaInBothThemes() throws Exception {
        for (boolean dark : new boolean[] {false, true}) {
            Map<String, String> t = theme(dark);
            String name = dark ? "dark" : "light";

            for (String surface : new String[] {"bg", "surface", "surface-alt", "surface-hover"}) {
                atLeast(4.5, t, "text", surface, name);
                atLeast(4.5, t, "text-strong", surface, name);
                atLeast(4.5, t, "text-muted", surface, name);
                atLeast(4.5, t, "link", surface, name);
                atLeast(4.5, t, "success", surface, name);
                atLeast(4.5, t, "warning", surface, name);
                atLeast(4.5, t, "danger", surface, name);
            }
        }
    }

    @Test
    void textOnTheMainActionColourReachesAaInBothThemes() throws Exception {
        for (boolean dark : new boolean[] {false, true}) {
            atLeast(4.5, theme(dark), "primary-contrast", "primary", dark ? "dark" : "light");
        }
    }

    @Test
    void formControlBordersAreVisibleAgainstTheirSurfaceInBothThemes() throws Exception {
        for (boolean dark : new boolean[] {false, true}) {
            Map<String, String> t = theme(dark);

            atLeast(3.0, t, "input-border", "surface", dark ? "dark" : "light");
            atLeast(3.0, t, "focus", "surface", dark ? "dark" : "light");
            atLeast(3.0, t, "focus", "bg", dark ? "dark" : "light");
        }
    }

    @Test
    void theSideDrawerTextIsReadableIncludingTheCurrentAndHoverStates() throws Exception {
        for (boolean dark : new boolean[] {false, true}) {
            Map<String, String> t = theme(dark);
            String name = dark ? "dark" : "light";
            Rgba drawer = parse(t.get("drawer-bg"));

            atLeast(4.5, t, "drawer-text", "drawer-bg", name);
            atLeast(4.5, t, "drawer-muted", "drawer-bg", name);

            // white text on the current item sits on the translucent highlight over the drawer
            Rgba current = over(parse(t.get("drawer-current-bg")), drawer);
            assertTrue(ratio(new Rgba(255, 255, 255, 1), current) >= 4.5,
                    name + ": white on the current item is " + ratio(new Rgba(255, 255, 255, 1), current));

            Rgba hover = over(parse(t.get("drawer-hover-bg")), drawer);
            assertTrue(ratio(parse(t.get("drawer-text")), hover) >= 4.5, name + ": drawer text on hover");
        }
    }

    @Test
    void everyTokenTheCssReferencesIsDefinedForBothThemes() throws Exception {
        String css = Files.readString(CSS);
        Map<String, String> light = theme(false);
        Matcher uses = Pattern.compile("var\\(--prism-([a-z-]+)").matcher(css);

        while (uses.find()) {
            assertTrue(light.containsKey(uses.group(1)), "--prism-" + uses.group(1) + " is used but not defined");
        }

        Map<String, String> dark = theme(true);
        assertEquals(light.keySet(), dark.keySet(), "the dark theme must be able to resolve every token");
    }

    @Test
    void theThemeHasNoGradientsAndRespectsReducedMotion() throws Exception {
        String css = Files.readString(CSS);

        assertTrue(!css.contains("linear-gradient"), "flat surfaces only");
        assertTrue(css.contains("prefers-reduced-motion: reduce"));
        assertTrue(css.contains(":focus-visible"), "keyboard focus is always visible");
    }
    @Test
    void theSelectedSurfaceAndThePatientDialogHeaderAreReadableInBothThemes() throws Exception {
        for (boolean dark : new boolean[] {false, true}) {
            Map<String, String> t = theme(dark);
            String name = dark ? "dark" : "light";

            for (String text : new String[] {"text", "text-strong", "text-muted", "link"}) {
                atLeast(4.5, t, text, "surface-selected", name);
            }

            atLeast(4.5, t, "dialog-header-text", "dialog-header-bg", name);
            // the border that separates the header from the tabs is a visible edge, not text
            atLeast(1.2, t, "dialog-header-border", "dialog-header-bg", name);
        }
    }

    @Test
    void theSidebarProfilePlateIsReadableIncludingHoverAndLogout() throws Exception {
        for (boolean dark : new boolean[] {false, true}) {
            Map<String, String> t = theme(dark);
            String name = dark ? "dark" : "light";
            Rgba drawer = parse(t.get("drawer-bg"));
            Rgba plate = over(parse(t.get("drawer-surface")), drawer);
            Rgba hover = parse(t.get("drawer-hover-bg"));

            assertTrue(ratio(parse(t.get("drawer-text")), plate) >= 4.5, name + ": name on the plate");
            assertTrue(ratio(parse(t.get("drawer-muted")), plate) >= 4.5, name + ": role on the plate");
            assertTrue(ratio(parse(t.get("drawer-danger")), hover) >= 4.5, name + ": Logout on hover");
            assertTrue(ratio(parse(t.get("drawer-accent")), plate) >= 3.0, name + ": the focus ring on the plate");
        }
    }

    @Test
    void theCleanedUpScreensColourThemselvesOnlyThroughTokens() throws Exception {
        String css = Files.readString(CSS);
        String block = css.substring(css.indexOf("10202026 UI consistency cleanup"));

        Matcher fixed = Pattern.compile("#[0-9a-fA-F]{3,8}\\b|rgba?\\(|hsla?\\(|\\bwhite\\b(?!-)|\\bblack\\b(?!-)").matcher(block);
        boolean found = fixed.find();

        assertTrue(!found, "a fixed colour in the new rules: " + (found ? fixed.group() : ""));
    }

    @Test
    void theSiteManagerAndPatientDialogCarryNoInlineColours() throws Exception {
        String sites = Files.readString(Path.of("src/main/java/com/bms/processing/views/manage/ManageSitesView.java"));
        assertTrue(!sites.contains("getStyle()"), "the Site Manager is styled by the theme, not inline");
        assertTrue(!Pattern.compile("#[0-9a-fA-F]{6}").matcher(sites).find(), "no fixed colour in the Site Manager");

        String dialog = Files.readString(Path.of("src/main/java/com/bms/processing/components/CaseRecordDialog.java"));
        assertTrue(!dialog.contains("#004f50"), "the old teal header is gone");
        assertTrue(!dialog.contains("Error Review"), "the Error Review section is gone");
    }

}
