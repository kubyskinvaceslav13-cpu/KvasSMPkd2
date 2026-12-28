package ru.kvassmp.kd;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class KvasSMPkdPlugin extends JavaPlugin implements Listener {

    private final Map<UUID, Long> combatEndMillis = new ConcurrentHashMap<>();
    private final Map<UUID, BossBar> combatBars = new ConcurrentHashMap<>();
    private double phase = 0.0;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Bukkit.getPluginManager().registerEvents(this, this);

        // Обновление BossBar каждые 2 тика (плавное убывание полоски + перелив текста и таймера)
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            double speed = getConfig().getDouble("settings.gradient-speed", 0.06);
            phase = (phase + speed) % 1.0;

            long now = System.currentTimeMillis();
            long durationMs = Math.max(1L, getConfig().getLong("settings.combat-seconds", 30L)) * 1000L;

            for (UUID uuid : new ArrayList<>(combatEndMillis.keySet())) {
                Player player = Bukkit.getPlayer(uuid);
                if (player == null || !player.isOnline()) {
                    removeCombat(uuid);
                    continue;
                }

                long leftMs = combatEndMillis.get(uuid) - now;
                if (leftMs <= 0) {
                    removeCombat(uuid);
                    player.sendMessage(Component.text("Вы вышли из PvP-режима.", NamedTextColor.GREEN));
                    continue;
                }

                float progress = Math.max(0.0f, Math.min(1.0f, (float) leftMs / (float) durationMs));
                int secondsLeft = (int) Math.ceil(leftMs / 1000.0);

                BossBar bar = combatBars.computeIfAbsent(uuid, id -> {
                    BossBar created = BossBar.bossBar(
                            Component.empty(),
                            1.0f,
                            parseBarColor(),
                            parseBarOverlay()
                    );
                    player.showBossBar(created);
                    return created;
                });

                List<String> colors = getConfig().getStringList("settings.colors");
                Component title = GradientUtil.animatedGradient("РЕЖИМ ПВП", colors, phase)
                        .append(Component.text(" • ", NamedTextColor.DARK_GRAY))
                        .append(GradientUtil.animatedGradient(secondsLeft + "с", colors, (phase + 0.35) % 1.0));

                bar.name(title);
                bar.progress(progress);
            }
        }, 2L, 2L);
    }

    @Override
    public void onDisable() {
        for (UUID uuid : new ArrayList<>(combatBars.keySet())) {
            removeCombat(uuid);
        }
    }

    private void tagCombat(Player player) {
        long seconds = Math.max(1L, getConfig().getLong("settings.combat-seconds", 30L));
        combatEndMillis.put(player.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
    }

    public boolean isInCombat(UUID uuid) {
        Long end = combatEndMillis.get(uuid);
        return end != null && end > System.currentTimeMillis();
    }

    private void removeCombat(UUID uuid) {
        combatEndMillis.remove(uuid);
        BossBar bar = combatBars.remove(uuid);
        Player player = Bukkit.getPlayer(uuid);
        if (bar != null && player != null) {
            player.hideBossBar(bar);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;

        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) {
            attacker = p;
        }

        if (attacker == null || attacker.equals(victim)) return;

        tagCombat(attacker);
        tagCombat(victim);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!isInCombat(player.getUniqueId())) return;
        if (player.hasPermission("kvassmp.kd.bypass")) return;

        String raw = event.getMessage().trim();
        if (!raw.startsWith("/")) return;

        String cmd = raw.substring(1).split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (cmd.contains(":")) {
            cmd = cmd.substring(cmd.indexOf(':') + 1);
        }

        List<String> allowed = getConfig().getStringList("settings.allowed-commands");
        for (String a : allowed) {
            if (a.equalsIgnoreCase(cmd)) return;
        }

        event.setCancelled(true);
        long left = Math.max(1L, (combatEndMillis.get(player.getUniqueId()) - System.currentTimeMillis() + 999L) / 1000L);
        player.sendMessage(Component.text("Команды запрещены в PvP-режиме! Осталось: " + left + "с", NamedTextColor.RED));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        boolean inCombat = isInCombat(uuid);
        removeCombat(uuid);

        if (!inCombat) return;

        if (getConfig().getBoolean("settings.kill-on-logout", true)) {
            player.setHealth(0.0);
        }
        if (getConfig().getBoolean("settings.broadcast-logout", true)) {
            Bukkit.broadcast(Component.text(player.getName() + " вышел во время PvP-режима!", NamedTextColor.DARK_RED));
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        removeCombat(event.getEntity().getUniqueId());
    }

    private BossBar.Color parseBarColor() {
        String raw = getConfig().getString("settings.bar-color", "RED").toUpperCase(Locale.ROOT);
        try {
            return BossBar.Color.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return BossBar.Color.RED;
        }
    }

    private BossBar.Overlay parseBarOverlay() {
        String raw = getConfig().getString("settings.bar-style", "SOLID").toUpperCase(Locale.ROOT);
        try {
            return BossBar.Overlay.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return BossBar.Overlay.SOLID;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("pvp")) return false;

        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            sender.sendMessage(Component.text("Конфиг KvasSMPkd перезагружен.", NamedTextColor.GREEN));
            return true;
        }

        if (sender instanceof Player p) {
            if (isInCombat(p.getUniqueId())) {
                long left = Math.max(1L, (combatEndMillis.get(p.getUniqueId()) - System.currentTimeMillis() + 999L) / 1000L);
                p.sendMessage(Component.text("Ты в PvP-режиме, осталось " + left + "с.", NamedTextColor.RED));
            } else {
                p.sendMessage(Component.text("Ты вне PvP-режима.", NamedTextColor.GREEN));
            }
        }
        return true;
    }
}
