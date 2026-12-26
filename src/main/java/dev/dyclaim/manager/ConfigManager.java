package dev.dyclaim.manager;

import dev.dyclaim.DyClaim;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.Sound;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.EntityType;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

public class ConfigManager {

    private final DyClaim plugin;
    // Replaced as a whole on every change, so readers on any thread take it without locking.
    private volatile FileConfiguration effective;
    private volatile HotSettings hot;

    private String prefix;
    private String lang;

    private boolean economyEnabled;
    private double claimPrice;
    private double previousClaimPrice;
    private boolean autoRefundPriceDifference;
    private int sellRefundPercent;

    private boolean cooldownEnabled;
    private int cooldownSeconds;

    private int maxClaimsPerPlayer;
    private boolean allowClaiming;

    private int teleportWarmup;

    private boolean pvpDisabled;
    private boolean explosionDisabled;
    private boolean mobGriefingDisabled;

    private int visualizationDuration;
    private String particleType;
    private String bedrockBlock;

    private int confirmationTimeout;

    // Volatile and read without the lock: movement notices read them on every chunk crossing.
    private volatile boolean useActionbar;
    private volatile boolean showEnter;
    private volatile boolean showLeave;

    private List<String> blacklistedWorlds;
    private volatile java.util.Set<String> blacklistedLookup=java.util.Set.of();

    public ConfigManager(DyClaim plugin) {
        this.plugin = plugin;
        reload();
    }

    public synchronized void reload() {
        FileConfiguration config = loadValidated();
        this.effective = config;
        this.hot = HotSettings.of(config);
        for (String name : unknownTypes(config)) plugin.getLogger().warning(name + " does not exist on this Minecraft version and is ignored.");

        this.prefix = config.getString("prefix", "&7[&eDy&6Claim&7]");
        this.lang = config.getString("lang", "auto");

        this.economyEnabled = config.getBoolean("economy.enabled", true);
        this.claimPrice = config.getDouble("economy.claim-price", 1500);
        this.previousClaimPrice = config.getDouble("economy.previous-claim-price", this.claimPrice);
        this.autoRefundPriceDifference = config.getBoolean("economy.auto-refund-price-difference", false);
        this.sellRefundPercent = config.getInt("economy.sell-refund-percent", 60);

        this.cooldownEnabled = config.getBoolean("cooldown.enabled", false);
        this.cooldownSeconds = config.getInt("cooldown.seconds", 0);

        this.maxClaimsPerPlayer = config.getInt("claim.max-claims-per-player", 10);
        this.allowClaiming = config.getBoolean("claim.allow-claiming", true);

        this.teleportWarmup = config.getInt("teleport.warmup-seconds", 3);

        this.pvpDisabled = config.getBoolean("protection.pvp-disabled", true);
        this.explosionDisabled = config.getBoolean("protection.explosion-disabled", true);
        this.mobGriefingDisabled = config.getBoolean("protection.mob-griefing-disabled", true);

        this.visualizationDuration = config.getInt("visualization.duration-seconds", 10);
        this.particleType = config.getString("visualization.particle", "FLAME");
        this.bedrockBlock = config.getString("visualization.bedrock-block", "ORANGE_STAINED_GLASS");

        this.confirmationTimeout = config.getInt("confirmation-timeout", 30);

        this.useActionbar = config.getBoolean("notification.use-actionbar", true);
        this.showEnter = config.getBoolean("notification.show-enter", true);
        this.showLeave = config.getBoolean("notification.show-leave", true);

        this.blacklistedWorlds = config.getStringList("blacklisted-worlds");
        if (this.blacklistedWorlds == null)
            this.blacklistedWorlds = new ArrayList<>();
        this.blacklistedLookup = java.util.Set.copyOf(this.blacklistedWorlds);
    }

    public FileConfiguration values() { return effective; }
    /** Hot-path settings for the current configuration; replaced together with {@link #values()}. */
    public HotSettings hot() { return hot; }

