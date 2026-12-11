package dev.alexc.liveshc.web;

import dev.alexc.liveshc.Main;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Publishes a read-only projection of plugin data. Bukkit state is captured on the server thread. */
public final class WebSnapshotService {
    private static final int MAX_ATTEMPTS = 3;

    private final Main plugin;
    private final HttpClient client;
    private boolean enabled;
    private URI endpoint;
    private String token;
    private String serverId;
    private BukkitTask periodicTask;
    private final List<DeathRecord> recentDeaths = new ArrayList<>();

    public WebSnapshotService(Main plugin) {
        this.plugin = plugin;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public void start() {
        enabled = plugin.getConfig().getBoolean("web.habilitada", false);
        if (!enabled) {
            plugin.getLogger().info("Sincronización web deshabilitada.");
            return;
        }

        token = plugin.getConfig().getString("web.token", "").trim();
        serverId = plugin.getConfig().getString("web.server-id", "principal").trim();
        int interval = Math.max(10, plugin.getConfig().getInt("web.intervalo-segundos", 30));
        try {
            endpoint = URI.create(plugin.getConfig().getString("web.api-url", ""));
            if (endpoint.getScheme() == null || token.isEmpty() || serverId.isEmpty()) {
                throw new IllegalArgumentException("faltan URL, token o server-id");
            }
        } catch (RuntimeException exception) {
            enabled = false;
            plugin.getLogger().severe("Configuración web inválida: " + exception.getMessage());
            return;
        }

        publishAll(true);
        periodicTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> publishAll(false),
                interval * 20L, interval * 20L);
    }

    public void stop() {
        if (!enabled) return;
        if (periodicTask != null) periodicTask.cancel();
        send(captureAll(false, true), 1);
        enabled = false;
    }

    public void reload() {
        stop();
        start();
    }

    public void publishAll(boolean resetOnline) {
        if (enabled) send(captureAll(resetOnline, false), 1);
    }

    public void publishPlayer(Player player, boolean online) {
        if (!enabled) return;
        Instant capturedAt = Instant.now();
        PlayerState state = capturePlayer(player, online, capturedAt);
        send(encode(List.of(state), false, false, capturedAt), 1);
    }

    private String captureAll(boolean resetOnline, boolean shuttingDown) {
        Instant capturedAt = Instant.now();
        Map<UUID, PlayerState> states = new LinkedHashMap<>();
        // Se incluyen todos los jugadores conocidos, no solo los de vidas individuales: en modo
        // compartido los jugadores (p. ej. cuentas Floodgate) solo figuran en las muertes y, si no
        // están online, quedarían fuera de la web para siempre.
        for (UUID playerId : plugin.getLivesManager().getKnownPlayers()) {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(playerId);
            states.put(playerId, PlayerState.offline(playerId, offline.getName(),
                    plugin.getLivesManager().getLives(playerId, false),
                    plugin.getLivesManager().getDeaths(playerId)));
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            states.put(player.getUniqueId(), capturePlayer(player, !shuttingDown, capturedAt));
        }
        return encode(new ArrayList<>(states.values()), resetOnline, shuttingDown, capturedAt);
    }

    private PlayerState capturePlayer(Player player, boolean online, Instant capturedAt) {
        Location location = player.getLocation();
        var inv = player.getInventory();
        return new PlayerState(player.getUniqueId(), player.getName(),
                plugin.getLivesManager().getLives(player.getUniqueId(), false),
                plugin.getLivesManager().getDeaths(player.getUniqueId()),
                Math.max(0L, player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L), online,
                location.getWorld().getKey().toString(), location.getWorld().getEnvironment().name(),
                location.getX(), location.getY(), location.getZ(), capturedAt,
                Math.max(0, player.getLevel()), Math.max(0L, player.getTotalExperience()),
                Math.max(0L, player.getStatistic(Statistic.WALK_ONE_CM)), blocksMined(player),
                Math.max(0L, player.getStatistic(Statistic.MOB_KILLS)),
                Math.max(0.0, player.getHealth()),
                Math.max(1.0, maxHealth(player)),
                Math.max(0, player.getFoodLevel()),
                materialKey(inv.getHelmet()),
                materialKey(inv.getChestplate()),
                materialKey(inv.getLeggings()),
                materialKey(inv.getBoots()),
                materialKey(inv.getItemInOffHand()));
    }

    private static double maxHealth(Player player) {
        var attribute = player.getAttribute(Attribute.MAX_HEALTH);
        return attribute == null ? 20.0 : attribute.getValue();
    }

    private static String materialKey(org.bukkit.inventory.ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return null;
        return item.getType().name();
    }

    private static long blocksMined(Player player) {
        long total = 0L;
        for (Material material : Material.values()) {
            if (material.isBlock()) {
                total += Math.max(0, player.getStatistic(Statistic.MINE_BLOCK, material));
            }
        }
        return total;
    }

    public void recordDeath(String victim, String message, String killer, Instant timestamp) {
        synchronized (recentDeaths) {
            recentDeaths.add(new DeathRecord(victim, message, killer, timestamp));
            while (recentDeaths.size() > 50) {
                recentDeaths.remove(0);
            }
        }
    }

