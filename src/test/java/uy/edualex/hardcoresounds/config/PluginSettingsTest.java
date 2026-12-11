package uy.edualex.hardcoresounds.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

class PluginSettingsTest {

    @Test
    void usesExactProfileWhenAvailable() {
        PluginSettings settings = settings(Map.of(
                "26.3", profile("26.3"),
                "26.4", profile("26.4")));

        assertEquals("26.4", settings.profileFor("26.4").orElseThrow().version());
        assertEquals("26.4", settings.profileFor("26.4.1").orElseThrow().version());
    }

    @Test
    void fallsBackToLatestProfileOfSameMajorVersion() {
        PluginSettings settings = settings(Map.of(
                "26.1", profile("26.1"),
                "26.3", profile("26.3")));

        assertEquals("26.3", settings.profileFor("26.4").orElseThrow().version());
        assertEquals("26.1", settings.profileFor("26.1").orElseThrow().version());
    }

    @Test
    void doesNotReuseProfilesFromAnotherMajorVersion() {
        PluginSettings settings = settings(Map.of("26.4", profile("26.4")));

        assertTrue(settings.profileFor("27.1").isEmpty());
        assertTrue(settings.profileFor("26.0").isEmpty());
    }

    private static PluginSettings settings(Map<String, PluginSettings.PackProfile> profiles) {
        return new PluginSettings(false, true, Component.empty(), new LinkedHashMap<>(profiles),
                true, true, true, 500L, 250L);
    }

    private static PluginSettings.PackProfile profile(String version) {
        return new PluginSettings.PackProfile(version, URI.create("https://example.com/" + version + ".zip"),
                "0000000000000000000000000000000000000000", UUID.randomUUID());
    }
}