    private FileConfiguration loadValidated() {
        try {
            File file = new File(plugin.getDataFolder(), "config.yml");
            YamlConfiguration candidate = new YamlConfiguration();
            candidate.load(file);
            if(!candidate.contains("confirmations.timeout-seconds"))candidate.set("confirmations.timeout-seconds",candidate.getLong("confirmation-timeout",30));
            try (var input = plugin.getResource("config.yml")) {
                if (input != null) {
                    YamlConfiguration defaults = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(input, java.nio.charset.StandardCharsets.UTF_8));
                    candidate.setDefaults(defaults); candidate.options().copyDefaults(true);
                }
            }
            validate(candidate);
            File temp = new File(plugin.getDataFolder(), "config.yml.tmp");
            candidate.save(temp);
            try { Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (java.nio.file.AtomicMoveNotSupportedException ex) { Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING); }
            plugin.reloadConfig();
            return candidate;
        } catch (Exception ex) { throw new IllegalArgumentException("Invalid configuration; previous valid configuration retained: " + ex.getMessage(), ex); }
    }

    private static final List<String> TYPE_LISTS=List.of("protection.type-lists.protect-blocks","protection.type-lists.open-blocks","protection.type-lists.protect-entities","protection.type-lists.open-entities",
            "protection.mobs.remove-on-entry.excluded-types","protection.mobs.remove-on-entry.included-types");
    /** Exact names in the type lists that this server does not have: newer types on an older server, or typing mistakes. */
    static List<String> unknownTypes(FileConfiguration config) {
        List<String> unknown=new ArrayList<>();
        for(String key:TYPE_LISTS){
            boolean blocks=key.endsWith("-blocks");
            for(String raw:config.getStringList(key)){
                String name=raw.trim().toUpperCase(java.util.Locale.ROOT).replace("MINECRAFT:","");if(name.contains("*"))continue;
                boolean known=blocks?Material.getMaterial(name)!=null:java.util.Arrays.stream(EntityType.values()).anyMatch(type->dev.dyclaim.platform.core.TypeRules.Names.spellings(name).contains(type.name()));
                if(!known)unknown.add(key+": "+name);
            }
        }
        return unknown;
    }
    public static void validate(FileConfiguration config) {
        for(String key:List.of("update-checker.check-interval-hours","update-checker.retry-minutes")) {
            long value=config.getLong(key,key.endsWith("hours")?6:10);
            if(value<1||value>168)throw new IllegalArgumentException(key);
        }
        if(config.getDefaults()!=null)for(String key:config.getDefaults().getKeys(true)) {
            Object expected=config.getDefaults().get(key),actual=config.get(key);
            if(expected instanceof Boolean && !(actual instanceof Boolean))throw new IllegalArgumentException(key+" must be boolean");
            if(expected instanceof Number && !(actual instanceof Number))throw new IllegalArgumentException(key+" must be numeric");
        }
        for (String key : List.of("economy.claim-price","economy.previous-claim-price","market.minimum-price","market.maximum-price")) {
            double value=config.getDouble(key); if(!Double.isFinite(value)||value<0)throw new IllegalArgumentException(key);
        }
        if(config.getInt("economy.sell-refund-percent")<0 || config.getInt("economy.sell-refund-percent")>100)throw new IllegalArgumentException("economy.sell-refund-percent");
        double tax=config.getDouble("market.tax-percent"); if(!Double.isFinite(tax)||tax<0||tax>100)throw new IllegalArgumentException("market.tax-percent");
        if(config.getDouble("market.minimum-price")<=0 || config.getDouble("market.maximum-price")<config.getDouble("market.minimum-price"))throw new IllegalArgumentException("market limits");
        for(String key:List.of("confirmation-timeout","confirmations.timeout-seconds","claim.max-claims-per-player","visualization.duration-seconds","visualization.max-particles-per-run",
                "visualization.max-distance","trust.maximum-duration-days","admin.purge.batch-size","admin.purge.inactive-days","admin.purge.check-interval-minutes","warnings.cooldown-seconds","warnings.window-seconds","warnings.required-count","protection.mobs.remove-on-entry.interval-ticks","protection.mobs.remove-on-entry.batch-size")) {
            long value=config.getLong(key); if(value<=0||value>Integer.MAX_VALUE/20)throw new IllegalArgumentException(key);
        }
        for(String key:List.of("cooldown.seconds","teleport.warmup-seconds","claim-rules.spacing.minimum-empty-chunks")) if(config.getLong(key)<0||config.getLong(key)>Integer.MAX_VALUE/20)throw new IllegalArgumentException(key);
        if(!"auto".equals(config.getString("lang"))&&!MessageManager.LANGUAGES.contains(config.getString("lang")))throw new IllegalArgumentException("lang");
        if(config.getInt("claim-messages.maximum-length")<1||config.getInt("claim-messages.maximum-length")>128)throw new IllegalArgumentException("claim-messages.maximum-length");
        if(config.getInt("claim-entry-bans.maximum-per-claim")<1||config.getInt("claim-entry-bans.maximum-per-claim")>1000)throw new IllegalArgumentException("claim-entry-bans.maximum-per-claim");
        if(config.getInt("integrations.maps.refresh-seconds")<10||config.getInt("integrations.maps.refresh-seconds")>3600)throw new IllegalArgumentException("integrations.maps.refresh-seconds");
        for(String key:List.of("integrations.maps.fill-opacity","integrations.maps.line-opacity")){double value=config.getDouble(key);if(!Double.isFinite(value)||value<0||value>1)throw new IllegalArgumentException(key);}
        if(!"sink".equals(config.getString("market.tax-destination")))throw new IllegalArgumentException("Only tax-destination: sink is supported");
        if(config.getInt("ownership.max-coowners")!=1)throw new IllegalArgumentException("max-coowners must be 1");
        if(config.getInt("names.maximum-length")<1||config.getInt("names.maximum-length")>64)throw new IllegalArgumentException("names.maximum-length");
        if(config.getLong("claim.playtime-bonus.hours-per-claim",5)<1||config.getLong("claim.playtime-bonus.hours-per-claim",5)>100000)throw new IllegalArgumentException("claim.playtime-bonus.hours-per-claim");
        if(config.getInt("claim.playtime-bonus.maximum-bonus",10)<0||config.getInt("claim.playtime-bonus.maximum-bonus",10)>100000)throw new IllegalArgumentException("claim.playtime-bonus.maximum-bonus");
        if(config.getInt("claim-map.radius",4)<1||config.getInt("claim-map.radius",4)>10)throw new IllegalArgumentException("claim-map.radius");
        if(!java.util.Set.of("chat","actionbar").contains(config.getString("protection-messages.display","chat").toLowerCase(java.util.Locale.ROOT)))throw new IllegalArgumentException("protection-messages.display");
        if(config.getLong("protection-messages.cooldown-ms",0)<0||config.getLong("protection-messages.cooldown-ms",0)>600000)throw new IllegalArgumentException("protection-messages.cooldown-ms");
        for(String key:List.of("notification.sounds.enter","notification.sounds.leave"))Sound.valueOf(config.getString(key,"BLOCK_NOTE_BLOCK_PLING").trim().toUpperCase(java.util.Locale.ROOT));
        for(String key:List.of("notification.sounds.volume","notification.sounds.pitch")){double value=config.getDouble(key,1);if(!Double.isFinite(value)||value<0||value>4)throw new IllegalArgumentException(key);}
        if(config.getInt("claim-fly.fall-protection-seconds",10)<0||config.getInt("claim-fly.fall-protection-seconds",10)>300)throw new IllegalArgumentException("claim-fly.fall-protection-seconds");
        Particle.valueOf(config.getString("visualization.particle"));
        if(!Material.valueOf(config.getString("visualization.bedrock-block")).isBlock())throw new IllegalArgumentException("visualization.bedrock-block");
        if(!java.util.Set.of("display","particles").contains(config.getString("visualization.style","display").toLowerCase(java.util.Locale.ROOT)))throw new IllegalArgumentException("visualization.style");
        if(!Material.valueOf(config.getString("visualization.display-block","LIME_STAINED_GLASS")).isBlock())throw new IllegalArgumentException("visualization.display-block");
        if(!config.getString("visualization.display-glow","#55FF55").matches("#[0-9A-Fa-f]{6}"))throw new IllegalArgumentException("visualization.display-glow");
        Sound.valueOf(config.getString("warnings.sound"));
        for(String key:List.of("warnings.sound-volume","warnings.sound-pitch")) {
            double value=config.getDouble(key);if(!Double.isFinite(value)||value<0||value>4)throw new IllegalArgumentException(key);
        }
        if(!List.of("hostile","all-mobs","list").contains(config.getString("protection.mobs.remove-on-entry.entity-scope")))throw new IllegalArgumentException("entity-scope");
        if(config.getInt("claim-radius.maximum-radius",2)<1||config.getInt("claim-radius.maximum-radius",2)>5)throw new IllegalArgumentException("claim-radius.maximum-radius");
        if(config.getInt("visitor-log.entries",10)<1||config.getInt("visitor-log.entries",10)>50)throw new IllegalArgumentException("visitor-log.entries");
        for(String key:List.of("unstuck.warmup-seconds","unstuck.cooldown-seconds"))if(config.getLong(key)<0||config.getLong(key)>86400)throw new IllegalArgumentException(key);
        // Names only have to look like type names: a type this Minecraft version does not know simply never matches.
        for(String key:TYPE_LISTS){
            if(config.contains(key)&&!config.isList(key))throw new IllegalArgumentException(key+" must be a list");
            for(String type:config.getStringList(key))if(!dev.dyclaim.platform.core.TypeRules.Names.valid(type))throw new IllegalArgumentException(key+": "+type);
        }
        if(!List.of("server-ban","claim-entry-ban").contains(config.getString("warnings.punishment.type")))throw new IllegalArgumentException("punishment.type");
        dev.dyclaim.util.Rules.expiry(config.getString("warnings.punishment.duration"),0,Long.MAX_VALUE,false);
        for(String key:config.getKeys(true)) {
            if(key.endsWith("forced-value")&&config.get(key)!=null&&!(config.get(key) instanceof Boolean))throw new IllegalArgumentException(key);
            if(key.endsWith("player-toggle")&&!(config.get(key) instanceof Boolean))throw new IllegalArgumentException(key);
            if(key.startsWith("claim-rules.worlds.")&&key.endsWith("chunk-price")) {
                double price=config.getDouble(key);if(!Double.isFinite(price)||price<0)throw new IllegalArgumentException(key);
            }
            if(key.startsWith("claim-rules.worlds.")&&key.endsWith("claim-limit")&&config.getInt(key)<=0)throw new IllegalArgumentException(key);
        }
    }

    public synchronized void saveConfig() {
        FileConfiguration config = plugin.getConfig();
        config.set("prefix", prefix);
        config.set("lang", lang);
        config.set("economy.enabled", economyEnabled);
        config.set("economy.claim-price", claimPrice);
        config.set("economy.previous-claim-price", previousClaimPrice);
        config.set("economy.auto-refund-price-difference", autoRefundPriceDifference);
        config.set("economy.sell-refund-percent", sellRefundPercent);
        config.set("cooldown.enabled", cooldownEnabled);
        config.set("cooldown.seconds", cooldownSeconds);
        config.set("claim.max-claims-per-player", maxClaimsPerPlayer);
        config.set("claim.allow-claiming", allowClaiming);
        config.set("protection.pvp-disabled", pvpDisabled);
        config.set("protection.explosion-disabled", explosionDisabled);
        config.set("protection.mob-griefing-disabled", mobGriefingDisabled);
        config.set("blacklisted-worlds", blacklistedWorlds);
        config.set("notification.use-actionbar", useActionbar);
        config.set("notification.show-enter", showEnter);
        config.set("notification.show-leave", showLeave);
        plugin.saveConfig();
        // Readers may retain this view while an administrator makes the next change.
        YamlConfiguration snapshot=new YamlConfiguration();
        try{snapshot.loadFromString(config.saveToString());}
        catch(org.bukkit.configuration.InvalidConfigurationException ex){throw new IllegalStateException("Could not snapshot valid configuration",ex);}
        if(config.getDefaults()!=null)snapshot.setDefaults(config.getDefaults());effective = snapshot;hot = HotSettings.of(snapshot);
    }

    public synchronized String getPrefix() {
        return prefix;
    }

    public synchronized String getLang() {
        return lang;
    }

    public synchronized boolean isEconomyEnabled() {
        return economyEnabled;
    }

    public synchronized double getClaimPrice() {
        return claimPrice;
    }

    public synchronized int getSellRefundPercent() {
        return sellRefundPercent;
    }

    public synchronized double getPreviousClaimPrice() {
        return previousClaimPrice;
    }

    public synchronized boolean isAutoRefundPriceDifference() {
        return autoRefundPriceDifference;
    }

    public synchronized boolean isCooldownEnabled() {
        return cooldownEnabled;
    }

    public synchronized int getCooldownSeconds() {
        return cooldownSeconds;
    }

    public synchronized int getMaxClaimsPerPlayer() {
        return maxClaimsPerPlayer;
    }

    public synchronized boolean isAllowClaiming() {
        return allowClaiming;
    }

    public synchronized int getTeleportWarmup() {
        return teleportWarmup;
    }

    public synchronized boolean isPvpDisabled() {
        return pvpDisabled;
    }

    public synchronized boolean isExplosionDisabled() {
        return explosionDisabled;
    }

    public synchronized boolean isMobGriefingDisabled() {
        return mobGriefingDisabled;
    }

    public synchronized int getVisualizationDuration() {
        return visualizationDuration;
    }

    public synchronized String getParticleType() {
        return particleType;
    }

    public synchronized String getBedrockBlock() {
        return bedrockBlock;
    }

    public synchronized int getConfirmationTimeout() {
        return confirmationTimeout;
    }

    public synchronized List<String> getBlacklistedWorlds() {
        return List.copyOf(blacklistedWorlds);
    }

    public boolean isWorldBlacklisted(String worldName) {
        return blacklistedLookup.contains(worldName);
    }

    public boolean isUseActionbar() {
        return useActionbar;
    }

    public boolean isShowEnter() {
        return showEnter;
    }

    public boolean isShowLeave() {
        return showLeave;
    }

    public synchronized void setPrefix(String prefix) {
        this.prefix = prefix;
        saveConfig();
    }

    public synchronized void setEconomyEnabled(boolean economyEnabled) {
        this.economyEnabled = economyEnabled;
        saveConfig();
    }

    public synchronized void setClaimPrice(double claimPrice) {
        if(!Double.isFinite(claimPrice)||claimPrice<0)throw new IllegalArgumentException("Invalid price");
        this.previousClaimPrice = this.claimPrice;
        this.claimPrice = claimPrice;
        saveConfig();
    }

    public synchronized void setPreviousClaimPrice(double previousClaimPrice) {
        this.previousClaimPrice = previousClaimPrice;
        saveConfig();
    }

    public synchronized void setAutoRefundPriceDifference(boolean autoRefundPriceDifference) {
        this.autoRefundPriceDifference = autoRefundPriceDifference;
        saveConfig();
    }

    public synchronized void setCooldownSeconds(int cooldownSeconds) {
        if(cooldownSeconds<0||cooldownSeconds>Integer.MAX_VALUE/20)throw new IllegalArgumentException("Invalid cooldown");
        this.cooldownSeconds = cooldownSeconds;
        this.cooldownEnabled = cooldownSeconds > 0;
        saveConfig();
    }

    public synchronized void setAllowClaiming(boolean allowClaiming) {
        this.allowClaiming = allowClaiming;
        saveConfig();
    }

    public synchronized void setLang(String lang) {
        this.lang = lang;
        saveConfig();
    }

    public synchronized boolean addBlacklistedWorld(String worldName) {
        if (blacklistedWorlds.contains(worldName))
            return false;
        blacklistedWorlds.add(worldName);
        blacklistedLookup = java.util.Set.copyOf(blacklistedWorlds);
        saveConfig();
        return true;
    }

    public synchronized boolean removeBlacklistedWorld(String worldName) {
        boolean removed = blacklistedWorlds.remove(worldName);
        if (removed) {
            blacklistedLookup = java.util.Set.copyOf(blacklistedWorlds);
            saveConfig();
        }
        return removed;
    }
}
