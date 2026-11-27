# RandomEvents trusted teleport integration

This source change pairs RandomEvents with the scoped teleport API supplied by the matching RoyalMC CombatLog build. CombatLog is discovered at runtime by plugin name and invoked through shared Bukkit interfaces, so RandomEvents has no compile-time dependency. If CombatLog is absent or its API is not present, RandomEvents uses its normal teleport path; an invocation failure is logged and treated as failure without a direct retry.

## Covered paths

- KOTH respawn continues to choose the configured team or random entry from the existing `spawns` list. The kit is reset only after the trusted teleport succeeds.
- Normal match finalization opts into trusted return for its existing spectator-return loop. With `useLastLocation: false`, the player is returned to the configured RandomEvents spawn. With `useLastLocation: true`, the saved inventory snapshot's last location is used before the snapshot is consumed.
- Ordinary leave, join, tournament, administrator teleport and unrelated plugin teleport paths do not receive the trusted-return flag. No permission, tag, world-wide or cancellation exception is added.

If a trusted saved-location return fails, the method logs a warning and leaves the saved inventory snapshot file available for recovery. Other finalization behavior and existing inventory-management prerequisites remain as before. Tournament completion does not use this integration.

## Build and staging

The assigned isolated Maven recipe is `RandomEvents/pom-trusted-teleports-v1.xml`; it writes its output under `RandomEvents/target/trusted-teleports-v1` with a `trusted-teleports-v1` artifact suffix. This packet is source-only; no build, test or live server verification has been performed.

For a later staging check, install the corresponding RandomEvents and CombatLog artifacts together, then verify KOTH respawn and normal match return with tagged players, both `useLastLocation` settings, a rejected teleport, and an unchanged ordinary CombatLog teleport block. Keep a backup of both plugin JARs. Roll back both artifacts together if the integration fails; no configuration change is required.
