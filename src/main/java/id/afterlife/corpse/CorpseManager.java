package id.afterlife.corpse;

import com.destroystokyo.paper.profile.ProfileProperty;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import id.afterlife.AfterlifePlugin;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class CorpseManager implements Listener {

    private final AfterlifePlugin plugin;
    private final Map<UUID, CorpseData> corpses = new HashMap<>();
    private final Map<UUID, UUID> interactionToCorpse = new HashMap<>();

    public CorpseManager(AfterlifePlugin plugin) {
        this.plugin = plugin;
        startTicker();
    }

    public void createTestCorpse(Player player) {
        ItemStack[] sampleItems = new ItemStack[]{
                new ItemStack(Material.GOLDEN_APPLE, 3),
                new ItemStack(Material.COOKED_BEEF, 16)
        };
        createCorpse(player, player.getLocation(), sampleItems);
    }

    public void createCorpse(Player player, Location safeLocation, ItemStack[] allItems) {
        World world = safeLocation.getWorld();
        if (world == null) return;

        List<ItemStack> validItems = new ArrayList<>();
        for (ItemStack item : allItems) {
            if (item != null && item.getType() != Material.AIR) {
                validItems.add(item.clone());
            }
        }

        UUID corpseId = UUID.randomUUID();
        int npcEntityId = SpigotReflectionUtil.generateEntityId();

        List<TextureProperty> textures = new ArrayList<>();
        for (ProfileProperty prop : player.getPlayerProfile().getProperties()) {
            if (prop.getName().equals("textures")) {
                textures.add(new TextureProperty(prop.getName(), prop.getValue(), prop.getSignature()));
            }
        }

        Inventory gui = Bukkit.createInventory(null, 54, Component.text("Mayat: " + player.getName()));
        for (ItemStack item : validItems) {
            gui.addItem(item);
        }

        long lockMillis = plugin.getConfig().getLong("corpse-lock-seconds", 180) * 1000L;
        long despawnMillis = plugin.getConfig().getLong("corpse-despawn-seconds", 900) * 1000L;
        long now = System.currentTimeMillis();

        Location groundLoc = safeLocation.clone();
        groundLoc.setPitch(0f);

        CorpseData corpse = new CorpseData(
                corpseId,
                npcEntityId,
                player.getUniqueId(),
                player.getName(),
                textures,
                groundLoc,
                gui,
                now + lockMillis,
                now + despawnMillis
        );

        Interaction interaction = world.spawn(groundLoc, Interaction.class, entity -> {
            entity.setInteractionWidth(1.6f);
            entity.setInteractionHeight(0.6f);
            entity.setResponsive(true);
            entity.setPersistent(false);
        });
        corpse.setInteractionEntityUuid(interaction.getUniqueId());
        interactionToCorpse.put(interaction.getUniqueId(), corpseId);

        Location holoLoc = groundLoc.clone().add(0, 0.75, 0);
        TextDisplay hologram = world.spawn(holoLoc, TextDisplay.class, display -> {
            display.setBillboard(Display.Billboard.CENTER);
            display.setSeeThrough(false);
            display.setPersistent(false);
            display.text(buildHologramText(corpse));
        });
        corpse.setHologramEntityUuid(hologram.getUniqueId());

        corpses.put(corpseId, corpse);
        plugin.getPlayerDataManager().setLastCorpseLocation(player.getUniqueId(), groundLoc);

        for (Player viewer : world.getPlayers()) {
            sendCorpsePackets(viewer, corpse);
        }

        String msg = plugin.getConfig().getString("messages.corpse-spawned", "")
                .replace("{x}", String.valueOf(groundLoc.getBlockX()))
                .replace("{y}", String.valueOf(groundLoc.getBlockY()))
                .replace("{z}", String.valueOf(groundLoc.getBlockZ()))
                .replace("{lock}", String.valueOf(plugin.getConfig().getLong("corpse-lock-seconds", 180)));
        if (!msg.isEmpty()) {
            player.sendMessage(plugin.getMiniMessage().deserialize(msg));
        }
    }

    public List<CorpseData> getCorpsesByOwner(UUID ownerUuid) {
        List<CorpseData> result = new ArrayList<>();
        for (CorpseData corpse : corpses.values()) {
            if (corpse.getOwnerUuid().equals(ownerUuid)) {
                result.add(corpse);
            }
        }
        return result;
    }

    public int unlockCorpsesByOwner(UUID ownerUuid) {
        int count = 0;
        for (CorpseData corpse : corpses.values()) {
            if (corpse.getOwnerUuid().equals(ownerUuid) && corpse.isLocked()) {
                corpse.unlockNow();
                if (corpse.getHologramEntityUuid() != null) {
                    Entity holo = Bukkit.getEntity(corpse.getHologramEntityUuid());
                    if (holo instanceof TextDisplay display) {
                        display.text(buildHologramText(corpse));
                    }
                }
                count++;
            }
        }
        return count;
    }

    public int clearCorpsesByOwner(UUID ownerUuid) {
        List<CorpseData> owned = getCorpsesByOwner(ownerUuid);
        for (CorpseData corpse : owned) {
            removeCorpse(corpse);
        }
        return owned.size();
    }

    public int clearAllCorpses() {
        int count = corpses.size();
        cleanupAll();
        return count;
    }

    private Component buildHologramText(CorpseData corpse) {
        if (corpse.isLocked()) {
            return plugin.getMiniMessage().deserialize(
                    "<red>☠ Mayat " + corpse.getOwnerName() + "\n" +
                    "<yellow>🔒 Terkunci: <white>" + corpse.getRemainingLockSeconds() + "d"
            );
        } else {
            return plugin.getMiniMessage().deserialize(
                    "<gray>☠ Mayat " + corpse.getOwnerName() + "\n" +
                    "<green>🔓 Terbuka (Klik Kanan)"
            );
        }
    }

    public void sendCorpsePackets(Player viewer, CorpseData corpse) {
        if (corpse.getLocation().getWorld() == null || !viewer.getWorld().equals(corpse.getLocation().getWorld())) {
            return;
        }

        UserProfile profile = new UserProfile(corpse.getCorpseId(), corpse.getOwnerName());
        profile.setTextureProperties(corpse.getSkinProperties());

        WrapperPlayServerPlayerInfoUpdate.PlayerInfo info = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                profile,
                false,
                0,
                GameMode.SURVIVAL,
                null,
                null
        );
        WrapperPlayServerPlayerInfoUpdate infoPacket = new WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER, WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED),
                info
        );

        Location loc = corpse.getLocation();
        WrapperPlayServerSpawnEntity spawnPacket = new WrapperPlayServerSpawnEntity(
                corpse.getNpcEntityId(),
                Optional.of(corpse.getCorpseId()),
                EntityTypes.PLAYER,
                new Vector3d(loc.getX(), loc.getY(), loc.getZ()),
                0f,
                loc.getYaw(),
                loc.getYaw(),
                0,
                Optional.empty()
        );

        List<EntityData<?>> metadata = new ArrayList<>();
        metadata.add(new EntityData<>(6, EntityDataTypes.ENTITY_POSE, EntityPose.SLEEPING));
        metadata.add(new EntityData<>(17, EntityDataTypes.BYTE, (byte) 0x7F));
        WrapperPlayServerEntityMetadata metaPacket = new WrapperPlayServerEntityMetadata(corpse.getNpcEntityId(), metadata);

        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, infoPacket);
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, spawnPacket);
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, metaPacket);
    }

    public void destroyCorpsePackets(Player viewer, CorpseData corpse) {
        WrapperPlayServerDestroyEntities destroyPacket = new WrapperPlayServerDestroyEntities(corpse.getNpcEntityId());
        WrapperPlayServerPlayerInfoRemove removeInfoPacket = new WrapperPlayServerPlayerInfoRemove(corpse.getCorpseId());
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, destroyPacket);
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, removeInfoPacket);
    }

    public void removeCorpse(CorpseData corpse) {
        corpses.remove(corpse.getCorpseId());
        if (corpse.getInteractionEntityUuid() != null) {
            interactionToCorpse.remove(corpse.getInteractionEntityUuid());
            Entity interaction = Bukkit.getEntity(corpse.getInteractionEntityUuid());
            if (interaction != null) interaction.remove();
        }
        if (corpse.getHologramEntityUuid() != null) {
            Entity holo = Bukkit.getEntity(corpse.getHologramEntityUuid());
            if (holo != null) holo.remove();
        }
        if (corpse.getLocation().getWorld() != null) {
            for (Player viewer : corpse.getLocation().getWorld().getPlayers()) {
                destroyCorpsePackets(viewer, corpse);
            }
        }
    }

    private void startTicker() {
        new BukkitRunnable() {
            @Override
            public void run() {
                Iterator<CorpseData> iterator = corpses.values().iterator();
                while (iterator.hasNext()) {
                    CorpseData corpse = iterator.next();
                    if (corpse.isExpired()) {
                        iterator.remove();
                        if (corpse.getInteractionEntityUuid() != null) {
                            interactionToCorpse.remove(corpse.getInteractionEntityUuid());
                            Entity interaction = Bukkit.getEntity(corpse.getInteractionEntityUuid());
                            if (interaction != null) interaction.remove();
                        }
                        if (corpse.getHologramEntityUuid() != null) {
                            Entity holo = Bukkit.getEntity(corpse.getHologramEntityUuid());
                            if (holo != null) holo.remove();
                        }
                        if (corpse.getLocation().getWorld() != null) {
                            for (Player viewer : corpse.getLocation().getWorld().getPlayers()) {
                                destroyCorpsePackets(viewer, corpse);
                            }
                        }
                        continue;
                    }

                    if (corpse.getHologramEntityUuid() != null) {
                        Entity holo = Bukkit.getEntity(corpse.getHologramEntityUuid());
                        if (holo instanceof TextDisplay display) {
                            display.text(buildHologramText(corpse));
                        }
                    }
                }
            }
        }.runTaskTimer(plugin, 20L, 20L);
    }

    @EventHandler
    public void onInteractCorpse(PlayerInteractEntityEvent event) {
        Entity clicked = event.getRightClicked();
        UUID corpseId = interactionToCorpse.get(clicked.getUniqueId());
        if (corpseId == null) return;

        CorpseData corpse = corpses.get(corpseId);
        if (corpse == null) return;

        event.setCancelled(true);
        Player player = event.getPlayer();

        if (corpse.isLocked() && !corpse.getOwnerUuid().equals(player.getUniqueId()) && !player.hasPermission("crpdeath.bypasslock")) {
            String msg = plugin.getConfig().getString("messages.corpse-locked", "<red>Mayat masih terkunci!")
                    .replace("{time}", String.valueOf(corpse.getRemainingLockSeconds()));
            player.sendMessage(plugin.getMiniMessage().deserialize(msg));
            player.playSound(player.getLocation(), Sound.BLOCK_CHEST_LOCKED, 1.0f, 1.0f);
            return;
        }

        player.playSound(player.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.8f, 1.0f);
        player.openInventory(corpse.getInventory());
    }

    @EventHandler
    public void onCloseCorpseInventory(InventoryCloseEvent event) {
        Inventory closed = event.getInventory();
        CorpseData target = null;
        for (CorpseData corpse : corpses.values()) {
            if (corpse.getInventory().equals(closed)) {
                target = corpse;
                break;
            }
        }
        if (target == null) return;

        boolean isEmpty = true;
        for (ItemStack item : closed.getContents()) {
            if (item != null && item.getType() != Material.AIR) {
                isEmpty = false;
                break;
            }
        }
        if (isEmpty) {
            removeCorpse(target);
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (CorpseData corpse : corpses.values()) {
                sendCorpsePackets(player, corpse);
            }
        }, 10L);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        for (CorpseData corpse : corpses.values()) {
            if (corpse.getLocation().getWorld() != null && corpse.getLocation().getWorld().equals(player.getWorld())) {
                sendCorpsePackets(player, corpse);
            }
        }
    }

    public void cleanupAll() {
        for (CorpseData corpse : new ArrayList<>(corpses.values())) {
            removeCorpse(corpse);
        }
    }
}
