package id.afterlife.corpse;

import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import org.bukkit.Location;
import org.bukkit.inventory.Inventory;

import java.util.List;
import java.util.UUID;

public class CorpseData {

    private final UUID corpseId;
    private final int npcEntityId;
    private final UUID ownerUuid;
    private final String ownerName;
    private final List<TextureProperty> skinProperties;
    private final Location location;
    private final Inventory inventory;
    private long unlockTimestamp;
    private final long despawnTimestamp;
    private UUID interactionEntityUuid;
    private UUID hologramEntityUuid;

    public CorpseData(UUID corpseId,
                      int npcEntityId,
                      UUID ownerUuid,
                      String ownerName,
                      List<TextureProperty> skinProperties,
                      Location location,
                      Inventory inventory,
                      long unlockTimestamp,
                      long despawnTimestamp) {
        this.corpseId = corpseId;
        this.npcEntityId = npcEntityId;
        this.ownerUuid = ownerUuid;
        this.ownerName = ownerName;
        this.skinProperties = skinProperties;
        this.location = location;
        this.inventory = inventory;
        this.unlockTimestamp = unlockTimestamp;
        this.despawnTimestamp = despawnTimestamp;
    }

    public UUID getCorpseId() { return corpseId; }
    public int getNpcEntityId() { return npcEntityId; }
    public UUID getOwnerUuid() { return ownerUuid; }
    public String getOwnerName() { return ownerName; }
    public List<TextureProperty> getSkinProperties() { return skinProperties; }
    public Location getLocation() { return location; }
    public Inventory getInventory() { return inventory; }
    public long getUnlockTimestamp() { return unlockTimestamp; }
    public long getDespawnTimestamp() { return despawnTimestamp; }

    public UUID getInteractionEntityUuid() { return interactionEntityUuid; }
    public void setInteractionEntityUuid(UUID interactionEntityUuid) { this.interactionEntityUuid = interactionEntityUuid; }

    public UUID getHologramEntityUuid() { return hologramEntityUuid; }
    public void setHologramEntityUuid(UUID hologramEntityUuid) { this.hologramEntityUuid = hologramEntityUuid; }

    public void unlockNow() {
        this.unlockTimestamp = System.currentTimeMillis();
    }

    public boolean isLocked() {
        return System.currentTimeMillis() < unlockTimestamp;
    }

    public long getRemainingLockSeconds() {
        long diff = unlockTimestamp - System.currentTimeMillis();
        return Math.max(0, (diff + 999) / 1000);
    }

    public boolean isExpired() {
        return System.currentTimeMillis() >= despawnTimestamp;
    }
}
