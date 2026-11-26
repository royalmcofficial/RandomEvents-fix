package com.adri1711.randomevents.calendar;

import java.io.File;
import java.io.IOException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import com.adri1711.randomevents.RandomEvents;
import com.adri1711.randomevents.guard.EventStartService;
import com.adri1711.randomevents.match.Match;

/** Bukkit primary-thread adapter for the opt-in editable local calendar. */
public final class CalendarScheduler {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final long POLL_TICKS = 20L;

    private final RandomEvents plugin;
    private final File configFile;
    private final File stateFile;

    private CalendarPlan plan;
    private CalendarPlan.Cursor cursor;
    private BukkitTask pollingTask;
    private long generation;
    private boolean pendingIo;
    private boolean managed;
    private boolean closed;
    private boolean loggedFailure;

    public CalendarScheduler(RandomEvents plugin) {
        this.plugin = plugin;
        this.configFile = new File(plugin.getDataFolder(), "calendar.yml");
        this.stateFile = new File(plugin.getDataFolder(), "calendar-state-v1.properties");
    }

    /** Reloads the separate calendar file. Call only from the primary thread. */
    public void reload() {
        requirePrimaryThread();
        assertReloadable();
        if (closed) {
            throw new IllegalStateException("Calendar scheduler is closed");
        }
        cancelPolling();
        generation++;
        plan = null;
        cursor = null;
        pendingIo = false;
        loggedFailure = false;

        if (!configFile.isFile()) {
            try {
                plugin.saveResource("calendar.yml", false);
            } catch (RuntimeException failure) {
                failClosed("Could not create calendar.yml: " + failure.getMessage());
                return;
            }
        }

        final YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(configFile);
        } catch (IOException | InvalidConfigurationException failure) {
            failClosed("calendar.yml is invalid: " + failure.getMessage());
            return;
        }
        if (!yaml.isInt("schema-version") || yaml.getInt("schema-version") != 1
                || !yaml.isBoolean("enabled")) {
            failClosed("calendar.yml requires schema-version: 1 and a boolean enabled value");
            return;
        }
        if (!yaml.getBoolean("enabled")) {
            managed = false;
            return;
        }

