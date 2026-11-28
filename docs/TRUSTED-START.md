# RandomEvents trusted start teleport integration

This local source delta routes RandomEvents' participant start transfers through the existing `TrustedEventTeleports` bridge and the already published CombatLog API. It reuses the paired CombatLog v1 artifact with SHA256 `31BF87324DB5B88CA9561B091812F1F3E0F34706B4502F5F622D7ADCF29C9107`; no CombatLog source or behavior changes are part of this delta.

## Scope

The guarded helper checks primary-thread execution, current match ownership, active match state, online status and live match participation before calling the bridge. The existing destination selection and checkpoint writes remain in place for WDROP, team-spawn and default-spawn starts. The immediate Beast holding-point transfer uses the same helper for the selected beast in `ESCAPE_FROM_BEAST` and the seekers in `HIDE_AND_SEEK`; its `getBeastSpawn()` destination is unchanged. The delayed Beast release still uses the existing selector. Existing BOMB_TAG starts therefore pass through the shared selector.

Other spectator/lobby transfers, ordinary respawns, administrator transfers and tournament paths are excluded; the Beast initial holding-point transfer described above is included. KOTH respawn and normal match-end return remain as scoped by the v1 source. Other plugin cancellation continues to be respected; this change does not clear tags, grant permissions, or add a broad teleport exemption.

## Local staging and rollback

The isolated recipe is `RandomEvents/pom-trusted-start-v2.xml`, with output under `RandomEvents/target/trusted-start-v2` and a `trusted-start-v2` filename suffix. The source-only packet has not been built or tested yet.

For later staging, keep a backup and replace the RandomEvents JAR only, while retaining the matching CombatLog v1 JAR. Verify tagged participant starts using team, random/default, WDROP, Beast and BOMB_TAG paths; also confirm stale, offline and nonparticipant requests are rejected and unrelated spectator/admin teleports remain blocked. Restore the backed-up RandomEvents JAR if the check fails. Configurations and runtime data are unchanged. No production rollout or GitHub push is included.

The previously published RandomEvents v1 artifact remains available as rollback reference with SHA256 `D8650010412A0D4FCA02D51A202F64067CA86500395F48F407B766C1A726FDB2`.
