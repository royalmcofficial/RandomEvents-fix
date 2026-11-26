package com.adri1711.randomevents.guard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;

import com.adri1711.randomevents.RandomEvents;
import com.adri1711.randomevents.api.events.ReventSpawnEvent;
import com.adri1711.randomevents.match.Match;
import com.adri1711.randomevents.match.MatchActive;
import com.adri1711.randomevents.match.Tournament;
import com.adri1711.randomevents.match.TournamentActive;

/**
 * Bukkit-facing boundary for every RandomEvents match/tournament start. All
 * mutation is restricted to the primary thread and one enable-generation
 * reservation.
 */
public final class EventStartService {
	private final RandomEvents plugin;
	private final StartReservationGuard guard = new StartReservationGuard();

	private StartReservationGuard.Lease sessionLease;
	private MatchActive matchOwner;
	private TournamentActive tournamentOwner;
	private TournamentActive matchParent;
	private ConstructionPermit constructionPermit;

	private static final class ConstructionPermit {
		private final Thread thread = Thread.currentThread();
		private final Match match;
		private final Tournament tournament;
		private final TournamentActive parent;

		private ConstructionPermit(Match match, Tournament tournament, TournamentActive parent) {
			this.match = match;
			this.tournament = tournament;
			this.parent = parent;
		}
	}

	public EventStartService(RandomEvents plugin) {
		this.plugin = plugin;
	}

