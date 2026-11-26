"""Read-only source contract checks; authored for the post-gate check, not executed."""

from pathlib import Path
import re
import sys


ROOT = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
JAVA = ROOT / "RandomEvents/src/com/adri1711/randomevents"


def read(relative):
    return (JAVA / relative).read_text(encoding="utf-8")


def require(condition, message):
    if not condition:
        raise AssertionError(message)
def java_method_body(source, method_name):
    """Return a complete Java method by matching braces from its signature."""
    signature = re.search(r"\b" + re.escape(method_name) + r"\s*\([^)]*\)\s*\{", source)
    if signature is None:
        return None
    opening = source.find("{", signature.start())
    depth = 0
    for index in range(opening, len(source)):
        if source[index] == "{":
            depth += 1
        elif source[index] == "}":
            depth -= 1
            if depth == 0:
                return source[signature.start():index + 1]
    return None


plugin = read("RandomEvents.java")
service = read("guard/EventStartService.java")
match = read("match/MatchActive.java")
tournament = read("match/TournamentActive.java")
gui = read("listeners/GUI.java")
commands = read("commands/ComandosExecutor.java")
random_utils = read("util/UtilsRandomEvents.java")

# Constructor centralization and first-operation permit consumption.
all_java = list((JAVA).rglob("*.java"))
direct_match = []
direct_tournament = []
for path in all_java:
    text = path.read_text(encoding="utf-8")
    if path.name != "EventStartService.java":
        if re.search(r"new\s+MatchActive\s*\(", text):
            direct_match.append(str(path.relative_to(ROOT)))
        if re.search(r"new\s+TournamentActive\s*\(", text):
            direct_tournament.append(str(path.relative_to(ROOT)))
require(not direct_match, "unguarded MatchActive construction remains: " + repr(direct_match))
require(not direct_tournament, "unguarded TournamentActive construction remains: " + repr(direct_tournament))
require(re.search(r"super\(\);\s*plugin\.getEventStartService\(\)\.requireMatchConstruction", match),
        "MatchActive constructor must consume its permit immediately after super")
require(re.search(r"super\(\);\s*plugin\.getEventStartService\(\)\.requireTournamentConstruction", tournament),
        "TournamentActive constructor must consume its permit immediately after super")

# Real service publishes once and event calls exist only on accepted matches/rounds.
require("guard.start(Collections.singletonList(identity), lease ->" in service,
        "standalone start must reserve before constructing")
require("tryStartTournamentRound" in service and "guard.addIdentity(sessionLease, identity)" in service,
        "tournament round must join the existing lease")
require('replace("<color>"' in service and "Locale.ROOT" in service and "ChatColor.stripColor" in service,
        "arena name identity must be color/case/whitespace normalized")
require("firstWorld.getUID()" in service and "secondWorld.getUID()" in service and "getBlockX()" in service
        and "getBlockY()" in service and "getBlockZ()" in service,
        "optional region key must use world UUID and block coordinates")
require("mayPublishMatch" in plugin and "mayPublishTournament" in plugin,
        "legacy setters must validate ownership")
require("assertIdleForReload()" in plugin, "reload must reject active/closed service")
require("stopAccepting()" in plugin and "clearAfterTasksCancelled()" in plugin,
        "disable must close before clearing ownership")
require("eventStartService.isBusy()" in plugin, "automatic timer must retain a live reservation")

# Every GUI side effect that consumes credits or changes cooldown follows success.
helper = re.search(r"private boolean tryStartGuiMatch\([^}]+\}", gui, re.S)
require(helper is not None, "GUI start helper not found")
helper_text = helper.group(0)
require(helper_text.index("tryStartMatch") < helper_text.index("removeCredits"),
        "GUI credit charging must follow accepted start")
for line in gui.splitlines():
    if "tryStartGuiMatch(" not in line or "private boolean tryStartGuiMatch(" in line:
        continue
    require(re.match(r"^\s*if\s*\(\s*tryStartGuiMatch\(", line) is not None,
            "GUI helper call must gate success side effects")

