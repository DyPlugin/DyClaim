package dev.dyclaim.manager;

import dev.dyclaim.model.ClaimData;
import dev.dyclaim.platform.core.ProtectionRules;
import org.bukkit.configuration.file.FileConfiguration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Settings read by every protection, movement and redstone event. They are read once per configuration load
 * instead of walking the YAML tree on each event; protection rules are resolved once per world and setting.
 * Results are identical to {@link ProtectionRules#resolve}.
 */
public final class HotSettings {
    public final boolean externalFire,externalFluid,crossOwnerPistons,crossOwnerHoppers,crossOwnerDispensers,externalGrowth,externalRedstone,
            farmlandVisitors,farmlandMobs,permissionGroups,bypassDefault,claimMessages,messageColors,entryBans,warnings,resetWarningsOnExit,
            useTitle,showClaimName,noticeToggle,petProtection,denialActionbar,visitorLog;
    /** Built-in and configured block and entity rules (protection.type-lists), answered once per type. */
    public final dev.dyclaim.platform.core.TypeRules types;
    /** protection.mobs.remove-on-entry, read once instead of for every scanned mob. */
    public final boolean sweepKeepsNamed,sweepKeepsTamed;
    public final String sweepScope;
    public final dev.dyclaim.platform.core.TypeRules.Names sweepIncluded,sweepExcluded;
    public final int visitorLogEntries;
    /** Minimum milliseconds between two protection messages to one player; 0 sends every message. */
    public final long denialCooldownMillis;
    /** Entry and exit sounds; null when notification.sounds is off or the sound name is unknown on this server. */
    public final org.bukkit.Sound enterSound,leaveSound;
    public final float soundVolume,soundPitch;
    private final ProtectionRules.Config config;
    private final Map<String,Map<String,Rule>> rules=new ConcurrentHashMap<>();
    /** Everything about one setting in one world except the claim's own choice. */
    private record Rule(ProtectionPolicy.Value forced,ProtectionPolicy.Value claimOn,ProtectionPolicy.Value claimOff,ProtectionPolicy.Value worldDefault,
                        ProtectionPolicy.Value rootDefault,ProtectionPolicy.Value fallback,ProtectionPolicy.Value fallbackOn,ProtectionPolicy.Value fallbackOff,boolean inheritsExplosions){}

    private HotSettings(FileConfiguration values) {
        config=new ProtectionRules.Config(){
            public Object get(String path){return values.get(path);}
            public boolean contains(String path){return values.contains(path);}
        };
        externalFire=values.getBoolean("protection.boundaries.block-external-fire");
        externalFluid=values.getBoolean("protection.boundaries.block-external-fluid");
        crossOwnerPistons=values.getBoolean("protection.boundaries.block-cross-owner-pistons");
        crossOwnerHoppers=values.getBoolean("protection.boundaries.block-cross-owner-hoppers");
        crossOwnerDispensers=values.getBoolean("protection.boundaries.block-cross-owner-dispensers",true);
        externalGrowth=values.getBoolean("protection.boundaries.block-external-growth",true);
        externalRedstone=values.getBoolean("protection.boundaries.block-external-redstone-effects");
        farmlandVisitors=values.getBoolean("protection.farmland.protect-from-visitors");
        farmlandMobs=values.getBoolean("protection.farmland.protect-from-mobs");
        permissionGroups=values.getBoolean("integrations.permission-groups.enabled",true);
        bypassDefault=values.getBoolean("admin.bypass.enabled-by-default",true);
        claimMessages=values.getBoolean("claim-messages.enabled");
        messageColors=values.getBoolean("claim-messages.allow-colors");
        entryBans=values.getBoolean("claim-entry-bans.enabled");
        warnings=values.getBoolean("warnings.enabled");
        resetWarningsOnExit=values.getBoolean("warnings.reset-on-exit");
        useTitle=values.getBoolean("notification.use-title",false);
        showClaimName=values.getBoolean("notification.show-claim-name",true);
        noticeToggle=values.getBoolean("notification.player-toggle",true);
        petProtection=values.getBoolean("protection.pets.protect-from-players",false);
        visitorLog=values.getBoolean("visitor-log.enabled",false);
        visitorLogEntries=Math.max(1,Math.min(50,values.getInt("visitor-log.entries",10)));
        String lists="protection.type-lists.",sweep="protection.mobs.remove-on-entry.";
        types=new dev.dyclaim.platform.core.TypeRules(values.getStringList(lists+"protect-blocks"),values.getStringList(lists+"open-blocks"),
                values.getStringList(lists+"protect-entities"),values.getStringList(lists+"open-entities"));
        sweepKeepsNamed=values.getBoolean(sweep+"protect-named");sweepKeepsTamed=values.getBoolean(sweep+"protect-tamed");
        sweepScope=values.getString(sweep+"entity-scope","hostile");
        sweepIncluded=new dev.dyclaim.platform.core.TypeRules.Names(values.getStringList(sweep+"included-types"));
        sweepExcluded=new dev.dyclaim.platform.core.TypeRules.Names(values.getStringList(sweep+"excluded-types"));
        denialActionbar="actionbar".equalsIgnoreCase(values.getString("protection-messages.display","chat"));
        denialCooldownMillis=Math.max(0,values.getLong("protection-messages.cooldown-ms",0));
        boolean sounds=values.getBoolean("notification.sounds.enabled",false);
        enterSound=sounds?sound(values.getString("notification.sounds.enter")):null;
        leaveSound=sounds?sound(values.getString("notification.sounds.leave")):null;
        soundVolume=(float)values.getDouble("notification.sounds.volume",0.6);
        soundPitch=(float)values.getDouble("notification.sounds.pitch",1.4);
    }
    @SuppressWarnings({"deprecation","removal"})
    private static org.bukkit.Sound sound(String name){
        if(name==null||name.isBlank())return null;
        try{return org.bukkit.Sound.valueOf(name.trim().toUpperCase(java.util.Locale.ROOT));}catch(RuntimeException|LinkageError unknown){return null;}
    }
    public static HotSettings of(FileConfiguration values){return new HotSettings(values);}

    public ProtectionPolicy.Value resolve(ClaimData claim,String key) {
        String worldName=claim.getWorld();
        Map<String,Rule> world=rules.get(worldName);
        if(world==null)world=rules.computeIfAbsent(worldName,name->new ConcurrentHashMap<>());
        Rule rule=world.get(key);
        if(rule==null)rule=world.computeIfAbsent(key,setting->rule(worldName,setting));
        // Every answer is one of the rule's prepared values, so a protection check allocates nothing here.
        if(rule.forced!=null)return rule.forced;
        Boolean choice=claim.getChoice(key);
        if(choice!=null)return choice?rule.claimOn:rule.claimOff;
        if(rule.worldDefault!=null)return rule.worldDefault;
        if(rule.rootDefault!=null)return rule.rootDefault;
        if(rule.inheritsExplosions)return resolve(claim,"explosions").enabled()?rule.fallbackOn:rule.fallbackOff;
        return rule.fallback;
    }
    public boolean enabled(ClaimData claim,String key){return resolve(claim,key).enabled();}

    private Rule rule(String worldName,String key) {
        String root="protection."+key,world="claim-rules.worlds."+worldName+".protection."+key;
        Object globalForced=config.get(root+".forced-value"),worldForced=config.get(world+".forced-value");
        boolean locked=!config.bool(world+".player-toggle",config.bool(root+".player-toggle",true));
        Boolean forced=globalForced instanceof Boolean value?value:worldForced instanceof Boolean value?value:null;
        Boolean worldDefault=config.contains(world+".default")?config.bool(world+".default",false):null;
        Boolean rootDefault=config.get(root+".default") instanceof Boolean value?value:null;
        return new Rule(forced==null?null:new ProtectionPolicy.Value(forced,true,globalForced instanceof Boolean?"server":"world"),
                new ProtectionPolicy.Value(true,locked,"claim"),new ProtectionPolicy.Value(false,locked,"claim"),
                worldDefault==null?null:new ProtectionPolicy.Value(worldDefault,locked,"world-default"),
                rootDefault==null?null:new ProtectionPolicy.Value(rootDefault,locked,"default"),
                new ProtectionPolicy.Value(ProtectionRules.fallback(config,key),locked,"default"),
                new ProtectionPolicy.Value(true,locked,"default"),new ProtectionPolicy.Value(false,locked,"default"),key.equals("mob-explosions"));
    }
}