    private String encode(List<PlayerState> players, boolean resetOnline, boolean shuttingDown, Instant capturedAt) {
        List<DeathRecord> deathsCopy;
        synchronized (recentDeaths) {
            deathsCopy = new ArrayList<>(recentDeaths);
        }

        StringBuilder json = new StringBuilder(1024).append('{')
                .append("\"serverId\":").append(quote(serverId)).append(',')
                .append("\"capturedAt\":").append(quote(capturedAt.toString())).append(',')
                .append("\"resetOnline\":").append(resetOnline || shuttingDown).append(',')
                .append("\"displayMode\":").append(quote(plugin.getDisplayMode())).append(',')
                .append("\"noLivesCommandExecutions\":")
                .append(plugin.getRecordsManager().getNoLivesCommandExecutions()).append(',')
                .append("\"livesMode\":").append(quote(plugin.isSharedLivesEnabled() ? "shared" : "individual")).append(',')
                .append("\"sharedLives\":");
        Integer shared = plugin.getLivesManager().getStoredSharedLives();
        json.append(shared == null ? "null" : shared).append(",\"players\":[");
        for (int index = 0; index < players.size(); index++) {
            if (index > 0) json.append(',');
            players.get(index).appendJson(json);
        }
        json.append("],\"recentDeaths\":[");
        for (int index = 0; index < deathsCopy.size(); index++) {
            if (index > 0) json.append(',');
            deathsCopy.get(index).appendJson(json);
        }
        return json.append("]}").toString();
    }

    public record DeathRecord(String victim, String message, String killer, Instant timestamp) {
        void appendJson(StringBuilder json) {
            json.append('{')
                    .append("\"victim\":").append(quote(victim)).append(',')
                    .append("\"message\":").append(quote(message)).append(',')
                    .append("\"killer\":").append(quote(killer)).append(',')
                    .append("\"timestamp\":").append(quote(timestamp.toString()))
                    .append('}');
        }
    }

    private void send(String body, int attempt) {
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        client.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .thenCompose(response -> response.statusCode() >= 200 && response.statusCode() < 300
                        ? CompletableFuture.<Void>completedFuture(null)
                        : CompletableFuture.<Void>failedFuture(new IllegalStateException("HTTP " + response.statusCode())))
                .exceptionallyCompose(error -> retry(body, attempt, error));
    }

    private CompletableFuture<Void> retry(String body, int attempt, Throwable error) {
        if (attempt >= MAX_ATTEMPTS || !enabled) {
            plugin.getLogger().warning("No se pudo sincronizar la web: " + error.getMessage());
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.runAsync(() -> { },
                        CompletableFuture.delayedExecutor(attempt * 2L, TimeUnit.SECONDS))
                .thenRun(() -> send(body, attempt + 1));
    }

    private static String quote(String value) {
        if (value == null) return "null";
        StringBuilder escaped = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> escaped.append(c < 0x20 ? String.format("\\u%04x", (int) c) : c);
            }
        }
        return escaped.append('"').toString();
    }

    private record PlayerState(UUID uuid, String name, int individualLives, int deaths, Long playTimeSeconds,
                               boolean online, String world, String dimension, Double x, Double y, Double z,
                               Instant lastSeenAt, Integer level, Long totalExperience, Long walkedCentimeters,
                               Long blocksMined, Long mobKills,
                               Double health, Double maxHealth, Integer foodLevel,
                               String helmet, String chestplate, String leggings, String boots, String offhand) {
        static PlayerState offline(UUID uuid, String name, int lives, int deaths) {
            return new PlayerState(uuid, name, lives, deaths, null, false, null, null, null, null, null,
                    null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null);
        }

        void appendJson(StringBuilder json) {
            json.append('{').append("\"uuid\":").append(quote(uuid.toString()))
                    .append(",\"name\":").append(quote(name))
                    .append(",\"individualLives\":").append(individualLives)
                    .append(",\"deaths\":").append(deaths)
                    .append(",\"playTimeSeconds\":").append(playTimeSeconds == null ? "null" : playTimeSeconds)
                    .append(",\"online\":").append(online)
                    .append(",\"world\":").append(quote(world))
                    .append(",\"dimension\":").append(quote(dimension))
                    .append(",\"x\":").append(x == null ? "null" : x)
                    .append(",\"y\":").append(y == null ? "null" : y)
                    .append(",\"z\":").append(z == null ? "null" : z)
                    .append(",\"lastSeenAt\":").append(lastSeenAt == null ? "null" : quote(lastSeenAt.toString()))
                    .append(",\"level\":").append(level == null ? "null" : level)
                    .append(",\"totalExperience\":").append(totalExperience == null ? "null" : totalExperience)
                    .append(",\"walkedCentimeters\":").append(walkedCentimeters == null ? "null" : walkedCentimeters)
                    .append(",\"blocksMined\":").append(blocksMined == null ? "null" : blocksMined)
                    .append(",\"mobKills\":").append(mobKills == null ? "null" : mobKills)
                    .append(",\"health\":").append(health == null ? "null" : health)
                    .append(",\"maxHealth\":").append(maxHealth == null ? "null" : maxHealth)
                    .append(",\"foodLevel\":").append(foodLevel == null ? "null" : foodLevel)
                    .append(",\"equipment\":{")
                    .append("\"helmet\":").append(quote(helmet)).append(',')
                    .append("\"chestplate\":").append(quote(chestplate)).append(',')
                    .append("\"leggings\":").append(quote(leggings)).append(',')
                    .append("\"boots\":").append(quote(boots)).append(',')
                    .append("\"offhand\":").append(quote(offhand))
                    .append("}}");
        }
    }
}
