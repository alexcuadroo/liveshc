package uy.edualex.hardcoresounds.config;

import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;

public record PluginSettings(
        boolean packEnabled,
        boolean packRequired,
        Component packPrompt,
        Map<String, PackProfile> packProfiles,
        boolean notifySender,
        boolean guiEnabled,
        boolean limitsEnabled,
        long senderCooldownMillis,
        long globalCooldownMillis
) {
    public PluginSettings {
        packProfiles = Map.copyOf(packProfiles);
    }

    public Optional<PackProfile> profileFor(String minecraftVersion) {
        String[] parts = minecraftVersion.split("\\.");
        if (parts.length < 2) {
            return Optional.ofNullable(packProfiles.get(minecraftVersion));
        }
        String major = parts[0];
        int minor;
        try {
            minor = Integer.parseInt(parts[1]);
        } catch (NumberFormatException exception) {
            return Optional.empty();
        }

        PackProfile exact = packProfiles.get(major + "." + minor);
        if (exact != null) {
            return Optional.of(exact);
        }

        // Al actualizar Minecraft (por ejemplo 26.3 -> 26.4) puede que todavía no
        // exista un perfil para la versión nueva. Se usa el perfil más reciente
        // de la misma familia para no dejar de enviar el pack.
        PackProfile fallback = null;
        int fallbackMinor = Integer.MIN_VALUE;
        for (var entry : packProfiles.entrySet()) {
            String[] key = entry.getKey().split("\\.");
            if (key.length != 2 || !key[0].equals(major)) continue;
            int keyMinor;
            try {
                keyMinor = Integer.parseInt(key[1]);
            } catch (NumberFormatException exception) {
                continue;
            }
            if (keyMinor <= minor && keyMinor > fallbackMinor) {
                fallbackMinor = keyMinor;
                fallback = entry.getValue();
            }
        }
        return Optional.ofNullable(fallback);
    }

    public record PackProfile(String version, URI uri, String sha1, UUID uuid) {}
}