	public StartReservationGuard.Attempt<MatchActive> tryStartMatch(final Match match, final boolean forced) {
		if (!Bukkit.isPrimaryThread()) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.INVALID_IDENTITY);
		}
		if (match != null && match.getEnabled() != null && !match.getEnabled()) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.INVALID_IDENTITY);
		}
		final StartReservationGuard.Identity identity = identityOf(match);
		if (identity == null) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.INVALID_IDENTITY);
		}
		if (!guard.isBusy() && (plugin.getMatchActive() != null || plugin.getTournamentActive() != null)) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.SINGLE_SESSION_LIMIT);
		}

		return guard.start(Collections.singletonList(identity), lease -> {
			if (plugin.getMatchActive() != null || plugin.getTournamentActive() != null) {
				throw new IllegalStateException("Unowned active event reference prevents a guarded start");
			}
			StartReservationGuard.Lease previousLease = sessionLease;
			Boolean previousForced = plugin.getForzado();
			sessionLease = lease;
			plugin.setForzado(Boolean.valueOf(forced));
			try {
				constructionPermit = new ConstructionPermit(match, null, null);
				MatchActive created = new MatchActive(match, plugin, Boolean.valueOf(forced));
				constructionPermit = null;
				matchOwner = created;
				matchParent = null;
				plugin.setMatchActive(created);
				fireSpawn(created, forced);
				return created;
			} catch (RuntimeException | Error failure) {
				constructionPermit = null;
				if (matchOwner != null && sessionLease == lease) {
					matchOwner = null;
					matchParent = null;
					if (plugin.getMatchActive() != null) {
						plugin.setMatchActive(null);
					}
				}
				sessionLease = previousLease;
				plugin.setForzado(previousForced);
				throw failure;
			}
		});
	}

	public StartReservationGuard.Attempt<TournamentActive> tryStartTournament(final Tournament tournament,
			final boolean forced) {
		if (!Bukkit.isPrimaryThread()) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.INVALID_IDENTITY);
		}
		if (tournament == null) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.INVALID_IDENTITY);
		}
		List<StartReservationGuard.Identity> pool = tournamentPoolIdentities();
		if (pool.isEmpty()) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.INVALID_IDENTITY);
		}
		if (!guard.isBusy() && (plugin.getMatchActive() != null || plugin.getTournamentActive() != null)) {
			return StartReservationGuard.Attempt.rejected(StartReservationGuard.Rejection.SINGLE_SESSION_LIMIT);
		}

		return guard.start(pool, lease -> {
			if (plugin.getMatchActive() != null || plugin.getTournamentActive() != null) {
				throw new IllegalStateException("Unowned active event reference prevents a guarded start");
			}
			StartReservationGuard.Lease previousLease = sessionLease;
			Boolean previousForced = plugin.getForzado();
			sessionLease = lease;
			plugin.setForzado(Boolean.valueOf(forced));
			try {
				constructionPermit = new ConstructionPermit(null, tournament, null);
				TournamentActive created = new TournamentActive(tournament, plugin, Boolean.valueOf(forced));
				constructionPermit = null;
				tournamentOwner = created;
				plugin.setTournamentActive(created);
				return created;
			} catch (RuntimeException | Error failure) {
				constructionPermit = null;
				if (tournamentOwner != null && sessionLease == lease) {
					tournamentOwner = null;
					if (plugin.getTournamentActive() != null) {
						plugin.setTournamentActive(null);
					}
				}
				sessionLease = previousLease;
				plugin.setForzado(previousForced);
				throw failure;
			}
		});
	}

	public MatchActive tryStartTournamentRound(TournamentActive parent, Match match, boolean forced,
			List<String> players, List<org.bukkit.entity.Player> winners,
			List<org.bukkit.entity.Player> spectators) {
		if (!Bukkit.isPrimaryThread() || !guard.isAccepting() || !ownsTournament(parent) || matchOwner != null || matchParent != null
				|| players == null || winners == null || spectators == null
				|| (match != null && match.getEnabled() != null && !match.getEnabled())) {
			return null;
		}
		StartReservationGuard.Identity identity = identityOf(match);
		if (identity == null || !guard.addIdentity(sessionLease, identity)) {
			return null;
		}
		MatchActive created = null;
		try {
			constructionPermit = new ConstructionPermit(match, null, parent);
			created = new MatchActive(match, plugin, Boolean.valueOf(forced), Boolean.TRUE, parent,
					new ArrayList<String>(players), new ArrayList<org.bukkit.entity.Player>(winners),
					new ArrayList<org.bukkit.entity.Player>(spectators));
			constructionPermit = null;
			matchOwner = created;
			matchParent = parent;
			parent.setPartida(created);
			plugin.setMatchActive(created);
			return created;
		} catch (RuntimeException | Error failure) {
			constructionPermit = null;
			if (matchOwner == created) {
				matchOwner = null;
				matchParent = null;
				if (plugin.getMatchActive() == created) {
					plugin.setMatchActive(null);
				}
			}
			if (created != null && parent.getPartida() == created) {
				parent.setPartida(null);
			}
			plugin.getLogger().severe("Could not construct a guarded tournament round: " + failure.getMessage());
			return null;
		}
	}

	/** Constructor gate consumed as the first operation in each MatchActive constructor. */
	public void requireMatchConstruction(Match match, TournamentActive parent) {
		ConstructionPermit permit = constructionPermit;
		if (!Bukkit.isPrimaryThread() || permit == null || permit.thread != Thread.currentThread()
				|| permit.match != match || permit.parent != parent || permit.tournament != null) {
			throw new IllegalStateException("Use getEventStartService().tryStartMatch/tryStartTournamentRound");
		}
		constructionPermit = null;
	}

	/** Constructor gate consumed as the first operation in TournamentActive. */
	public void requireTournamentConstruction(Tournament tournament) {
		ConstructionPermit permit = constructionPermit;
		if (!Bukkit.isPrimaryThread() || permit == null || permit.thread != Thread.currentThread()
				|| permit.tournament != tournament || permit.match != null || permit.parent != null) {
			throw new IllegalStateException("Use getEventStartService().tryStartTournament");
		}
		constructionPermit = null;
	}

	public boolean ownsMatch(MatchActive candidate) {
		return Bukkit.isPrimaryThread() && candidate != null && matchOwner == candidate
				&& sessionLease != null && guard.isCurrent(sessionLease);
	}

	public boolean ownsTournament(TournamentActive candidate) {
		return Bukkit.isPrimaryThread() && candidate != null && tournamentOwner == candidate
				&& sessionLease != null && guard.isCurrent(sessionLease);
	}

	public boolean completeMatch(MatchActive completed) {
		if (!Bukkit.isPrimaryThread() || !ownsMatch(completed)) {
			return false;
		}
		TournamentActive parent = matchParent;
		matchOwner = null;
		matchParent = null;
		if (parent != null && parent.getPartida() == completed) {
			parent.setPartida(null);
		}
		plugin.setMatchActive(null);
		if (parent == null) {
			StartReservationGuard.Lease lease = sessionLease;
			sessionLease = null;
			guard.release(lease);
		}
		return true;
	}

	public boolean completeTournament(TournamentActive completed) {
		if (!Bukkit.isPrimaryThread() || !ownsTournament(completed) || matchOwner != null) {
			return false;
		}
		tournamentOwner = null;
		completed.setPartida(null);
		plugin.setTournamentActive(null);
		StartReservationGuard.Lease lease = sessionLease;
		sessionLease = null;
		matchParent = null;
		return guard.release(lease);
	}

	public boolean isBusy() {
		return guard.isBusy();
	}

	public boolean isAccepting() {
		return guard.isAccepting();
	}

	public void assertIdleForReload() {
		if (!Bukkit.isPrimaryThread() || !guard.isAccepting() || guard.isBusy()
				|| plugin.getMatchActive() != null || plugin.getTournamentActive() != null) {
			throw new IllegalStateException("Cannot reload while an event is active or start service is closed");
		}
	}

	public void stopAccepting() {
		guard.stopAccepting();
	}

	/** Called only after Bukkit tasks have been cancelled during disable. */
	public void clearAfterTasksCancelled() {
		if (!Bukkit.isPrimaryThread()) {
			throw new IllegalStateException("Event state must be cleared on the primary thread");
		}
		matchOwner = null;
		matchParent = null;
		tournamentOwner = null;
		constructionPermit = null;
		plugin.setMatchActive(null);
		plugin.setTournamentActive(null);
		StartReservationGuard.Lease lease = sessionLease;
		sessionLease = null;
		guard.clearAfterShutdown();
		if (lease != null) {
			guard.release(lease);
		}
	}

	/** Used by RandomEvents' compatibility setters to reject foreign handles. */
	public boolean mayPublishMatch(MatchActive candidate) {
		return Bukkit.isPrimaryThread() && (candidate == null ? matchOwner == null
				: candidate == matchOwner && sessionLease != null && guard.isCurrent(sessionLease));
	}

	public boolean mayPublishTournament(TournamentActive candidate) {
		return Bukkit.isPrimaryThread() && (candidate == null ? tournamentOwner == null
				: candidate == tournamentOwner && sessionLease != null && guard.isCurrent(sessionLease));
	}

	private List<StartReservationGuard.Identity> tournamentPoolIdentities() {
		List<StartReservationGuard.Identity> identities = new ArrayList<StartReservationGuard.Identity>();
		List<Match> matches = plugin.getMatchesAvailable();
		if (matches == null) {
			return identities;
		}
		for (Match match : matches) {
			if (match != null && (match.getEnabled() == null || match.getEnabled())) {
				StartReservationGuard.Identity identity = identityOf(match);
				if (identity != null) {
					identities.add(identity);
				}
			}
		}
		return identities;
	}

	private static StartReservationGuard.Identity identityOf(Match match) {
		if (match == null || match.getMinigame() == null || match.getMinigame().getCodigo() == null
				|| match.getName() == null) {
			return null;
		}
		String type = match.getMinigame().getCodigo().trim().toUpperCase(Locale.ROOT);
		String normalizedName = ChatColor.stripColor(match.getName().replace("<color>", String.valueOf(ChatColor.COLOR_CHAR)));
		if (type.isEmpty() || normalizedName == null) {
			return null;
		}
		normalizedName = normalizedName.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
		if (normalizedName.isEmpty()) {
			return null;
		}
		Set<String> arenaKeys = new LinkedHashSet<String>();
		arenaKeys.add("name:" + normalizedName);
		Location first = match.getLocation1();
		Location second = match.getLocation2();
		if (first != null && second != null) {
			World firstWorld = first.getWorld();
			World secondWorld = second.getWorld();
			if (firstWorld == null || secondWorld == null) {
				return null;
			}
			UUID worldId = firstWorld.getUID();
			if (worldId == null || !worldId.equals(secondWorld.getUID())) {
				return null;
			}
			int minX = Math.min(first.getBlockX(), second.getBlockX());
			int minY = Math.min(first.getBlockY(), second.getBlockY());
			int minZ = Math.min(first.getBlockZ(), second.getBlockZ());
			int maxX = Math.max(first.getBlockX(), second.getBlockX());
			int maxY = Math.max(first.getBlockY(), second.getBlockY());
			int maxZ = Math.max(first.getBlockZ(), second.getBlockZ());
			arenaKeys.add("region:" + worldId + ":" + minX + "," + minY + "," + minZ + ":" + maxX + ","
					+ maxY + "," + maxZ);
		}
		return new StartReservationGuard.Identity(type, arenaKeys);
	}

	private void fireSpawn(MatchActive active, boolean forced) {
		try {
			Bukkit.getPluginManager().callEvent(new ReventSpawnEvent(active, forced));
		} catch (Exception e) {
			plugin.getLoggerP().info("[RandomEvents] WARN :: Couldnt fire the ReventSpawnEvent.");
		}
	}
}
