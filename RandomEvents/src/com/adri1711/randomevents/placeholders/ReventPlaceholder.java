package com.adri1711.randomevents.placeholders;

import java.util.Date;
import java.util.Map;
import java.util.Map.Entry;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import com.adri1711.randomevents.RandomEvents;
import com.adri1711.randomevents.match.enums.MinigameType;
import com.adri1711.randomevents.match.schedule.Schedule;
import com.adri1711.randomevents.util.UtilsRandomEvents;
import com.adri1711.randomevents.util.UtilsSQL;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;

public class ReventPlaceholder extends PlaceholderExpansion {

	private RandomEvents plugin;

	/*
	 * The identifier, shouldn't contain any _ or %
	 */
	public String getIdentifier() {
		return "randomevents";
	}

	public String getPlugin() {
		return null;
	}

	/*
	 * The author of the Placeholder This cannot be null
	 */
	public String getAuthor() {
		return "adri1711";
	}

	/*
	 * Same with #getAuthor() but for versioon This cannot be null
	 */

	public String getVersion() {
		return "1.6.7";
	}

	@Override
	public boolean persist() {
		return true;
	}

	public ReventPlaceholder(RandomEvents plugin) {
		this.plugin = plugin;
	}

	@Override
	public String onRequest(OfflinePlayer player, String identifier) {
		if (identifier == null) return null;
		if (!plugin.getReventConfig().isMysqlEnabled() && isStatsIdentifier(identifier)) {
			return localStat(player, identifier);
		}
		Player online = player == null ? null : player.getPlayer();
		if (isStatsIdentifier(identifier) && online == null) return "";
		return onPlaceholderRequest(online, identifier);
	}

	public String onPlaceholderRequest(Player p, String identifier) {
		if (identifier == null) return null;
		if (!plugin.getReventConfig().isMysqlEnabled() && isStatsIdentifier(identifier)) {
			return localStat(p, identifier);
		}
		String res = null;
		if (plugin.getReventConfig().isMysqlEnabled()) {

			if (identifier.equals("total_tries")) {
				Integer callback = UtilsSQL.getAllStatsSync(p, PlaceholderType.TRIES, plugin);
				if (callback != null) {
					res = callback.toString();
				}
			} else if (identifier.equals("total_wins")) {
				Integer callback = UtilsSQL.getAllStatsSync(p, PlaceholderType.WINS, plugin);
				if (callback != null) {
					res = callback.toString();
				}
			} else if (identifier.contains("tries_game_")) {
				String minigame = identifier.replace("tries_game_", "");
				MinigameType tipo = MinigameType.getByCodigo(minigame);
				if (tipo != null) {
					Integer callback = UtilsSQL.getGameStatsSync(p, PlaceholderType.TRIES, tipo, plugin);
					if (callback != null) {
						res = callback.toString();
					}
				}
			} else if (identifier.contains("wins_game_")) {
				String minigame = identifier.replace("wins_game_", "");
				MinigameType tipo = MinigameType.getByCodigo(minigame);
				if (tipo != null) {
					Integer callback = UtilsSQL.getGameStatsSync(p, PlaceholderType.WINS, tipo, plugin);
					if (callback != null) {
						res = callback.toString();
					}
				}
			}
		}

		if (identifier.equals("next_event")) {

			if (plugin.getSchedules() != null && !plugin.getSchedules().isEmpty()) {
				Map<Schedule, Date> sMap = UtilsRandomEvents.nextEvent(plugin.getSchedules(), p, plugin);
				Schedule s = null;
				Date d = null;
				for (Entry<Schedule, Date> entrada : sMap.entrySet()) {
					s = entrada.getKey();
					d = entrada.getValue();
				}
				if (s != null) {
					res = "" + (UtilsRandomEvents.calculateTime((d.getTime() - new Date().getTime()) / 1000,plugin));

				}
			} else {

				res = plugin.getLanguage().getNoScheduledEvents();

			}

		} else if (identifier.equals("next_event_detailed")) {

			if (plugin.getSchedules() != null && !plugin.getSchedules().isEmpty()) {
				Map<Schedule, Date> sMap = UtilsRandomEvents.nextEvent(plugin.getSchedules(), p, plugin);
				Schedule s = null;
				Date d = null;
				for (Entry<Schedule, Date> entrada : sMap.entrySet()) {
					s = entrada.getKey();
					d = entrada.getValue();
				}
				if (s != null) {
					res = (s.getMatchName() != null ? (s.getMatchName() + ":") : "Random:")
							+ (UtilsRandomEvents.calculateTime((d.getTime() - new Date().getTime()) / 1000,plugin));

				}
			} else {

				res = plugin.getLanguage().getNoScheduledEvents();

			}

		} else if (identifier.equals("player_in_event")) {

			if (plugin.getMatchActive() != null
					&& plugin.getMatchActive().getPlayerHandler().getPlayersSpectators().contains(p)) {
				res = "Yes";
			} else {
				res = "No";
			}

		} else if (identifier.equals("player_in_event_as_player")) {

			if (plugin.getMatchActive() != null
					&& plugin.getMatchActive().getPlayerHandler().getPlayersObj().contains(p)) {
				res = "Yes";
			} else {
				res = "No";
			}

		} else if (identifier.equals("player_event_name")) {

			if (plugin.getMatchActive() != null
					&& plugin.getMatchActive().getPlayerHandler().getPlayersObj().contains(p)) {
				res = plugin.getMatchActive().getMatch().getName();
			} else {
				res = "NULL";
			}

		} else if (identifier.equals("player_event_type")) {

			if (plugin.getMatchActive() != null
					&& plugin.getMatchActive().getPlayerHandler().getPlayersObj().contains(p)) {
				res = plugin.getMatchActive().getMatch().getMinigame().getMessage(plugin);
			} else {
				res = "NULL";
			}

		}

		return res;
	}

	private String localStat(OfflinePlayer player, String identifier) {
		com.adri1711.randomevents.stats.RoyalLocalStats local = plugin.getRoyalLocalStats();
		if (player == null || local == null) return "";
		boolean wins;
		String code = null;
		if (identifier.equalsIgnoreCase("total_wins")) {
			wins = true;
		} else if (identifier.equalsIgnoreCase("total_tries")) {
			wins = false;
		} else if (identifier.regionMatches(true, 0, "wins_game_", 0, 10)) {
			wins = true;
			code = identifier.substring(10);
		} else if (identifier.regionMatches(true, 0, "tries_game_", 0, 11)) {
			wins = false;
			code = identifier.substring(11);
		} else {
			return "";
		}
		if (code != null && (code.isEmpty() || MinigameType.getByCodigo(code) == null)) return "";
		return Long.toString(local.stat(player.getUniqueId(), code, wins));
	}

	private static boolean isStatsIdentifier(String identifier) {
		return identifier.equalsIgnoreCase("total_wins") || identifier.equalsIgnoreCase("total_tries")
				|| identifier.regionMatches(true, 0, "wins_game_", 0, 10)
				|| identifier.regionMatches(true, 0, "tries_game_", 0, 11);
	}

}
