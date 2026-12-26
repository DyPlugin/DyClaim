package dev.dyclaim;

import dev.dyclaim.command.ClaimCommand;
import dev.dyclaim.command.UnclaimCommand;
import dev.dyclaim.hook.ClaimPluginHooks;
import dev.dyclaim.hook.GriefPreventionHook;
import dev.dyclaim.hook.WorldGuardHook;
import dev.dyclaim.listener.ClaimProtectionListener;
import dev.dyclaim.listener.PlayerListener;
import dev.dyclaim.manager.*;
import dev.dyclaim.visualizer.ChunkVisualizer;
import org.bukkit.plugin.java.JavaPlugin;

public class DyClaim extends JavaPlugin {

    private static DyClaim instance;
    private ConfigManager configManager;
    private MessageManager messageManager;
    private ClaimManager claimManager;
    private EconomyManager economyManager;
    private CooldownManager cooldownManager;
    private ConfirmationManager confirmationManager;
    private ChunkVisualizer chunkVisualizer;
    private TeleportManager teleportManager;
    private UpdateChecker updateChecker;
    private AccessManager accessManager;
    private AcquisitionRules acquisitionRules;
    private FeatureManager featureManager;
    private TransactionManager transactionManager;
    private ClanTrustManager clanTrustManager;
    private dev.dyclaim.platform.PlatformTasks platformTasks;
    private dev.dyclaim.hook.Integrations integrations;
    private dev.dyclaim.lib.bstats.bukkit.Metrics metrics;
    /** bStats project: https://bstats.org/plugin/bukkit/DyClaim/34849 */
    private static final int BSTATS_ID = 34849;

    @Override
    public void onEnable() {
        instance = this;
        platformTasks = dev.dyclaim.platform.PlatformTasks.distribution(this);

        saveDefaultConfig();
        if (!new java.io.File(getDataFolder(),"messages_en.yml").exists()) saveResource("messages_en.yml", false);
        if (!new java.io.File(getDataFolder(),"messages_tr.yml").exists()) saveResource("messages_tr.yml", false);

        this.configManager = new ConfigManager(this);
        this.messageManager = new MessageManager(this);
        this.claimManager = new ClaimManager(this);
        this.economyManager = new EconomyManager(this);
        this.cooldownManager = new CooldownManager(this);
        this.confirmationManager = new ConfirmationManager(this);
        this.chunkVisualizer = new ChunkVisualizer(this);
        this.teleportManager = new TeleportManager(this);
        this.accessManager = new AccessManager(this);
        this.acquisitionRules = new AcquisitionRules(this);
        this.transactionManager = new TransactionManager(this);
        this.clanTrustManager = new ClanTrustManager(this);
        this.featureManager = new FeatureManager(this);

        try {
            WorldGuardHook.init();
        } catch (NoClassDefFoundError ignored) {
        }
        try {
            GriefPreventionHook.init();
        } catch (NoClassDefFoundError ignored) {
        }
        ClaimPluginHooks.init(this);

        ClaimCommand claimCommand = new ClaimCommand(this);
        getCommand("claim").setExecutor(claimCommand);
        getCommand("claim").setTabCompleter(claimCommand);
        for (String shortcut : new String[]{"dyca", "cltp"}) {
            getCommand(shortcut).setExecutor(claimCommand);
            getCommand(shortcut).setTabCompleter(claimCommand);
        }

        UnclaimCommand unclaimCommand = new UnclaimCommand(this);
        getCommand("unclaim").setExecutor(unclaimCommand);

        getCommand("onayla").setExecutor((sender, cmd, lbl, a) -> {
            if (sender instanceof org.bukkit.entity.Player p) {
                if (!confirmationManager.confirm(p.getUniqueId(),a.length==0?null:a[0])) {
                    p.sendMessage(messageManager.getPrefixed(p, "confirm-none"));
                }
            }
            return true;
        });

        getCommand("reddet").setExecutor((sender, cmd, lbl, a) -> {
            if (sender instanceof org.bukkit.entity.Player p) {
                if (!confirmationManager.deny(p.getUniqueId(),a.length==0?null:a[0])) {
                    p.sendMessage(messageManager.getPrefixed(p, "confirm-none"));
                }
            }
            return true;
        });

        ClaimProtectionListener protection = new ClaimProtectionListener(this);
        getServer().getPluginManager().registerEvents(protection, this);
        dev.dyclaim.platform.ItemTransportGuard.register(this, protection, protection::blocksTransport);
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);
        getServer().getPluginManager().registerEvents(teleportManager, this);
        getServer().getPluginManager().registerEvents(featureManager, this);
        featureManager.reloadTasks();

        integrations = new dev.dyclaim.hook.Integrations(this);
        integrations.start();
        startMetrics();