        managed = true;
        final CalendarPlan loaded;
        try {
            loaded = parsePlan(yaml);
        } catch (IllegalArgumentException failure) {
            failClosed("calendar.yml is invalid: " + failure.getMessage());
            return;
        }
        plan = loaded;
        pendingIo = true;
        final long loadGeneration = generation;
        final java.nio.file.Path path = stateFile.toPath();
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                CalendarPlan.State saved = null;
                IOException error = null;
                try {
                    saved = CalendarStateStore.load(path);
                } catch (Exception failure) {
                    error = failure instanceof IOException ioFailure
                            ? ioFailure : new IOException("calendar state read failed", failure);
                }
                final CalendarPlan.State state = saved;
                final IOException loadError = error;
                runPrimaryIfEnabled(() -> finishLoad(loadGeneration, loaded, state, loadError));
            });
        } catch (RuntimeException failure) {
            pendingIo = false;
            failClosed("Could not schedule calendar state read: " + failure.getMessage());
        }
    }

    /** Throws before legacy config mutation if an async state operation is pending. */
    public void assertReloadable() {
        requirePrimaryThread();
        if (pendingIo) {
            plugin.getLogger().info("[RandomEvents] Calendar reload rejected: local calendar state I/O is pending.");
            throw new IllegalStateException("Calendar state I/O is pending; retry reload shortly");
        }
    }

    public boolean managesAutomaticStarts() {
        return managed;
    }

    /** Invalidates callbacks and cancels polling. Call before Bukkit task cleanup. */
    public void close() {
        requirePrimaryThread();
        closed = true;
        generation++;
        managed = false;
        plan = null;
        cursor = null;
        pendingIo = false;
        cancelPolling();
    }

    private void finishLoad(long loadGeneration, CalendarPlan loaded,
            CalendarPlan.State state, IOException error) {
        requirePrimaryThread();
        if (closed || generation != loadGeneration || !managed) {
            return;
        }
        pendingIo = false;
        if (error != null) {
            failClosed("Could not read calendar state; automatic calendar starts remain disabled: "
                    + error.getMessage());
            return;
        }
        if (state != null && !state.zoneId().equals(loaded.zone().getId())) {
            plugin.getLogger().info("[Calendar] Timezone changed from " + state.zoneId() + " to "
                    + loaded.zone().getId() + "; retaining rotation index and using a fresh local readiness cutoff.");
        }
        plan = loaded;
        cursor = new CalendarPlan.Cursor(loaded, state, Instant.now());
        try {
            pollingTask = Bukkit.getScheduler().runTaskTimer(plugin, this::poll, POLL_TICKS, POLL_TICKS);
        } catch (RuntimeException failure) {
            failClosed("Could not schedule calendar polling: " + failure.getMessage());
        }
    }

    private void poll() {
        requirePrimaryThread();
        if (closed || !managed || pendingIo || plan == null || cursor == null) {
            return;
        }
        Optional<CalendarPlan.Claim> candidate = cursor.claim(Instant.now());
        if (candidate.isEmpty()) {
            return;
        }
        loggedFailure = false;
        final CalendarPlan.Claim claim = candidate.get();
        final long claimGeneration = generation;
        final java.nio.file.Path path = stateFile.toPath();
        pendingIo = true;
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                IOException error = null;
                try {
                    CalendarStateStore.save(path, claim.state());
                } catch (Exception failure) {
                    error = failure instanceof IOException ioFailure
                            ? ioFailure : new IOException("calendar state write failed", failure);
                }
                final IOException saveError = error;
                runPrimaryIfEnabled(() -> finishClaim(claimGeneration, claim, saveError));
            });
        } catch (RuntimeException failure) {
            pendingIo = false;
            diagnoseOnce("Could not schedule calendar state write; this slot is skipped: " + failure.getMessage());
        }
    }

    private void finishClaim(long claimGeneration, CalendarPlan.Claim claim, IOException error) {
        requirePrimaryThread();
        if (closed || generation != claimGeneration || !managed) {
            return;
        }
        pendingIo = false;
        if (error != null) {
            diagnoseOnce("Could not persist calendar state; this slot is skipped: " + error.getMessage());
            return;
        }
        Instant now = Instant.now();
        if (!CalendarPlan.current(claim, now) || plan == null || cursor == null) {
            return;
        }
        EventStartService service = plugin.getEventStartService();
        if (service == null || !service.isAccepting() || service.isBusy()
                || plugin.getMatchActive() != null || plugin.getTournamentActive() != null) {
            diagnoseOnce("Calendar slot skipped because an event is active or the start service is unavailable");
            return;
        }

        CalendarPlan.Game game = plan.games().get(claim.gameKey());
        if (game == null || !game.enabled() || game.matchName().isBlank()) {
            diagnoseOnce("Calendar slot skipped for unknown or disabled game key '" + claim.gameKey() + "'");
            return;
        }
        Match match = resolveMatch(game.matchName());
        if (match == null) {
            diagnoseOnce("Calendar slot skipped because match '" + game.matchName() + "' is missing or ambiguous");
            return;
        }
        int requiredPlayers = plan.minimumPlayers() == -1
                ? plugin.getReventConfig().getMinPlayers() : plan.minimumPlayers();
        if (!hasEnoughPlayers(requiredPlayers)) {
            diagnoseOnce("Calendar slot skipped because the minimum player count is not met");
            return;
        }
        if (!CalendarPlan.current(claim, Instant.now()) || service.isBusy()) {
            return;
        }
        try {
            var attempt = service.tryStartMatch(match, false);
            if (attempt == null || !attempt.isAccepted()) {
                diagnoseOnce("Calendar slot was not accepted by the guarded event start service");
            }
        } catch (RuntimeException failure) {
            diagnoseOnce("Calendar start failed; slot consumed: " + failure.getMessage());
        }
    }

    private Match resolveMatch(String configuredName) {
        String expected = configuredName.replace("<color>", String.valueOf(ChatColor.COLOR_CHAR));
        List<Match> matches = plugin.getMatches();
        if (matches == null) {
            return null;
        }
        Match found = null;
        for (Match match : new ArrayList<>(matches)) {
            if (match == null || match.getName() == null || !match.getName().equals(expected)) {
                continue;
            }
            if (found != null) {
                return null;
            }
            found = match;
        }
        if (found == null || Boolean.FALSE.equals(found.getEnabled())
                || Boolean.FALSE.equals(found.getEnabledSchedule())) {
            return null;
        }
        return found;
    }

    private boolean hasEnoughPlayers(int minimum) {
        if (minimum < 0) {
            return false;
        }
        int eligible = 0;
        List<String> blacklist = plugin.getReventConfig().getMinPlayersBlackList();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player != null && (blacklist == null || !blacklist.contains(player.getName()))) {
                eligible++;
            }
        }
        return eligible >= minimum;
    }

    private CalendarPlan parsePlan(YamlConfiguration yaml) {
        String zoneText = requireString(yaml, "timezone");
        ZoneId zone;
        try {
            zone = ZoneId.of(zoneText);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("zone is not a valid ZoneId", invalid);
        }
        if (!yaml.isInt("minimum-players")) {
            throw new IllegalArgumentException("minimum-players must be an integer");
        }
        int minimum = yaml.getInt("minimum-players");
        if (minimum < -1) {
            throw new IllegalArgumentException("minimum-players must be -1 or nonnegative");
        }

        ConfigurationSection gamesSection = yaml.getConfigurationSection("games");
        if (gamesSection == null) {
            throw new IllegalArgumentException("games section is required");
        }
        Map<String, CalendarPlan.Game> games = new HashMap<>();
        for (String key : gamesSection.getKeys(false)) {
            String base = "games." + key + ".";
            if (!yaml.isBoolean(base + "enabled") || !yaml.isString(base + "match-name")) {
                throw new IllegalArgumentException("game '" + key + "' requires boolean enabled and string match-name");
            }
            games.put(key, new CalendarPlan.Game(yaml.getBoolean(base + "enabled"), yaml.getString(base + "match-name")));
        }

        List<String> rotation = requireStringList(yaml, "rotation");
        ConfigurationSection windowsSection = yaml.getConfigurationSection("windows");
        if (windowsSection == null || windowsSection.getKeys(false).isEmpty()) {
            throw new IllegalArgumentException("at least one window is required");
        }
        List<CalendarPlan.Window> windows = new ArrayList<>();
        for (String windowName : windowsSection.getKeys(false)) {
            ConfigurationSection window = windowsSection.getConfigurationSection(windowName);
            if (window == null) {
                throw new IllegalArgumentException("window '" + windowName + "' must be a section");
            }
            Map<?, ?> raw = window.getValues(false);
            EnumSet<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
            for (String day : mapStringList(raw, "days")) {
                try {
                    days.add(DayOfWeek.valueOf(day.toUpperCase(java.util.Locale.ROOT)));
                } catch (RuntimeException invalid) {
                    throw new IllegalArgumentException("invalid day '" + day + "'", invalid);
                }
            }
            windows.add(new CalendarPlan.Window(days,
                    parseTimes(mapStringList(raw, "times")),
                    parseTimes(mapStringList(raw, "next-day-times"))));
        }
        return new CalendarPlan(zone, minimum, rotation, games, windows);
    }

    private static Set<LocalTime> parseTimes(List<String> values) {
        Set<LocalTime> result = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || !value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
                throw new IllegalArgumentException("time must be a real HH:mm minute: " + value);
            }
            try {
                LocalTime time = LocalTime.parse(value, CLOCK);
                if (time.getSecond() != 0 || time.getNano() != 0) {
                    throw new IllegalArgumentException("times must have minute precision");
                }
                result.add(time);
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("time must use HH:mm: " + value, invalid);
            }
        }
        return result;
    }

    private static List<String> requireStringList(YamlConfiguration yaml, String path) {
        Object value = yaml.get(path);
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(path + " must be a list of strings");
        }
        List<String> result = new ArrayList<>();
        for (Object element : list) {
            if (!(element instanceof String text)) {
                throw new IllegalArgumentException(path + " must contain only strings");
            }
            result.add(text);
        }
        return result;
    }

    private static List<String> mapStringList(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("window " + key + " must be a list of strings");
        }
        List<String> result = new ArrayList<>();
        for (Object element : list) {
            if (!(element instanceof String text)) {
                throw new IllegalArgumentException("window " + key + " must contain only strings");
            }
            result.add(text);
        }
        return result;
    }

    private static String requireString(YamlConfiguration yaml, String path) {
        if (!yaml.isString(path)) {
            throw new IllegalArgumentException(path + " must be a string");
        }
        return yaml.getString(path);
    }

    private void cancelPolling() {
        if (pollingTask != null) {
            pollingTask.cancel();
            pollingTask = null;
        }
    }

    private void failClosed(String message) {
        managed = true;
        plan = null;
        cursor = null;
        pendingIo = false;
        diagnoseOnce(message);
    }

    private void diagnoseOnce(String message) {
        if (!loggedFailure) {
            loggedFailure = true;
            plugin.getLogger().warning("[Calendar] " + message);
        }
    }

    private void runPrimaryIfEnabled(Runnable callback) {
        try {
            Bukkit.getScheduler().runTask(plugin, callback);
        } catch (RuntimeException failure) {
            plugin.getLogger().log(Level.FINE, "Calendar completion discarded during plugin shutdown", failure);
        }
    }

    private static void requirePrimaryThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Calendar scheduler state is primary-thread only");
        }
    }
}
