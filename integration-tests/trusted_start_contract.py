"""Static start-transfer source contract. Authored for deferred QA; not run in this packet."""
from pathlib import Path
import re
import sys

ROOT = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
JAVA = ROOT / "RandomEvents/src/com/adri1711/randomevents"

def read(relative):
    return (JAVA / relative).read_text(encoding="utf-8")

def body_for(source, signature_pattern):
    match = re.search(signature_pattern, source)
    if match is None:
        return None
    opening = source.find("{", match.start())
    depth = 0
    for index in range(opening, len(source)):
        if source[index] == "{":
            depth += 1
        elif source[index] == "}":
            depth -= 1
            if depth == 0:
                return source[match.start():index + 1]
    return None

def require(condition, message):
    if not condition:
        raise AssertionError(message)

match = read("match/MatchActive.java")
bridge = read("compat/TrustedEventTeleports.java")
pom = (ROOT / "RandomEvents/pom-trusted-start-v2.xml").read_text(encoding="utf-8")
base_pom = (ROOT / "RandomEvents/pom-trusted-teleports-v1.xml").read_text(encoding="utf-8")

# The new helper rejects stale, offline, nonparticipant and off-thread transfers before the API call.
start_helper = body_for(match, r"private void teleportaPlayerInicio\(Player p, Location destination\)")
require(start_helper is not None, "private guarded start transfer helper must exist")
checks = ["Bukkit.isPrimaryThread()", "ownsMatch(this)", "Boolean.TRUE.equals(getPlaying())",
          "p == null", "p.isOnline()", "getPlayersObj().contains(p)"]
for check in checks:
    require(check in start_helper, "start transfer must check " + check)
require(start_helper.index("getPlayersObj().contains(p)") < start_helper.index("TrustedEventTeleports.teleport"),
        "live participant validation must precede the trusted API call")
require("if (!TrustedEventTeleports.teleport(plugin, p, destination))" in start_helper
        and "Could not complete trusted start teleport" in start_helper,
        "a rejected API result must be logged without a forced retry")

# All three start-selector destinations route through the helper, with checkpoint operations retained.
selector = body_for(match, r"private void teleportaPlayer\(Player p\)")
require(selector is not None and selector.count("teleportaPlayerInicio(p, loc);") == 3,
        "WDROP, team-spawn and default-spawn start selection must use the guarded helper")
require(selector.count("getCheckpoints().put(p.getName(), loc)") == 3
        and "getWaterDrops().get(getStep().get(p)).getSpawn()" in selector
        and "match.getSpawns().get(getEquipo(p))" in selector
        and "getSpawnPoint(getPlayerHandler().getPlayersObj().indexOf(p))" in selector,
        "existing start destinations and checkpoint writes must remain")
require("UtilsRandomEvents.teleportaPlayer(p, loc, plugin)" not in selector,
        "start selectors must not bypass the trusted helper")

# BOMB_TAG direct participant starts remain on the same shared selector.
start_method = body_for(match, r"public void comienzaPartida\(\)")
bomb_start = None
if start_method is not None and "case BOMB_TAG:" in start_method:
    bomb_start = start_method[start_method.index("case BOMB_TAG:"): ]
    next_case = re.search(r"\n\s*case [A-Z0-9_]+:", bomb_start[1:])
    if next_case is not None:
        bomb_start = bomb_start[:next_case.start() + 1]
participant_start = body_for(match, r"public void iniciaPlayer\(Player p\)")
team_start = body_for(match, r"public void iniciaPlayerTeam\(Player p\)")
require(bomb_start is not None and "teleportaPlayer(p);" in bomb_start
        and participant_start is not None and "teleportaPlayer(p);" in participant_start
        and team_start is not None and "teleportaPlayer(p);" in team_start,
        "BOMB_TAG and team participant starts must keep using the shared selector")

# Immediate Beast holding point is guarded; its existing message, stats, kit and delayed selector remain.
beast = body_for(match, r"public void iniciaPlayerBeast\(Player p\)")
require(beast is not None and "teleportaPlayerInicio(p, getMatch().getBeastSpawn());" in beast,
        "immediate Beast holding-point transfer must use the guarded helper")
for text in ("getYouBeast()", "updateTries(p, match.getMinigame(), plugin)", "ponInventarioBeast(p)",
             "runTaskLater(", "teleportaPlayer(p);", "getSecondsMobSpawn()"):
    require(text in beast, "existing Beast start behavior must remain: " + text)
require(beast.index("teleportaPlayerInicio") < beast.index("getYouBeast()")
        < beast.index("updateTries") < beast.index("ponInventarioBeast") < beast.index("runTaskLater"),
        "existing Beast setup ordering must remain")
require(start_method is not None and start_method.count("iniciaPlayerBeast(p);") == 2
        and "case ESCAPE_FROM_BEAST:" in start_method and "case HIDE_AND_SEEK:" in start_method,
        "both existing Beast role dispatches must retain the guarded holding-point route")

# Distinct spectator and KOTH respawn callers retain their prior API paths.
spectator = body_for(match, r"public void mandaSpectatorPlayer\(Player p\)")
require(spectator is not None and "UtilsRandomEvents.teleportaPlayer(p, loc, plugin)" in spectator
        and "teleportaPlayerInicio" not in spectator,
        "spectator transfer must not be included in the start exception")
koth = body_for(match, r"private void reiniciaDefault\(Player p\)")
require(koth is not None and "TrustedEventTeleports.teleport(plugin, p, loc2)" in koth,
        "previously scoped KOTH respawn integration must remain intact")
require("setCancelled" not in bridge and "setMetadata" not in bridge and "Permission" not in bridge,
        "trusted start path must not add a broad cancellation, tag or permission bypass")

# The output recipe differs from v1 only in its isolated target and artifact suffix.
require("target/trusted-start-v2" in pom and "-trusted-start-v2</finalName>" in pom,
        "new build recipe must use its isolated output identity")
require(pom.replace("target/trusted-start-v2", "target/trusted-teleports-v1")
        .replace("-trusted-start-v2</finalName>", "-trusted-teleports-v1</finalName>") == base_pom,
        "POM recipe may change only output directory and finalName")

print("trusted start source contract assertions passed")
