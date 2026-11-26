import com.adri1711.randomevents.calendar.CalendarPlan;
import com.adri1711.randomevents.calendar.CalendarStateStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure JDK source fixture; execute only with a caller-supplied disposable scratch directory. */
public final class CalendarPlanFixture {
    private static final ZoneId LJUBLJANA = ZoneId.of("Europe/Ljubljana");
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);

    private CalendarPlanFixture() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Pass one caller-owned disposable scratch directory");
        }
        CalendarPlan plan = standardPlan();
        testWindowsAndMidnights(plan);
        testOverlapAndRotation(plan);
        testReadinessAndHighWater(plan);
        testClockJumps(plan);
        testZoneChange(plan);
        testDaylightTransitions();
        testDefensiveCopies();
        testStateStore(Path.of(args[0]));
        System.out.println("calendar plan fixture assertions passed");
    }

    private static CalendarPlan standardPlan() {
        Set<LocalTime> weekdayTimes = Set.of(time(14), time(16), time(18), time(20), time(22));
        Set<LocalTime> weekendTimes = hours(10, 23);
        CalendarPlan.Window weekdays = new CalendarPlan.Window(
                EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), weekdayTimes, Set.of());
        CalendarPlan.Window weekend = new CalendarPlan.Window(
                EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), weekendTimes, Set.of(LocalTime.MIDNIGHT));
        Map<String, CalendarPlan.Game> games = new HashMap<>();
        games.put("boat-race", new CalendarPlan.Game(true, "Boat Race"));
        games.put("spleef", new CalendarPlan.Game(true, "Spleef"));
        games.put("disabled", new CalendarPlan.Game(false, "Disabled Match"));
        return new CalendarPlan(LJUBLJANA, -1,
                List.of("boat-race", "unknown", "spleef", "disabled"), games, List.of(weekdays, weekend));
    }

    private static void testWindowsAndMidnights(CalendarPlan plan) {
        require(plan.matches(at(MONDAY, 14, 0)), "weekday 14:00 must match");
        require(plan.matches(at(MONDAY, 16, 0)), "weekday 16:00 must match");
        require(plan.matches(at(MONDAY, 22, 0)), "weekday 22:00 must match");
        require(!plan.matches(at(MONDAY, 15, 0)), "odd weekday hours must not match");
        require(!plan.matches(at(MONDAY, 23, 0)), "weekday quiet hours must not match");

        LocalDate saturday = LocalDate.of(2026, 11, 28);
        LocalDate sunday = saturday.plusDays(1);
        require(plan.matches(at(saturday, 10, 0)), "Saturday 10:00 must match");
        require(plan.matches(at(saturday, 23, 0)), "Saturday 23:00 must match");
        require(!plan.matches(at(saturday, 9, 0)), "Saturday before 10:00 must not match");
        require(!plan.matches(at(saturday, 0, 0)), "ordinary Saturday midnight must not match");
        require(plan.matches(at(sunday, 0, 0)), "Saturday next-day midnight must match Sunday 00:00");
        require(plan.matches(at(MONDAY, 0, 0)), "Sunday next-day midnight must match Monday 00:00");
        require(!plan.matches(at(MONDAY.plusDays(1), 0, 0)), "Tuesday midnight must not match");
        require(!plan.matches(at(sunday, 1, 0)), "Sunday 01:00 must not match");
        require(!plan.matches(at(MONDAY, 10, 0)), "ordinary Monday 10:00 must not match");
    }

    private static void testOverlapAndRotation(CalendarPlan plan) {
        CalendarPlan.Window first = new CalendarPlan.Window(Set.of(DayOfWeek.MONDAY), Set.of(time(14)), Set.of());
        CalendarPlan.Window overlap = new CalendarPlan.Window(Set.of(DayOfWeek.MONDAY), Set.of(time(14)), Set.of());
        CalendarPlan overlappingPlan = new CalendarPlan(LJUBLJANA, 0, plan.rotation(), plan.games(),
                List.of(first, overlap));
        CalendarPlan.Cursor overlappingCursor = new CalendarPlan.Cursor(overlappingPlan, null,
                instant(MONDAY, 13, 59));
        require(overlappingCursor.claim(instant(MONDAY, 14, 0)).isPresent(), "overlapping windows make one claim");
        require(overlappingCursor.claim(instant(MONDAY, 14, 0)).isEmpty(), "overlap must not duplicate a slot");

        CalendarPlan.Cursor cursor = new CalendarPlan.Cursor(plan, null, instant(MONDAY, 13, 59));
        CalendarPlan.Claim boat = cursor.claim(instant(MONDAY, 14, 0)).orElseThrow();
        CalendarPlan.Claim unknown = cursor.claim(instant(MONDAY, 16, 0)).orElseThrow();
        CalendarPlan.Claim spleef = cursor.claim(instant(MONDAY, 18, 0)).orElseThrow();
        CalendarPlan.Claim disabled = cursor.claim(instant(MONDAY, 20, 0)).orElseThrow();
        require(boat.gameKey().equals("boat-race"), "rotation begins with its configured first key");
        require(unknown.gameKey().equals("unknown") && !plan.games().containsKey(unknown.gameKey()),
                "unknown catalog keys remain claims for a safe adapter skip");
        require(spleef.gameKey().equals("spleef"), "rotation advances in configured order");
        require(disabled.gameKey().equals("disabled") && !plan.games().get("disabled").enabled(),
                "disabled game keys remain claims without substitution");
        require(disabled.state().nextIndex() == 0, "rotation index wraps after every claimed slot");
    }

    private static void testReadinessAndHighWater(CalendarPlan plan) {
        CalendarPlan.Cursor justReady = new CalendarPlan.Cursor(plan, null, instant(MONDAY, 14, 0));
        require(justReady.claim(instant(MONDAY, 14, 0)).isEmpty(), "readiness minute must be skipped");
        require(justReady.claim(instant(MONDAY, 16, 0)).orElseThrow().gameKey().equals("boat-race"),
                "skipped readiness slot must not advance the rotation");

        CalendarPlan.State persisted = new CalendarPlan.State(LJUBLJANA.getId(),
                LocalDateTime.of(2026, 11, 30, 14, 0), 2);
        CalendarPlan.Cursor resumed = new CalendarPlan.Cursor(plan, persisted, instant(MONDAY, 13, 59));
        require(resumed.claim(instant(MONDAY, 14, 0)).isEmpty(), "persisted local high-water must suppress a duplicate");
        require(resumed.claim(instant(MONDAY, 16, 0)).orElseThrow().gameKey().equals("spleef"),
                "restart preserves and normalizes the persisted rotation position");
    }

    private static void testClockJumps(CalendarPlan plan) {
        CalendarPlan.Cursor forward = new CalendarPlan.Cursor(plan, null, instant(MONDAY, 13, 59));
        require(forward.claim(instant(MONDAY, 15, 59)).isEmpty(), "a forward jump must not replay missed slots");
        require(forward.claim(instant(MONDAY, 16, 0)).orElseThrow().gameKey().equals("boat-race"),
                "only the current due minute can be claimed after a jump");

        CalendarPlan.Cursor backward = new CalendarPlan.Cursor(plan, null, instant(MONDAY, 13, 59));
        CalendarPlan.Claim first = backward.claim(instant(MONDAY, 14, 0)).orElseThrow();
        require(backward.claim(instant(MONDAY, 13, 0)).isEmpty(), "backward clock must not duplicate a claim");
        require(backward.claim(instant(MONDAY, 14, 30)).isEmpty(), "same local high-water minute stays suppressed");
        require(backward.claim(instant(MONDAY, 16, 0)).isPresent(), "clock may proceed after the high-water");
        require(CalendarPlan.current(first, first.minuteStart()), "claim is current at its exact start");
        require(CalendarPlan.current(first, first.minuteStart().plusSeconds(59)), "claim remains current within the minute");
        require(!CalendarPlan.current(first, first.minuteStart().minusNanos(1)), "claim is invalid before its start");
        require(!CalendarPlan.current(first, first.minuteStart().plusSeconds(60)), "claim expires at the next minute");
    }

    private static void testZoneChange(CalendarPlan plan) {
        CalendarPlan.State oldZone = new CalendarPlan.State("UTC", LocalDateTime.of(2030, 1, 1, 0, 0), 3);
        CalendarPlan.Cursor changed = new CalendarPlan.Cursor(plan, oldZone, instant(MONDAY, 13, 59));
        require(changed.claim(instant(MONDAY, 14, 0)).orElseThrow().gameKey().equals("disabled"),
                "zone change resets local cutoff but keeps the normalized rotation index");
    }

    private static void testDaylightTransitions() {
        CalendarPlan.Window springWindow = new CalendarPlan.Window(Set.of(DayOfWeek.SUNDAY),
                Set.of(LocalTime.of(2, 30)), Set.of());
        CalendarPlan springPlan = new CalendarPlan(LJUBLJANA, 0, List.of("spring"),
                Map.of("spring", new CalendarPlan.Game(true, "Spring")), List.of(springWindow));
        CalendarPlan.Cursor spring = new CalendarPlan.Cursor(springPlan, null, Instant.parse("2026-03-29T00:15:00Z"));
        require(spring.claim(Instant.parse("2026-03-29T01:30:00Z")).isEmpty(),
                "nonexistent spring-forward local time cannot be claimed");

        CalendarPlan.Window autumnWindow = new CalendarPlan.Window(Set.of(DayOfWeek.SUNDAY),
                Set.of(LocalTime.of(2, 30)), Set.of());
        CalendarPlan autumnPlan = new CalendarPlan(LJUBLJANA, 0, List.of("autumn"),
                Map.of("autumn", new CalendarPlan.Game(true, "Autumn")), List.of(autumnWindow));
        CalendarPlan.Cursor autumn = new CalendarPlan.Cursor(autumnPlan, null, Instant.parse("2026-10-25T00:15:00Z"));
        Instant firstOccurrence = Instant.parse("2026-10-25T00:30:00Z");
        Instant secondOccurrence = Instant.parse("2026-10-25T01:30:00Z");
        CalendarPlan.Claim foldClaim = autumn.claim(firstOccurrence).orElseThrow();
        require(autumn.claim(secondOccurrence).isEmpty(), "repeated autumn local minute is deduplicated");
        require(!CalendarPlan.current(foldClaim, secondOccurrence),
                "a delayed async result cannot treat the second fold as the first absolute minute");
    }

    private static void testDefensiveCopies() {
        EnumSet<DayOfWeek> days = EnumSet.of(DayOfWeek.MONDAY);
        Set<LocalTime> times = new HashSet<>(Set.of(time(14)));
        CalendarPlan.Window window = new CalendarPlan.Window(days, times, Set.of());
        List<String> rotation = new ArrayList<>(List.of("one"));
        Map<String, CalendarPlan.Game> games = new HashMap<>();
        games.put("one", new CalendarPlan.Game(true, "Match One"));
        List<CalendarPlan.Window> windows = new ArrayList<>(List.of(window));
        CalendarPlan copied = new CalendarPlan(LJUBLJANA, -1, rotation, games, windows);
        days.clear();
        times.clear();
        rotation.clear();
        games.clear();
        windows.clear();
        require(copied.matches(at(MONDAY, 14, 0)), "constructor snapshots caller collections");
        require(copied.rotation().equals(List.of("one")) && copied.games().containsKey("one"),
                "public collections remain stable after caller mutation");
        expectUnsupported(() -> copied.rotation().add("two"));
        expectUnsupported(() -> copied.games().put("two", new CalendarPlan.Game(true, "Match Two")));
        expectUnsupported(() -> window.days().add(DayOfWeek.TUESDAY));
    }

    private static void testStateStore(Path callerScratch) throws IOException {
        Files.createDirectories(callerScratch);
        Path scratch = Files.createTempDirectory(callerScratch, "calendar-plan-fixture-");
        Path missing = scratch.resolve("missing.properties");
        require(CalendarStateStore.load(missing) == null, "missing state file returns null");

        CalendarPlan.State expected = new CalendarPlan.State(LJUBLJANA.getId(),
                LocalDateTime.of(2026, 11, 30, 16, 0), 2);
        Path stateFile = scratch.resolve("state.properties");
        CalendarStateStore.save(stateFile, expected);
        require(expected.equals(CalendarStateStore.load(stateFile)), "state file round-trips");

        Path corrupt = scratch.resolve("corrupt.properties");
        Files.writeString(corrupt, "this-is-not-a-calendar-state=true\n");
        expectIOException(() -> CalendarStateStore.load(corrupt));

        Path unsupported = scratch.resolve("unsupported.properties");
        Files.writeString(unsupported, "schema-version=2\nzone=Europe/Ljubljana\n"
                + "last-slot=2026-11-30T16:00\nnext-index=2\n");
        expectIOException(() -> CalendarStateStore.load(unsupported));
    }

    private static Set<LocalTime> hours(int start, int end) {
        Set<LocalTime> times = new HashSet<>();
        for (int hour = start; hour <= end; hour++) {
            times.add(time(hour));
        }
        return Set.copyOf(times);
    }

    private static LocalTime time(int hour) {
        return LocalTime.of(hour, 0);
    }

    private static LocalDateTime at(LocalDate date, int hour, int minute) {
        return date.atTime(hour, minute);
    }

    private static Instant instant(LocalDate date, int hour, int minute) {
        return at(date, hour, minute).atZone(LJUBLJANA).toInstant();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectUnsupported(CheckedAction action) {
        try {
            action.run();
        } catch (UnsupportedOperationException expected) {
            return;
        } catch (Exception other) {
            throw new AssertionError("unexpected exception", other);
        }
        throw new AssertionError("expected immutable collection");
    }

    private static void expectIOException(IoAction action) {
        try {
            action.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("expected malformed state to fail with IOException");
    }

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws Exception;
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }
}
