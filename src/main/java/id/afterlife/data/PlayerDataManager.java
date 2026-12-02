package id.afterlife.data;

import id.afterlife.AfterlifePlugin;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class PlayerDataManager {

    private final AfterlifePlugin plugin;
    private final File file;
    private YamlConfiguration config;
    private final Map<UUID, Integer> deathCounts = new HashMap<>();
    private final Map<UUID, String> lastCorpseLocations = new HashMap<>();

    public PlayerDataManager(AfterlifePlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data.yml");
        load();
    }

    public void load() {
        if (!file.exists()) {
            try {
                file.getParentFile().mkdirs();
                file.createNewFile();
            } catch (IOException e) {
                plugin.getLogger().severe("Gagal membuat file data.yml: " + e.getMessage());
            }
        }
        config = YamlConfiguration.loadConfiguration(file);
        if (config.isConfigurationSection("deaths")) {
            for (String key : config.getConfigurationSection("deaths").getKeys(false)) {
                try {
                    UUID uuid = UUID.fromString(key);
                    deathCounts.put(uuid, config.getInt("deaths." + key, 0));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
    }

    public void save() {
        for (Map.Entry<UUID, Integer> entry : deathCounts.entrySet()) {
            config.set("deaths." + entry.getKey().toString(), entry.getValue());
        }
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.getLogger().severe("Gagal menyimpan data.yml: " + e.getMessage());
        }
    }

    public int getDeaths(UUID uuid) {
        return deathCounts.getOrDefault(uuid, 0);
    }

    public void setDeaths(UUID uuid, int amount) {
        int safeAmount = Math.max(0, amount);
        deathCounts.put(uuid, safeAmount);
        config.set("deaths." + uuid.toString(), safeAmount);
        save();
    }

    public void incrementDeaths(UUID uuid) {
        setDeaths(uuid, getDeaths(uuid) + 1);
    }

    public void setLastCorpseLocation(UUID uuid, Location loc) {
        if (loc == null || loc.getWorld() == null) {
            lastCorpseLocations.remove(uuid);
            return;
        }
        String formatted = loc.getWorld().getName() + " (" + loc.getBlockX() + ", " + loc.getBlockY() + ", " + loc.getBlockZ() + ")";
        lastCorpseLocations.put(uuid, formatted);
    }

    public String getLastCorpseLocation(UUID uuid) {
        return lastCorpseLocations.getOrDefault(uuid, "-");
    }
}