        this.updateChecker = new UpdateChecker(this);
        getServer().getPluginManager().registerEvents(updateChecker, this);
        updateChecker.check();

        getLogger().info("DyClaim " + getDescription().getVersion() + " enabled!");
    }

    @Override
    public void onDisable() {
        if(integrations!=null) shutdown("integrations",integrations::close);
        if(metrics!=null) shutdown("metrics",metrics::shutdown);
        if(updateChecker!=null) shutdown("update checker",updateChecker::close);
        if(confirmationManager!=null) shutdown("confirmations",confirmationManager::clear);
        if(teleportManager!=null) shutdown("teleports",teleportManager::close);
        if(featureManager!=null) shutdown("feature state",featureManager::close);
        if (claimManager != null) {
            shutdown("claims",claimManager::saveAllSync);
        }
        if (chunkVisualizer != null) {
            shutdown("visualization",chunkVisualizer::cleanupAll);
        }
        if(platformTasks!=null) shutdown("platform tasks",platformTasks::close);
        getLogger().info("DyClaim disabled!");
    }

    private void shutdown(String component,Runnable action) {
        try{action.run();}
        catch(RuntimeException ex){getLogger().log(java.util.logging.Level.SEVERE,"Failed to close "+component+"; continuing DyClaim shutdown",ex);}
    }

    public static DyClaim getInstance() {
        return instance;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public MessageManager getMessageManager() {
        return messageManager;
    }

    public ClaimManager getClaimManager() {
        return claimManager;
    }

    public EconomyManager getEconomyManager() {
        return economyManager;
    }

    public CooldownManager getCooldownManager() {
        return cooldownManager;
    }

    public ConfirmationManager getConfirmationManager() {
        return confirmationManager;
    }

    public ChunkVisualizer getChunkVisualizer() {
        return chunkVisualizer;
    }

    public TeleportManager getTeleportManager() {
        return teleportManager;
    }

    public void reload() {
        configManager.reload();
        messageManager.reload();
        confirmationManager.clear();
        if(teleportManager!=null)teleportManager.close();
        chunkVisualizer.cleanupAll();
        featureManager.reloadTasks();
        if(updateChecker!=null) updateChecker.reload();
        if(integrations!=null) integrations.reload();
    }

    /** Anonymous bStats statistics; metrics.enabled and the global bStats config can both turn it off. */
    private void startMetrics() {
        if (!configManager.values().getBoolean("metrics.enabled", true)) return;
        try {
            metrics = new dev.dyclaim.lib.bstats.bukkit.Metrics(this, BSTATS_ID);
            metrics.addCustomChart(new dev.dyclaim.lib.bstats.charts.SimplePie("language_mode", () -> configManager.getLang()));
            metrics.addCustomChart(new dev.dyclaim.lib.bstats.charts.SimplePie("platform", () -> platformTasks.isRegionThreaded() ? "Folia" : "Standard"));
            metrics.addCustomChart(new dev.dyclaim.lib.bstats.charts.SimplePie("economy", () -> economyManager.isEnabled() ? "Enabled" : "Disabled"));
            metrics.addCustomChart(new dev.dyclaim.lib.bstats.charts.SimplePie("claims", () -> claimRange(claimManager.getClaimCount())));
            metrics.addCustomChart(new dev.dyclaim.lib.bstats.charts.SimplePie("placeholderapi", () -> integrations.placeholdersActive() ? "Yes" : "No"));
            metrics.addCustomChart(new dev.dyclaim.lib.bstats.charts.AdvancedPie("map_plugins", () -> {
                java.util.Map<String, Integer> maps = new java.util.HashMap<>();
                for (String name : integrations.activeMaps()) maps.put(name, 1);
                if (maps.isEmpty()) maps.put("None", 1);
                return maps;
            }));
        } catch (RuntimeException ex) {
            getLogger().warning("bStats metrics could not start: " + ex.getMessage());
        }
    }

    static String claimRange(int claims) {
        if (claims == 0) return "0";
        if (claims <= 10) return "1-10";
        if (claims <= 50) return "11-50";
        if (claims <= 200) return "51-200";
        if (claims <= 1000) return "201-1000";
        return "1000+";
    }
    public dev.dyclaim.hook.Integrations getIntegrations(){return integrations;}
    public AccessManager getAccessManager(){return accessManager;}
    public AcquisitionRules getAcquisitionRules(){return acquisitionRules;}
    public FeatureManager getFeatureManager(){return featureManager;}
    public TransactionManager getTransactionManager(){return transactionManager;}
    public ClanTrustManager getClanTrustManager(){return clanTrustManager;}
    public dev.dyclaim.platform.PlatformTasks getPlatformTasks(){return platformTasks;}
}
