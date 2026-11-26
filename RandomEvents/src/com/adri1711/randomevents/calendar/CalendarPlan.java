package com.adri1711.randomevents.calendar;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Immutable, Bukkit-independent schedule rules for one local calendar zone. */
public final class CalendarPlan {
    public record Game(boolean enabled, String matchName) {
        public Game {
            Objects.requireNonNull(matchName, "matchName");
        }
    }

    public record Window(Set<DayOfWeek> days, Set<LocalTime> times, Set<LocalTime> nextDayTimes) {
        public Window {
            Objects.requireNonNull(days, "days");
            Objects.requireNonNull(times, "times");
            Objects.requireNonNull(nextDayTimes, "nextDayTimes");
            days = Set.copyOf(days);
            times = Set.copyOf(times);
            nextDayTimes = Set.copyOf(nextDayTimes);
            if (days.isEmpty()) {
                throw new IllegalArgumentException("A calendar window must name at least one day");
            }
            if (times.isEmpty() && nextDayTimes.isEmpty()) {
                throw new IllegalArgumentException("A calendar window must name at least one time");
            }
            requireMinuteTimes(times);
            requireMinuteTimes(nextDayTimes);
        }
    }

    public record State(String zoneId, LocalDateTime lastSlot, int nextIndex) {
        public State {
            Objects.requireNonNull(zoneId, "zoneId");
            Objects.requireNonNull(lastSlot, "lastSlot");
            try {
                ZoneId.of(zoneId);
            } catch (RuntimeException invalidZone) {
                throw new IllegalArgumentException("Invalid calendar zone id", invalidZone);
            }
            requireMinute(lastSlot, "lastSlot");
            if (nextIndex < 0) {
                throw new IllegalArgumentException("nextIndex must be nonnegative");
            }
        }
    }

    public record Claim(LocalDateTime localMinute, Instant minuteStart, String gameKey, State state) {
        public Claim {
            Objects.requireNonNull(localMinute, "localMinute");
            Objects.requireNonNull(minuteStart, "minuteStart");
            Objects.requireNonNull(gameKey, "gameKey");
            Objects.requireNonNull(state, "state");
            requireMinute(localMinute, "localMinute");
            if (!localMinute.equals(state.lastSlot())) {
                throw new IllegalArgumentException("claim state must persist its claimed local minute");
            }
        }
    }

    private final ZoneId zone;
    private final int minimumPlayers;
    private final List<String> rotation;
    private final Map<String, Game> games;
    private final List<Window> windows;

    public CalendarPlan(ZoneId zone, int minimumPlayers, List<String> rotation,
            Map<String, Game> games, List<Window> windows) {
        this.zone = Objects.requireNonNull(zone, "zone");
        if (minimumPlayers < -1) {
            throw new IllegalArgumentException("minimumPlayers must be -1 or nonnegative");
        }
        this.minimumPlayers = minimumPlayers;
        Objects.requireNonNull(rotation, "rotation");
        if (rotation.isEmpty()) {
            throw new IllegalArgumentException("rotation must not be empty");
        }
        List<String> rotationCopy = new ArrayList<>(rotation.size());
        for (String key : rotation) {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("rotation keys must not be null or blank");
            }
            rotationCopy.add(key);
        }
        this.rotation = List.copyOf(rotationCopy);

        Objects.requireNonNull(games, "games");
        Map<String, Game> gameCopy = new LinkedHashMap<>();
        for (Map.Entry<String, Game> entry : games.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("game keys must not be null or blank");
            }
            gameCopy.put(key, Objects.requireNonNull(entry.getValue(), "game entry"));
        }
        this.games = Collections.unmodifiableMap(gameCopy);

        Objects.requireNonNull(windows, "windows");
        if (windows.isEmpty()) {
            throw new IllegalArgumentException("windows must not be empty");
        }
        this.windows = List.copyOf(windows);
    }

    public ZoneId zone() {
        return zone;
    }

    public int minimumPlayers() {
        return minimumPlayers;
    }

    public List<String> rotation() {
        return rotation;
    }

    public Map<String, Game> games() {
        return games;
    }

    /** Tests one exact local minute, including a window's following-midnight times. */
    public boolean matches(LocalDateTime minute) {
        Objects.requireNonNull(minute, "minute");
        if (minute.getSecond() != 0 || minute.getNano() != 0) {
            return false;
        }
        LocalTime time = minute.toLocalTime();
        DayOfWeek day = minute.getDayOfWeek();
        DayOfWeek previousDay = day.minus(1);
        for (Window window : windows) {
            if ((window.days().contains(day) && window.times().contains(time))
                    || (window.days().contains(previousDay) && window.nextDayTimes().contains(time))) {
                return true;
            }
        }
        return false;
    }

    /** Local-minute cursor. The adapter must confine it to its primary thread. */
    public static final class Cursor {
        private final CalendarPlan plan;
        private LocalDateTime highWater;
        private int nextIndex;

        public Cursor(CalendarPlan plan, State loadedOrNull, Instant readyNow) {
            this.plan = Objects.requireNonNull(plan, "plan");
            Objects.requireNonNull(readyNow, "readyNow");
            LocalDateTime readyMinute = localMinute(readyNow, plan.zone);
            this.highWater = readyMinute;
            if (loadedOrNull != null) {
                if (loadedOrNull.zoneId().equals(plan.zone.getId())
                        && loadedOrNull.lastSlot().isAfter(highWater)) {
                    highWater = loadedOrNull.lastSlot();
                }
                this.nextIndex = loadedOrNull.nextIndex() % plan.rotation.size();
            }
        }

        /** Claims only the current due minute; missed slots are never replayed. */
        public Optional<Claim> claim(Instant now) {
            Objects.requireNonNull(now, "now");
            ZonedDateTime zonedMinute = now.atZone(plan.zone).withSecond(0).withNano(0);
            LocalDateTime local = zonedMinute.toLocalDateTime();
            if (!local.isAfter(highWater) || !plan.matches(local)) {
                return Optional.empty();
            }

            String gameKey = plan.rotation.get(nextIndex);
            nextIndex = (nextIndex + 1) % plan.rotation.size();
            highWater = local;
            State nextState = new State(plan.zone.getId(), local, nextIndex);
            return Optional.of(new Claim(local, zonedMinute.toInstant(), gameKey, nextState));
        }
    }

    /** Checks that an async completion still belongs to the exact absolute minute. */
    public static boolean current(Claim claim, Instant now) {
        if (claim == null || now == null) {
            return false;
        }
        Instant start = claim.minuteStart();
        return !now.isBefore(start) && now.isBefore(start.plusSeconds(60));
    }

    private static LocalDateTime localMinute(Instant instant, ZoneId zone) {
        return instant.atZone(zone).withSecond(0).withNano(0).toLocalDateTime();
    }

    private static void requireMinuteTimes(Set<LocalTime> times) {
        for (LocalTime time : times) {
            if (time.getSecond() != 0 || time.getNano() != 0) {
                throw new IllegalArgumentException("calendar times must have minute precision");
            }
        }
    }

    private static void requireMinute(LocalDateTime value, String name) {
        if (value.getSecond() != 0 || value.getNano() != 0) {
            throw new IllegalArgumentException(name + " must have minute precision");
        }
    }
}
