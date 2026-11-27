package com.adri1711.randomevents.compat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

import com.adri1711.randomevents.RandomEvents;

/** Narrow runtime bridge for teleports that must pass CombatLog's normal rules. */
public final class TrustedEventTeleports {

    private TrustedEventTeleports() {
    }

    public static boolean teleport(RandomEvents plugin, Player player, Location target) {
        if (!Bukkit.isPrimaryThread() || plugin == null || !plugin.isEnabled()
                || player == null || !player.isOnline() || target == null
                || target.getWorld() == null || !isFinite(target.getX()) || !isFinite(target.getY())
                || !isFinite(target.getZ()) || !isFinite(target.getYaw()) || !isFinite(target.getPitch())) {
            return false;
        }

        try {
            Location destination = target.clone();
            player.setVelocity(new Vector(0, 0, 0));
            Plugin combatLog = plugin.getServer().getPluginManager().getPlugin("CombatLog");
            if (combatLog == null || !combatLog.isEnabled()) {
                return normalTeleport(plugin, player, destination);
            }

            Method method;
            try {
                method = combatLog.getClass().getMethod("teleportForRandomEvents", Plugin.class, Player.class,
                        Location.class);
            } catch (NoSuchMethodException missingApi) {
                plugin.getLogger().log(Level.WARNING,
                        "CombatLog is present but does not expose teleportForRandomEvents; using the normal teleport path",
                        missingApi);
                return normalTeleport(plugin, player, destination);
            } catch (SecurityException failure) {
                plugin.getLogger().log(Level.WARNING, "Could not inspect CombatLog's teleport integration", failure);
                return false;
            }

            try {
                Object result = method.invoke(combatLog, plugin, player, destination);
                return Boolean.TRUE.equals(result);
            } catch (InvocationTargetException failure) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                plugin.getLogger().log(Level.WARNING, "CombatLog rejected or failed the trusted event teleport", cause);
                return false;
            } catch (ReflectiveOperationException | RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING, "Could not perform the CombatLog trusted event teleport", failure);
                return false;
            }
        } catch (RuntimeException failure) {
            plugin.getLogger().log(Level.WARNING, "Could not prepare the trusted event teleport", failure);
            return false;
        }
    }

    private static boolean normalTeleport(RandomEvents plugin, Player player, Location destination) {
        try {
            return player.teleport(destination);
        } catch (RuntimeException failure) {
            plugin.getLogger().log(Level.WARNING, "Could not perform the normal event teleport", failure);
            return false;
        }
    }

    private static boolean isFinite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }
}
