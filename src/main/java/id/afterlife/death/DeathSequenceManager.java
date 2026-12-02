package id.afterlife.death;

import id.afterlife.AfterlifePlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class DeathSequenceManager implements Listener {

    private final AfterlifePlugin plugin;
    private final Set<UUID> dyingPlayers = new HashSet<>();
    private final Set<UUID> ascendingPlayers = new HashSet<>();
    private final Set<UUID> testModePlayers = new HashSet<>();
    private final Map<UUID, Integer> afterlifeRemainingSeconds = new HashMap<>();
    private final Map<UUID, Location> lastSafeLocations = new HashMap<>();
    private final Map<UUID, ItemStack[]> pendingInventories = new HashMap<>();
    private final Map<UUID, Location> pendingDeathLocations = new HashMap<>();

    private static final Component BLACK_OVERLAY = Component.text(
            "████████████████████████████████████████\n" +
            "████████████████████████████████████████\n" +
            "████████████████████████████████████████",
            NamedTextColor.BLACK
    );

    public DeathSequenceManager(AfterlifePlugin plugin) {
        this.plugin = plugin;
        startAfterlifeTimer();
    }

    public boolean isInDeathSequence(UUID uuid) {
        return dyingPlayers.contains(uuid) || ascendingPlayers.contains(uuid);
    }

    public int getRemainingAfterlifeSeconds(UUID uuid) {
        return afterlifeRemainingSeconds.getOrDefault(uuid, 0);
    }

    public void startTestDeathSequence(Player player) {
        testModePlayers.add(player.getUniqueId());
        beginDeathSequence(player, true);
    }

    public boolean forceRevive(Player target, String adminName) {
        UUID uuid = target.getUniqueId();
        boolean wasDying = dyingPlayers.remove(uuid);
        boolean wasAscending = ascendingPlayers.remove(uuid);
        boolean wasInAfterlife = afterlifeRemainingSeconds.containsKey(uuid);

        if (!wasDying && !wasAscending && !wasInAfterlife) {
            return false;
        }

        boolean isTest = testModePlayers.remove(uuid);
        if (wasDying) {
            ItemStack[] saved = pendingInventories.remove(uuid);
            pendingDeathLocations.remove(uuid);
            if (!isTest && saved != null) {
                target.getInventory().setContents(saved);
            }
        }

        if (wasInAfterlife) {
            respawnPlayerFromAfterlife(target);
        } else {
            target.clearTitle();
            target.getActivePotionEffects().forEach(effect -> target.removePotionEffect(effect.getType()));
            target.setGameMode(GameMode.SURVIVAL);
            double maxHealth = target.getAttribute(Attribute.MAX_HEALTH) != null
                    ? target.getAttribute(Attribute.MAX_HEALTH).getValue() : 20.0;
            target.setHealth(maxHealth);
            target.setFoodLevel(20);
            target.playSound(target.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
        }

        String msg = plugin.getConfig().getString("messages.revived-by-admin", "<green>Kamu dihidupkan kembali oleh {admin}!")
                .replace("{admin}", adminName);
        if (!msg.isEmpty()) {
            target.sendMessage(plugin.getMiniMessage().deserialize(msg));
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFatalDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;

        if (isInDeathSequence(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }

        String afterlifeWorldName = plugin.getConfig().getString("afterlife-world", "Gladiator");
        if (player.getWorld().getName().equalsIgnoreCase(afterlifeWorldName)) {
            if (player.getHealth() - event.getFinalDamage() <= 0) {
                event.setCancelled(true);
                player.setHealth(20.0);
                player.teleport(plugin.getAfterlifeSpawn(player.getWorld()));
            }
            return;
        }

        if (player.getHealth() - event.getFinalDamage() > 0) {
            return;
        }

        if (player.getInventory().getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING ||
            player.getInventory().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING) {
            return;
        }

        event.setCancelled(true);
        beginDeathSequence(player, false);
    }

    private void beginDeathSequence(Player player, boolean isTestMode) {
        UUID uuid = player.getUniqueId();
        dyingPlayers.add(uuid);

        if (!isTestMode) {
            plugin.getPlayerDataManager().incrementDeaths(uuid);
            ItemStack[] contents = player.getInventory().getContents().clone();
            Location safeDeathLoc = resolveSafeCorpseLocation(player);
            pendingInventories.put(uuid, contents);
            pendingDeathLocations.put(uuid, safeDeathLoc);
            player.getInventory().clear();
        }

        player.setHealth(20.0);
        player.setFoodLevel(20);
        player.setFireTicks(0);
        player.getActivePotionEffects().forEach(effect -> player.removePotionEffect(effect.getType()));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 200, 10, false, false, false));

        String hint = plugin.getConfig().getString("messages.give-up-hint", "");
        if (!hint.isEmpty()) {
            player.sendMessage(plugin.getMiniMessage().deserialize(hint));
        }

        int blinkSeconds = plugin.getConfig().getInt("blink-duration-seconds", 5);
        int maxBlinkTicks = blinkSeconds * 20;
        int giveUpTicksRequired = plugin.getConfig().getInt("give-up-hold-seconds", 3) * 20;

        new BukkitRunnable() {
            int ticks = 0;
            int sneakTicks = 0;
            int nextBlinkTick = 0;
            int blinkInterval = 24;

            @Override
            public void run() {
                if (!player.isOnline() || !dyingPlayers.contains(uuid)) {
                    cancel();
                    return;
                }

                if (player.isSneaking()) {
                    sneakTicks++;
                    int filled = Math.min(10, (sneakTicks * 10) / giveUpTicksRequired);
                    String bar = "■".repeat(filled) + "□".repeat(10 - filled);
                    String progMsg = plugin.getConfig().getString("messages.give-up-progress", "<red>Menyerah: {bar}")
                            .replace("{bar}", bar);
                    player.sendActionBar(plugin.getMiniMessage().deserialize(progMsg));

                    if (sneakTicks >= giveUpTicksRequired) {
                        cancel();
                        beginAscentToClouds(player, isTestMode);
                        return;
                    }
                } else {
                    sneakTicks = 0;
                }

                if (ticks >= nextBlinkTick) {
                    int stayTicks = Math.max(4, blinkInterval / 2);
                    Title blinkTitle = Title.title(
                            BLACK_OVERLAY,
                            BLACK_OVERLAY,
                            Title.Times.times(Duration.ofMillis(100), Duration.ofMillis(stayTicks * 50L), Duration.ofMillis(150))
                    );
                    player.showTitle(blinkTitle);
                    player.playSound(player.getLocation(), Sound.ENTITY_WARDEN_HEARTBEAT, 1.0f, 0.85f);

                    nextBlinkTick = ticks + blinkInterval;
                    blinkInterval = Math.max(6, blinkInterval - 4);
                }

                ticks++;
                if (ticks >= maxBlinkTicks) {
                    cancel();
                    beginAscentToClouds(player, isTestMode);
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void beginAscentToClouds(Player player, boolean isTestMode) {
        UUID uuid = player.getUniqueId();
        dyingPlayers.remove(uuid);
        ascendingPlayers.add(uuid);

        ItemStack[] items = pendingInventories.remove(uuid);
        Location deathLoc = pendingDeathLocations.remove(uuid);
        if (!isTestMode && items != null && deathLoc != null) {
            plugin.getCorpseManager().createCorpse(player, deathLoc, items);
        }

        int ascentSeconds = plugin.getConfig().getInt("ascent-duration-seconds", 3);
        int totalAscentTicks = ascentSeconds * 20;
        double speed = plugin.getConfig().getDouble("ascent-speed", 0.35);

        Title solidBlack = Title.title(
                BLACK_OVERLAY,
                BLACK_OVERLAY,
                Title.Times.times(Duration.ofMillis(100), Duration.ofSeconds(ascentSeconds + 2L), Duration.ofMillis(500))
        );
        player.showTitle(solidBlack);
        player.playSound(player.getLocation(), Sound.PARTICLE_SOUL_ESCAPE, 1.2f, 0.7f);

        Location startLoc = player.getLocation().clone();
        ArmorStand carrier = startLoc.getWorld().spawn(startLoc, ArmorStand.class, stand -> {
            stand.setInvisible(true);
            stand.setGravity(false);
            stand.setMarker(true);
            stand.setInvulnerable(true);
            stand.setPersistent(false);
        });
        carrier.addPassenger(player);

        new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                if (!player.isOnline() || !ascendingPlayers.contains(uuid)) {
                    carrier.removePassenger(player);
                    carrier.remove();
                    ascendingPlayers.remove(uuid);
                    cancel();
                    return;
                }

                Location current = carrier.getLocation();
                current.getWorld().spawnParticle(Particle.CLOUD, current.clone().add(0, 0.5, 0), 8, 0.4, 0.2, 0.4, 0.02);
                current.getWorld().spawnParticle(Particle.SOUL, current.clone().add(0, 0.3, 0), 3, 0.3, 0.2, 0.3, 0.02);

                carrier.teleport(current.add(0, speed, 0));

                ticks++;
                if (ticks >= totalAscentTicks) {
                    carrier.removePassenger(player);
                    carrier.remove();
                    ascendingPlayers.remove(uuid);
                    sendToAfterlifeWorld(player);
                    cancel();
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void sendToAfterlifeWorld(Player player) {
        String worldName = plugin.getConfig().getString("afterlife-world", "Gladiator");
        World afterlifeWorld = Bukkit.getWorld(worldName);
        if (afterlifeWorld == null) {
            plugin.getLogger().warning("World '" + worldName + "' tidak ditemukan! Pemain di-respawn ke world utama.");
            respawnPlayerFromAfterlife(player);
            return;
        }

        player.getActivePotionEffects().forEach(effect -> player.removePotionEffect(effect.getType()));
        player.setGameMode(GameMode.ADVENTURE);
        player.teleport(plugin.getAfterlifeSpawn(afterlifeWorld));
        player.playSound(player.getLocation(), Sound.AMBIENT_SOUL_SAND_VALLEY_MOOD, 1.0f, 1.0f);

        int waitSeconds = plugin.getConfig().getInt("afterlife-wait-seconds", 30);
        afterlifeRemainingSeconds.put(player.getUniqueId(), waitSeconds);

        String msg = plugin.getConfig().getString("messages.sent-to-afterlife", "")
                .replace("{time}", String.valueOf(waitSeconds));
        if (!msg.isEmpty()) {
            player.sendMessage(plugin.getMiniMessage().deserialize(msg));
        }
    }

    private void respawnPlayerFromAfterlife(Player player) {
        UUID uuid = player.getUniqueId();
        afterlifeRemainingSeconds.remove(uuid);
        testModePlayers.remove(uuid);
        player.clearTitle();

        Location respawnLoc = player.getRespawnLocation();
        if (respawnLoc == null) {
            String mainWorldName = plugin.getConfig().getString("respawn-world", "world");
            World mainWorld = Bukkit.getWorld(mainWorldName);
            respawnLoc = (mainWorld != null) ? mainWorld.getSpawnLocation() : Bukkit.getWorlds().get(0).getSpawnLocation();
        }

        player.setGameMode(GameMode.SURVIVAL);
        double maxHealth = player.getAttribute(Attribute.MAX_HEALTH) != null
                ? player.getAttribute(Attribute.MAX_HEALTH).getValue() : 20.0;
        player.setHealth(maxHealth);
        player.setFoodLevel(20);
        player.teleport(respawnLoc);
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);

        String msg = plugin.getConfig().getString("messages.respawned", "");
        if (!msg.isEmpty()) {
            player.sendMessage(plugin.getMiniMessage().deserialize(msg));
        }
    }

    private void startAfterlifeTimer() {
        new BukkitRunnable() {
            @Override
            public void run() {
                String worldName = plugin.getConfig().getString("afterlife-world", "Gladiator");
                int minY = plugin.getConfig().getInt("afterlife-min-y", 0);

                for (UUID uuid : new HashSet<>(afterlifeRemainingSeconds.keySet())) {
                    Player player = Bukkit.getPlayer(uuid);
                    if (player == null || !player.isOnline()) continue;

                    if (player.getWorld().getName().equalsIgnoreCase(worldName) && player.getLocation().getY() < minY) {
                        player.teleport(plugin.getAfterlifeSpawn(player.getWorld()));
                    }

                    int remaining = afterlifeRemainingSeconds.getOrDefault(uuid, 0) - 1;
                    if (remaining <= 0) {
                        respawnPlayerFromAfterlife(player);
                    } else {
                        afterlifeRemainingSeconds.put(uuid, remaining);
                        String bar = plugin.getConfig().getString("messages.afterlife-countdown", "<gray>Hidup kembali dalam: <yellow>{time}d")
                                .replace("{time}", String.valueOf(remaining));
                        player.sendActionBar(plugin.getMiniMessage().deserialize(bar));
                    }
                }
            }
        }.runTaskTimer(plugin, 20L, 20L);
    }

    private Location resolveSafeCorpseLocation(Player player) {
        Location loc = player.getLocation().clone();
        World world = loc.getWorld();

        if (world != null && (loc.getY() < world.getMinHeight() || loc.getBlock().getType() == Material.LAVA)) {
            Location lastSafe = lastSafeLocations.get(player.getUniqueId());
            if (lastSafe != null && lastSafe.getWorld() != null) {
                return lastSafe.clone();
            }
            loc.setY(Math.max(world.getMinHeight() + 1, world.getHighestBlockYAt(loc) + 1));
            return loc;
        }

        if (world != null) {
            Block below = loc.clone().subtract(0, 0.2, 0).getBlock();
            while (loc.getY() > world.getMinHeight() && !below.getType().isSolid()) {
                loc.subtract(0, 1, 0);
                below = loc.clone().subtract(0, 0.2, 0).getBlock();
            }
        }
        return loc;
    }

    @EventHandler
    public void onPlayerMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        if (dyingPlayers.contains(uuid)) {
            if (event.getFrom().getX() != event.getTo().getX() || event.getFrom().getZ() != event.getTo().getZ()) {
                Location fixed = event.getFrom().clone();
                fixed.setYaw(event.getTo().getYaw());
                fixed.setPitch(event.getTo().getPitch());
                event.setTo(fixed);
            }
            return;
        }

        String afterlifeWorldName = plugin.getConfig().getString("afterlife-world", "Gladiator");
        if (!player.getWorld().getName().equalsIgnoreCase(afterlifeWorldName)) {
            Block under = player.getLocation().clone().subtract(0, 0.5, 0).getBlock();
            if (under.getType().isSolid() && player.getLocation().getBlock().getType() != Material.LAVA) {
                lastSafeLocations.put(uuid, player.getLocation().clone());
            }
        }
    }

    @EventHandler
    public void onMobTarget(EntityTargetEvent event) {
        if (event.getTarget() instanceof Player player && isInDeathSequence(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onCommandDuringAfterlife(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (player.hasPermission("crpdeath.admin")) return;

        UUID uuid = player.getUniqueId();
        if (isInDeathSequence(uuid) || afterlifeRemainingSeconds.containsKey(uuid)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onCombatLogQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        boolean isTest = testModePlayers.remove(uuid);

        if (dyingPlayers.remove(uuid)) {
            ItemStack[] items = pendingInventories.remove(uuid);
            Location deathLoc = pendingDeathLocations.remove(uuid);
            if (!isTest && items != null && deathLoc != null) {
                plugin.getCorpseManager().createCorpse(player, deathLoc, items);
            }
            String worldName = plugin.getConfig().getString("afterlife-world", "Gladiator");
            World afterlifeWorld = Bukkit.getWorld(worldName);
            if (afterlifeWorld != null) {
                player.teleport(plugin.getAfterlifeSpawn(afterlifeWorld));
                afterlifeRemainingSeconds.put(uuid, plugin.getConfig().getInt("afterlife-wait-seconds", 30));
            }
        }
        ascendingPlayers.remove(uuid);
    }

    public void shutdown() {
        dyingPlayers.clear();
        ascendingPlayers.clear();
        testModePlayers.clear();
        afterlifeRemainingSeconds.clear();
    }
}
