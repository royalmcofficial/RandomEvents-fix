"""Read-only source assertions for the editable calendar; authored, not executed."""

from pathlib import Path
import sys


ROOT = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
JAVA = ROOT / "RandomEvents/src/com/adri1711/randomevents"


def read(relative):
    return (JAVA / relative).read_text(encoding="utf-8")


def require(condition, message):
    if not condition:
        raise AssertionError(message)


scheduler = read("calendar/CalendarScheduler.java")
plugin = read("RandomEvents.java")
service = read("guard/EventStartService.java")
plan = read("calendar/CalendarPlan.java")
store = read("calendar/CalendarStateStore.java")
resource = (ROOT / "RandomEvents/calendar.yml").read_text(encoding="utf-8")
pom = (ROOT / "RandomEvents/pom.xml").read_text(encoding="utf-8")
recipe = (ROOT / "RandomEvents/pom-calendar.xml").read_text(encoding="utf-8")

# Calendar adapter keeps file access on bounded async Bukkit tasks and all state/start decisions on main.
require("runTaskAsynchronously" in scheduler and "runPrimaryIfEnabled" in scheduler,
        "calendar state load/save must leave file I/O off the primary thread")
require("pendingIo" in scheduler and "CalendarStateStore.save(path, claim.state())" in scheduler,
        "only one state operation may be outstanding and a claim must persist before dispatch")
require(scheduler.index("CalendarStateStore.save(path, claim.state())")
        < scheduler.index("private void finishClaim"), "claim persistence must precede completion dispatch")
require("CalendarPlan.current(claim, now)" in scheduler and "tryStartMatch(match, false)" in scheduler,
        "a claimed event must still be current and start through the guarded service")
require("isBusy()" in scheduler and "hasEnoughPlayers" in scheduler,
        "calendar dispatch must recheck active-event guard and player minimum")
require("getMatches()" in scheduler and "getEnabledSchedule()" in scheduler
        and "found != null" in scheduler, "match resolver must use exact existing names and reject ambiguity")
require("escogeMatchActiveAleatoria(" not in scheduler
        and "nextInt(" not in scheduler and "tryStartTournament(" not in scheduler,
        "calendar path must not fall back to random/tournament selection")
require("close()" in scheduler and "generation++" in scheduler and "cancelPolling()" in scheduler,
        "shutdown/reload must invalidate callbacks and polling")
require("new CalendarPlan.Cursor(loaded, state, Instant.now())" in scheduler,
        "cursor readiness must skip elapsed/current startup minute")
require("CalendarStateStore.load(path)" in scheduler,
        "state must load from the bounded local store")
require('requireString(yaml, "timezone")' in scheduler
        and 'yaml.getConfigurationSection("windows")' in scheduler,
        "adapter must consume the accepted timezone and named-window YAML schema")
require("windowsSection.getConfigurationSection(windowName)" in scheduler
        and "getMapList(\"windows\")" not in scheduler,
        "calendar windows must be parsed from their named sections")
require('!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")' in scheduler,
        "calendar clock values must be strict real HH:mm minutes")
require("assertReloadable();" in scheduler and "pendingIo" in scheduler,
        "calendar reload must refuse to invalidate pending state I/O")
require("if (found != null)" in scheduler
        and "Boolean.FALSE.equals(found.getEnabledSchedule())" in scheduler,
        "exact duplicate names are ambiguous before schedule-enabled dispatch")

# Legacy timers are cancelled/invalidated whenever managed mode or lifecycle changes.
require("calendarScheduler.reload()" in plugin and "calendarScheduler.close()" in plugin,
        "calendar lifecycle must be connected to enable/reload/disable")
require("calendarScheduler.assertReloadable()" in plugin and "cancelAutomaticTimer()" in plugin,
        "reload must reject pending calendar I/O before config mutation and cancel legacy timer")
require("calendarScheduler.managesAutomaticStarts()" in plugin
        and "scheduledGeneration != legacyAutomaticGeneration" in plugin,
        "legacy timer callback must not survive calendar-mode toggle/reload")
require("private void cancelAutomaticTimer()" in plugin,
        "legacy schedule handle must have one cancellation path")
require("tryStartMatch" not in scheduler or "service.tryStartMatch(match, false)" in scheduler,
        "calendar start must use the central start service")
require("EventStartService" in service and "tryStartMatch" in service,
        "central event start service must remain the calendar start boundary")

# Default resource is inert and adds no invented match names or player translations.
require("schema-version: 1" in resource and "enabled: false" in resource
        and "timezone: Europe/Ljubljana" in resource, "default calendar must be disabled and use Ljubljana zone")
require('match-name: ""' in resource and "enabled: false" in resource,
        "future game examples must be non-active blank placeholders")
require('next-day-times: ["00:00"]' in resource,
        "weekend closing midnight must be represented as next-day time")
require("<include>calendar.yml</include>" in pom and "<include>calendar.yml</include>" in recipe,
        "calendar resource must be packaged by canonical and isolated POM recipes")
require("target/calendar" in recipe and "-calendar</finalName>" in recipe,
        "calendar POM must isolate output and artifact name")
require("public static boolean current(Claim claim, Instant now)" in plan
        and "public static void save(Path file, CalendarPlan.State state)" in store,
        "adapter must use the frozen pure calendar APIs")

print("calendar source contract assertions passed")
