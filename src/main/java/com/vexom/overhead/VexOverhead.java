package com.vexom.overhead;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.text.DecimalFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class VexOverhead extends JavaPlugin implements Listener, TabExecutor {

    private static final String TAG = "vexoverhead";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final Map<UUID, TextDisplay> displays = new HashMap<>();
    private Economy economy;
    private BukkitTask task;
    private NamespacedKey hiddenKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        hiddenKey = new NamespacedKey(this, "hidden");
        getServer().getPluginManager().registerEvents(this, this);
        var cmd = getCommand("overhead");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        sweepStrays();
        startTask();
    }

    @Override
    public void onDisable() {
        if (task != null) task.cancel();
        displays.values().forEach(TextDisplay::remove);
        displays.clear();
        sweepStrays();
    }

    private void startTask() {
        if (task != null) task.cancel();
        long interval = Math.max(5, getConfig().getLong("update-interval-ticks", 20));
        task = getServer().getScheduler().runTaskTimer(this, this::tick, 20L, interval);
    }

    /** Remove any leftover displays from a crash or reload. */
    private void sweepStrays() {
        for (World w : Bukkit.getWorlds()) {
            for (TextDisplay d : w.getEntitiesByClass(TextDisplay.class)) {
                if (d.getScoreboardTags().contains(TAG)) d.remove();
            }
        }
    }

    private void resolveEconomy() {
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp != null) {
            economy = rsp.getProvider();
            getLogger().info("Hooked into economy: " + economy.getName());
        }
    }

    private void tick() {
        if (economy == null) resolveEconomy();

        for (Player p : Bukkit.getOnlinePlayers()) update(p);

        displays.entrySet().removeIf(e -> {
            if (Bukkit.getPlayer(e.getKey()) == null) {
                e.getValue().remove();
                return true;
            }
            return false;
        });
    }

    private boolean shouldShow(Player p) {
        if (economy == null) return false;
        if (!p.isOnline() || p.isDead()) return false;
        if (p.getGameMode() == GameMode.SPECTATOR) return false;
        if (p.isInvisible()) return false;
        if (isVanished(p)) return false;
        if (getConfig().getBoolean("hide-when-sneaking", true) && p.isSneaking()) return false;
        return !p.getPersistentDataContainer().has(hiddenKey, PersistentDataType.BYTE);
    }

    private boolean isVanished(Player p) {
        return p.getMetadata("vanished").stream().anyMatch(m -> m.asBoolean());
    }

    private void update(Player p) {
        if (!shouldShow(p)) {
            removeDisplay(p.getUniqueId());
            return;
        }

        TextDisplay d = displays.get(p.getUniqueId());
        if (d == null || !d.isValid()) {
            d = spawnDisplay(p);
            displays.put(p.getUniqueId(), d);
        } else if (!p.getPassengers().contains(d)) {
            // teleporting / respawning knocks passengers off, so put it back
            d.teleport(p.getLocation());
            p.addPassenger(d);
        }

        double bal = economy.getBalance(p);
        String format = getConfig().getString("format", "&a&l$&f%money%")
                .replace("%money%", formatMoney(bal))
                .replace("%player%", p.getName());
        d.text(LEGACY.deserialize(format));
    }

    private TextDisplay spawnDisplay(Player p) {
        Location loc = p.getLocation();
        float height = (float) getConfig().getDouble("height", 0.45);
        float range = (float) getConfig().getDouble("view-range", 0.6);
        int alpha = Math.max(0, Math.min(255, getConfig().getInt("background-alpha", 90)));

        TextDisplay d = loc.getWorld().spawn(loc, TextDisplay.class, e -> {
            e.setPersistent(false);
            e.addScoreboardTag(TAG);
            e.setBillboard(Display.Billboard.CENTER);
            e.setDefaultBackground(false);
            e.setBackgroundColor(Color.fromARGB(alpha, 0, 0, 0));
            e.setShadowed(true);
            e.setViewRange(range);
            e.setTransformation(new Transformation(
                    new Vector3f(0f, height, 0f),
                    new Quaternionf(),
                    new Vector3f(1f, 1f, 1f),
                    new Quaternionf()));
        });
        p.addPassenger(d);
        if (getConfig().getBoolean("hide-from-self", true)) p.hideEntity(this, d);
        return d;
    }

    private void removeDisplay(UUID id) {
        TextDisplay d = displays.remove(id);
        if (d != null) d.remove();
    }

    private String formatMoney(double v) {
        if (!getConfig().getBoolean("compact-numbers", true) || Math.abs(v) < 1000) {
            return new DecimalFormat("#,##0.##").format(v);
        }
        String[] suffix = {"", "K", "M", "B", "T", "Q"};
        int i = 0;
        while (Math.abs(v) >= 1000 && i < suffix.length - 1) {
            v /= 1000;
            i++;
        }
        return new DecimalFormat("#.##").format(v) + suffix[i];
    }

    // ---- events ----

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        removeDisplay(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        removeDisplay(e.getEntity().getUniqueId());
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        getServer().getScheduler().runTaskLater(this, () -> {
            if (p.isOnline()) update(p);
        }, 2L);
    }

    // ---- command ----

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase() : "toggle";

        if (sub.equals("reload")) {
            if (!sender.hasPermission("vexoverhead.reload")) {
                sender.sendMessage(Component.text("No permission."));
                return true;
            }
            reloadConfig();
            displays.values().forEach(TextDisplay::remove);
            displays.clear();
            startTask();
            sender.sendMessage(msg("reloaded"));
            return true;
        }

        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("Players only."));
            return true;
        }
        if (!p.hasPermission("vexoverhead.use")) {
            p.sendMessage(Component.text("No permission."));
            return true;
        }
        if (economy == null) resolveEconomy();
        if (economy == null) {
            p.sendMessage(msg("no-economy"));
            return true;
        }

        var pdc = p.getPersistentDataContainer();
        if (pdc.has(hiddenKey, PersistentDataType.BYTE)) {
            pdc.remove(hiddenKey);
            p.sendMessage(msg("on"));
        } else {
            pdc.set(hiddenKey, PersistentDataType.BYTE, (byte) 1);
            p.sendMessage(msg("off"));
        }
        update(p);
        return true;
    }

    private Component msg(String key) {
        return LEGACY.deserialize(getConfig().getString("messages." + key, key));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("toggle", "reload");
        return List.of();
    }
}
