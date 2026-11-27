"""Static source contract for trusted RE teleports; authored only, not executed in this packet."""

from pathlib import Path
import re
import sys

ROOT = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
JAVA = ROOT / "RandomEvents/src/com/adri1711/randomevents"

def source(relative):
    return (JAVA / relative).read_text(encoding="utf-8")

def method_body(text, name):
    match = re.search(r"\b" + re.escape(name) + r"\s*\([^)]*\)\s*\{", text)
    if match is None:
        return None
    opening = text.find("{", match.start())
    depth = 0
    for index in range(opening, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[match.start():index + 1]
    return None

def require(ok, message):
    if not ok:
        raise AssertionError(message)

bridge = source("compat/TrustedEventTeleports.java")
match = source("match/MatchActive.java")
utils = source("util/UtilsRandomEvents.java")
recipe = (ROOT / "RandomEvents/pom-trusted-teleports-v1.xml").read_text(encoding="utf-8")
base_recipe = (ROOT / "RandomEvents/pom-reload-diagnostic-v1.xml").read_text(encoding="utf-8")

# Optional runtime integration is reflection-only over the shared Bukkit API.
require("getPlugin(\"CombatLog\")" in bridge and "getMethod(\"teleportForRandomEvents\"" in bridge,
        "bridge must locate the enabled CombatLog instance and its public method")
require("Plugin.class, Player.class" in bridge and "Location.class" in bridge,
        "reflection signature must use shared Bukkit types")
require("Boolean.TRUE.equals(result)" in bridge and "return false;" in bridge,
        "bridge must fail closed when trusted invocation does not succeed")
require("NoSuchMethodException" in bridge and "normalTeleport(plugin, player, destination)" in bridge,
        "missing API must diagnose then retain normal teleport behavior")
require("InvocationTargetException" in bridge and "return false;" in bridge,
        "invoked API failures must not retry via direct teleport")
require("isPrimaryThread()" in bridge and "isOnline()" in bridge and "isFinite(target.getX())" in bridge,
        "bridge must validate main-thread, player and finite target context")
require("setCancelled" not in bridge and "setMetadata" not in bridge and "Permission" not in bridge,
        "bridge must not bypass protections through event cancellation, tags or permissions")

# Only the normal finalizaPartida loop opts into the private end-return overload.
public_seven = re.search(r"public void echaDePartida\(Player player, Boolean comprueba, Boolean sacaInv, Boolean sacaSpectator,\s*Boolean compruebaSpectator, Boolean forzado, Boolean disconnect\)", match)
require(public_seven is not None, "legacy public seven-argument API must remain")
region = match[public_seven.start():match.index("public void echaDePartida(List<Player> players", public_seven.start())]
require("disconnect, false);" in region and "boolean endOfEventReturn" in region,
        "legacy callers must delegate with the trusted-return flag disabled")
require(match.count("echaDePartida(p, false, true, true, false, false, false, true);") == 1,
        "exactly the ordinary finalization spectator loop may enable trusted end return")
finalizer = method_body(match, "finalizaPartida")
require(finalizer is not None and "echaDePartida(p, false, true, true, false, false, false, true);" in finalizer,
        "trusted end-return opt-in must remain inside normal match finalization")
require("tournamentObj" in finalizer and "else" in finalizer,
        "tournament completion remains a separate path")

# KOTH retains the old configured team/random spawn selection and gates kit reset on success.
koth = method_body(match, "reiniciaDefault")
require(koth is not None and "match.getSpawns().get(getEquipo(p))" in koth
        and "match.getSpawns().get(getRandom().nextInt(match.getSpawns().size()))" in koth,
        "KOTH continues to select the existing team/random arena spawn")
require("getMatch().getMinigame() == MinigameType.KOTH" in koth
        and "TrustedEventTeleports.teleport(plugin, p, loc2)" in koth,
        "only KOTH respawn uses the trusted bridge")
require("playerSpawn" not in koth and "ponInventarioMatch(p);" in koth,
        "respawn must not switch destination or skip successful kit reset")
require(koth.index("TrustedEventTeleports.teleport(plugin, p, loc2)") < koth.index("ponInventarioMatch(p);"),
        "failed KOTH teleport returns before giving the event kit")

# Inventory restore leaves the saved snapshot untouched until trusted last-location teleport succeeds.
public_three = re.search(r"public static void sacaInventario\(RandomEvents plugin, Player player, Boolean join\)", utils)
require(public_three is not None, "legacy public inventory API must remain")
restore = method_body(utils, "sacaInventarioAfterEvent")
private_restore = re.search(r"private static void sacaInventario\(RandomEvents plugin, Player player, Boolean join, boolean endOfEventReturn\)", utils)
require(restore is not None and private_restore is not None, "event-only restore overload must exist")
start = private_restore.start()
body = method_body(utils[start:], "sacaInventario")
require(body is not None and "TrustedEventTeleports.teleport(plugin, player, lastLocation)" in body,
        "event last-location return must use the trusted bridge")
require(body.index("TrustedEventTeleports.teleport(plugin, player, lastLocation)") < body.index("UtilsRandomEvents.borraInventario(player, plugin)")
        < body.index("Files.move(bossFile, bossFileOld)"),
        "snapshot must be restored/consumed only after trusted teleport succeeds")
require("keeping the inventory snapshot for recovery" in body and "return;" in body,
        "failed event return must preserve its snapshot")
require("!endOfEventReturn && inventario.getLastLocation() != null" in body,
        "ordinary restore must retain its old last-location behavior")

# Isolated recipe changes only build output identity.
require("target/trusted-teleports-v1" in recipe and "-trusted-teleports-v1</finalName>" in recipe,
        "trusted-teleport build output must be isolated")
for old, new in zip(re.findall(r"<include>.*?</include>", base_recipe), re.findall(r"<include>.*?</include>", recipe)):
    require(old == new, "isolated POM recipe must retain existing resource includes")
require(recipe.replace("target/trusted-teleports-v1", "target/reload-diagnostic-v1")
        .replace("-trusted-teleports-v1</finalName>", "-reload-diagnostic-v1</finalName>") == base_recipe,
        "POM recipe may change only output directory and finalName")

print("trusted teleport source contract assertions passed")
