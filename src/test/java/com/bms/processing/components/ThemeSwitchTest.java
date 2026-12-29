package com.bms.processing.components;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThemeSwitchTest {

    @Test
    void theModesCycleSystemLightDarkAndBack() {
        assertEquals(ThemeSwitch.Mode.LIGHT, ThemeSwitch.Mode.SYSTEM.next());
        assertEquals(ThemeSwitch.Mode.DARK, ThemeSwitch.Mode.LIGHT.next());
        assertEquals(ThemeSwitch.Mode.SYSTEM, ThemeSwitch.Mode.DARK.next());
    }

    @Test
    void aStoredValueIsReadBackAndAnythingUnknownMeansFollowTheSystem() {
        assertEquals(ThemeSwitch.Mode.DARK, ThemeSwitch.Mode.of("dark"));
        assertEquals(ThemeSwitch.Mode.LIGHT, ThemeSwitch.Mode.of("LIGHT"));
        assertEquals(ThemeSwitch.Mode.SYSTEM, ThemeSwitch.Mode.of("system"));
        assertEquals(ThemeSwitch.Mode.SYSTEM, ThemeSwitch.Mode.of("purple"));
        assertEquals(ThemeSwitch.Mode.SYSTEM, ThemeSwitch.Mode.of(null));
        assertEquals(ThemeSwitch.Mode.SYSTEM, ThemeSwitch.Mode.of(""));
    }

    @Test
    void theSwitchStartsOnSystemWithALabelThatSaysWhatItDoes() {
        ThemeSwitch themeSwitch = new ThemeSwitch();
        var button = themeSwitch.getChildren().findFirst().orElseThrow();

        String label = button.getElement().getAttribute("aria-label");

        assertTrue(label.startsWith("Colour theme: System."), label);
        assertTrue(label.contains("switch to Light"), label);
        assertEquals("system", button.getElement().getAttribute("data-mode"));
    }
}
