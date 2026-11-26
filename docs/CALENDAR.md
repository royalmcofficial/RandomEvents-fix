# Editable local game calendar

The calendar is an optional local scheduler for RandomEvents. The bundled `RandomEvents/calendar.yml` starts with `enabled: false`; while disabled, the existing relative/random/tournament timer retains its previous behavior. This feature does not use MySQL, Pterodactyl, proxy messaging, or a network-wide broadcast. RandomEvents MySQL remains disabled under the current security restriction.

## Configure a game

Edit `plugins/RandomEvents/calendar.yml` after installing the calendar build. Set `enabled: true` only after checking the exact match name loaded by this backend. Each game key has a boolean `enabled` and `match-name` string. The latter must exactly equal one loaded RandomEvents match name; `<color>` is translated using the plugin's existing name convention. Ambiguous, missing, blank, disabled, or schedule-disabled matches are skipped. Add a future game by adding a distinct key under `games`, setting its exact local match name, and including that key in the ordered `rotation` list. The example `boat-race`, `deathmatch`, and `spleef` entries are inert placeholders: their match names are blank and `enabled` is false.

`minimum-players: -1` follows RandomEvents' normal configured minimum. A nonnegative value overrides it for calendar starts. The existing minimum-player blacklist is subtracted before checking the count.

## Default time windows

The `timezone` is `Europe/Ljubljana`. Weekdays (Monday through Friday) include 14:00, 16:00, 18:00, 20:00, and 22:00. Saturday and Sunday include each hour from 10:00 through 23:00. The `next-day-times: ["00:00"]` on weekend days includes Sunday 00:00 from Saturday's window and Monday 00:00 from Sunday's window. It does not add Saturday 00:00 or Tuesday 00:00. Calendar times have minute precision.

Daylight-saving gaps have no matching local minute. During a repeated autumn minute, the cursor claims at most one occurrence. If a slot is missed because startup/readiness, slow disk, low player count, an event already running, a failed save, or a failed start, it is not caught up or retried. Each due rotation key is consumed once; an unknown or disabled game is skipped without substituting a random game.

## State, reload, and failures

The last claimed local minute and next rotation index are stored in `calendar-state-v1.properties` beside the plugin configuration. The first minute after enable or reload is treated as readiness time and skipped. Do not delete or edit this state file while the plugin is running; it is written through a same-directory temporary file and atomic replacement where supported. State I/O runs on one asynchronous Bukkit task at a time; event resolution and starts run on the primary thread. If reading the state fails, calendar mode remains fail-closed. If saving a slot fails, the slot is skipped and is not started.

Use the plugin's existing `/randomevent reload` subcommand (permission `randomevent.admin.reload`) after editing. Reload is refused while an event is active, and a reload is also refused while calendar state I/O is pending so that existing configuration is not partially changed. A full server restart is recommended when changing calendar configuration. Invalid YAML/configuration or a state-read failure disables automatic calendar starts without falling back to the legacy random timer; set a valid `enabled: false` to explicitly return to legacy timer behavior.

The existing legacy schedule editor and `%randomevents_next_event%` / `%randomevents_next_event_detailed%` placeholders continue to describe the legacy JSON schedule; they do not read `calendar.yml`. Configure this new calendar only through `calendar.yml`. Existing leaderboard and local-stat placeholders are unaffected.

This scheduler starts an event only on this backend. Cross-server choice synchronization or global announcements are not implemented. Before enabling on a live backend, staging should cover disabled legacy behavior, one valid slot, unknown/disabled game skip, restart without duplicate slot, active-event guard, minimum players, reload while state I/O is pending, and disk error handling. No live activation or staging run is performed by this source packet.