# Tournament cleanup and delayed callbacks use copied lists/exact child handles.
advance_text = java_method_body(match, "advanceTournamentAfterCleanup")
require(advance_text is not None, "cleanup-first tournament helper not found")
require(advance_text.index("reiniciaValoresPartida(false)") < advance_text.index("parent.nextGame"),
        "the previous child must finish cleanup before a next round")
require("tryStartTournamentRound(TournamentActive.this, selectedMatch" in tournament,
        "initial tournament callback must pass its TournamentActive owner")
require("ownsTournament(TournamentActive.this)" in tournament
        and "ownsMatch(acceptedChild)" in tournament,
        "delayed next-round runnable must bind exact parent and child")
require("new MatchActive" not in tournament, "tournament must not bypass the service")
require("new TournamentActive" not in tournament, "tournament must not construct another owner")
require("tryStartMatch(m" in random_utils, "random helper must delegate construction")
require("ReventSpawnEvent" not in commands and "ReventSpawnEvent" not in gui,
        "entry points must not duplicate spawn events")

# Review R1-R3: orderly parent cancellation and primary-thread ownership/effects.
next_body = java_method_body(tournament, "nextGame")
cancel_body = java_method_body(tournament, "cancelAfterRoundFailure")
require(next_body is not None and next_body.count("cancelAfterRoundFailure(") == 2,
        "both next-round failure branches must cancel the exact parent")
require(cancel_body is not None and "participants.addAll(winners)" in cancel_body
        and "participants.addAll(spectators)" in cancel_body and "participants.remove(null)" in cancel_body,
        "post-child cancellation must copy and deduplicate remaining child outcome participants")
require("participants.addAll(getPlayersSpectators())" not in cancel_body
        and "participants.addAll(getPlayersObj())" not in cancel_body,
        "post-child cancellation must never resurrect departed parent-only registrations")
require("finalizaPartida(new ArrayList<Player>(), participantsCopy, Boolean.FALSE, Boolean.TRUE)" in cancel_body
        and "completeTournament" not in cancel_body and "guard.release" not in cancel_body,
        "failed next round must use orderly cancellation without rewards/direct token release")
round_body = java_method_body(service, "tryStartTournamentRound")
require(round_body.index("!guard.isAccepting()") < round_body.index("guard.addIdentity")
        < round_body.index("new MatchActive"), "closed admission must precede round construction")
for method, owner_field in (("ownsMatch", "matchOwner"), ("ownsTournament", "tournamentOwner")):
    body = java_method_body(service, method)
    require(body.index("Bukkit.isPrimaryThread()") < body.index(owner_field)
            < body.index("guard.isCurrent(sessionLease)"), "ownership decisions must be on the primary thread")
waiting_region = match[match.index("public void matchWaitingPlayers()"):
                       match.index("public void prepareScoreboards(")]
require("runTaskLaterAsynchronously" not in waiting_region,
        "waiting lifecycle timers must run on the primary thread")
waiting_lines = waiting_region.splitlines()
for index, line in enumerate(waiting_lines):
    if "joinRandomEvent(plugin, p, getPassword())" in line or "UtilsRandomEvents.playSound(plugin, p," in line:
        require("ownsMatch(MatchActive.this)" in "\n".join(waiting_lines[max(0, index-4):index]),
                "queued join/sound effect must recheck the exact match")
gem_body = java_method_body(match, "empiezaTemporizadorGemas")
require("runTaskLaterAsynchronously" not in gem_body and "runTaskLater(" in gem_body,
        "gem continuation must run on the primary thread")
decrement = gem_body.index("numeroSegRestantes--")
require("ownsMatch(MatchActive.this)" in gem_body[max(0, decrement-220):decrement],
        "queued gem effect must recheck the exact match")

print("source contract assertions passed")
