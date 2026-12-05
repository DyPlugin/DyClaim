package dev.dyclaim.manager;

import dev.dyclaim.DyClaim;
import dev.dyclaim.model.*;
import dev.dyclaim.util.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.scheduler.BukkitTask;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

/** Command features share the existing managers rather than creating a second claim model. */
public class FeatureManager implements Listener {
    public static class Seen { public long at; public boolean exempt; }
    public static class WarningChain {
        public List<Long> times=new java.util.concurrent.CopyOnWriteArrayList<>();
        public volatile String stage="pending";public volatile long until;public volatile String mode;public volatile UUID target;public volatile String name;
    }
    public static class State {
        public int version=1;
        public Map<UUID,Seen> lastSeen=new java.util.concurrent.ConcurrentHashMap<>();
        public Map<UUID,Long> bans=new java.util.concurrent.ConcurrentHashMap<>();
        public Map<String,WarningChain> warnings=new java.util.concurrent.ConcurrentHashMap<>();
        public Map<UUID,String> languages=new java.util.concurrent.ConcurrentHashMap<>();
        /** Players who turned claim entry and exit notices off with /claim notices. */
        public Set<UUID> quietNotices=java.util.concurrent.ConcurrentHashMap.newKeySet();
    }
    private final DyClaim plugin;
    private final Path stateFile;
    private final State state;
    private final dev.dyclaim.platform.RegionalEjection regionalEjection;
    private final Set<UUID> auto=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<UUID,Long> autoAttempt=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID,Long> banNotice=new java.util.concurrent.ConcurrentHashMap<>();
    private BukkitTask mobTask,purgeTask;
    private dev.dyclaim.platform.RegionalMobSweep regionalMobs;
    private volatile long purgeGeneration;
    private Iterator<String> mobClaims=Collections.emptyIterator();
    private Iterator<Entity> mobEntities=Collections.emptyIterator();
    private ClaimData scanningClaim;
    private final ClaimFlight flight;
    private BukkitTask pendingStateSave;
    public FeatureManager(DyClaim plugin) {
        this.plugin=plugin;stateFile=plugin.getDataFolder().toPath().resolve("state.json");
        try{state=Files.exists(stateFile)?AtomicJson.read(stateFile,State.class):new State();}
        catch(IOException ex){throw new IllegalStateException("Invalid state data; writes disabled",ex);}
        if(state.version!=1||state.bans==null||state.warnings==null||state.languages==null||state.lastSeen==null)throw new IllegalStateException("Invalid state schema");
        for(var entry:state.bans.entrySet())if(entry.getKey()==null||entry.getValue()==null||entry.getValue()<0)throw new IllegalStateException("Invalid ban");
        for(var chain:state.warnings.values())if(chain==null||chain.times==null||chain.stage==null||chain.until<0)throw new IllegalStateException("Invalid warning");
        for(var seen:state.lastSeen.values())if(seen==null||seen.at<0)throw new IllegalStateException("Invalid activity record");
        // Gson creates ordinary collections when loading; restore the same concurrency contract as new state.
        state.lastSeen=new java.util.concurrent.ConcurrentHashMap<>(state.lastSeen);
        state.bans=new java.util.concurrent.ConcurrentHashMap<>(state.bans);
        state.languages=new java.util.concurrent.ConcurrentHashMap<>(state.languages);
        state.warnings.values().forEach(chain->chain.times=new java.util.concurrent.CopyOnWriteArrayList<>(chain.times));
        state.warnings=new java.util.concurrent.ConcurrentHashMap<>(state.warnings);
        // State files from 1.2.1 and older have no notice choices; nobody has turned notices off yet.
        Set<UUID> quiet=java.util.concurrent.ConcurrentHashMap.newKeySet();if(state.quietNotices!=null)state.quietNotices.stream().filter(Objects::nonNull).forEach(quiet::add);state.quietNotices=quiet;
        flight=new ClaimFlight(plugin);
        for(Player player:Bukkit.getOnlinePlayers())recordSeen(player);
        regionalEjection=new dev.dyclaim.platform.RegionalEjection(plugin,plugin.getPlatformTasks(),(world,x,z)->{
            if(!world.isChunkLoaded(x,z)||plugin.getClaimManager().isChunkClaimed(world.getName(),x,z))return null;
            Location loc=new Location(world,x*16+8.5,world.getHighestBlockYAt(x*16+8,z*16+8)+1,z*16+8.5);
            return TeleportManager.safe(loc)?loc:null;
        },this::entryBanned);
    }
    public void save(){try{AtomicJson.write(stateFile,state);}catch(IOException ex){plugin.getServer().getPluginManager().disablePlugin(plugin);throw new IllegalStateException("State write failed",ex);}}
    /**
     * Joins, quits and walking out of a claim only refresh activity records. They are written together a second
     * later and off the server thread; the file is serialized under the write lock, so the last write is the newest.
     */
    private synchronized void saveSoon(){
        if(pendingStateSave!=null)return;
        try{pendingStateSave=plugin.getPlatformTasks().globalLater(()->{
            synchronized(FeatureManager.this){pendingStateSave=null;}
            Runnable write=()->{try{AtomicJson.write(stateFile,state);}catch(IOException ex){
                plugin.getLogger().severe("State write failed: "+ex.getMessage());
                try{plugin.getPlatformTasks().globalNow(()->plugin.getServer().getPluginManager().disablePlugin(plugin));}catch(RuntimeException closed){}
            }};
            try{plugin.getPlatformTasks().async(write);}catch(RuntimeException closed){write.run();}
        },20);}
        catch(RuntimeException closed){pendingStateSave=null;save();}
    }
    public ClaimFlight flight(){return flight;}
    /** True when the player turned entry and exit notices off and the server still lets players choose. */
    public boolean noticesHidden(UUID uuid){return !state.quietNotices.isEmpty()&&state.quietNotices.contains(uuid)&&plugin.getAccessManager().settings().noticeToggle;}
    public String language(UUID uuid){return state.languages.get(uuid);}
    private long now(){return System.currentTimeMillis();}
    private boolean enabled(String key){return plugin.getConfigManager().values().getBoolean(key);}
    public boolean isClaimBanned(UUID uuid){Long expiry=state.bans.get(uuid);return enabled("admin.claim-bans.enabled")&&expiry!=null&&(expiry==0||expiry>now());}
    private void onPlayer(Player player,Runnable action){
        var tasks=plugin.getPlatformTasks();
        if(tasks.isRegionThreaded()&&!tasks.ownsEntity(player))tasks.playerLater(player,()->{if(player.isOnline())action.run();},1);
        else action.run();
    }
    public void send(Player p,String key){onPlayer(p,()->p.sendMessage(plugin.getMessageManager().getPrefixed(p,key)));}
    private void send(Player p,String key,Map<String,String> values){onPlayer(p,()->p.sendMessage(plugin.getMessageManager().getPrefixed(p,key,values)));}
    private void display(Player p,String key){p.sendMessage(plugin.getMessageManager().getMessage(p,key));}
    private void display(Player p,String key,Map<String,String> values){p.sendMessage(plugin.getMessageManager().getMessage(p,key,values));}
    private boolean permission(Player p,String node){if(p.hasPermission(node))return true;send(p,"no-permission");return false;}
    private ClaimData owned(Player p,boolean primary) {
        ClaimData claim=plugin.getClaimManager().getClaimAt(p.getLocation().getChunk());
        if(claim==null){send(p,"sell-not-claimed");return null;}
        boolean serverManager=!primary&&claim.isServerClaim()&&p.hasPermission("dyclaim.admin.serverclaims");
        if(!serverManager&&!(primary?claim.getOwnerUUID().equals(p.getUniqueId()):claim.canManage(p.getUniqueId()))){send(p,"sell-not-owner");return null;}
        if(plugin.getTransactionManager().isLocked(claim.getChunkKey())){send(p,"transaction-locked");return null;}
        return claim;
    }
    /**
     * Cancels confirmations and visitor warnings that refer to the claim's old state. The state file is written only when
     * a warning was actually dropped, and in the background: trust changes and every claim removed by a purge used to
     * rewrite state.json on the server thread even when nothing in it had changed.
     */
    public void invalidate(ClaimData claim) {
        plugin.getConfirmationManager().cancelClaim(claim.getChunkKey());
        if(state.warnings.isEmpty())return;
        String prefix=claim.getId()+":";
        if(state.warnings.keySet().removeIf(key->key.startsWith(prefix)))saveSoon();
    }
    public boolean handle(Player p,String[] args) {
        args=dev.dyclaim.util.CommandWords.normalize(args);
        if(args.length==0){requestClaim(p);return true;}
        String sub=args[0].toLowerCase(Locale.ROOT);
        try {
            switch(sub) {
                case "coowner","ortak" -> coowner(p,args);
                case "transfer","devret" -> transfer(p,args);
                case "market","pazar" -> market(p,args);
                case "auto","otomatik" -> auto(p,args);
                case "name","isim" -> name(p,args);
                case "message","mesaj" -> greeting(p,args);
                case "ban","yasakla" -> visitorBan(p,args);
                case "unban","yasakkaldir","yasakkaldır" -> visitorUnban(p,args);
                case "banlist","yasaklilar","yasaklılar" -> visitorBanList(p);
                case "setspawn","spawnayarla" -> spawn(p);
                case "trustperm","guvenizin","güvenizin" -> trustPermission(p,args);
                case "trust","guven","güven" -> {
                    if(args.length>=4||(args.length==3&&TrustGrant.RIGHTS.contains(args[2])))trustPermission(p,args);
                    else trust(p,args);
                }
                case "untrust","guvensil","güvensil" -> untrust(p,args);
                case "trustlist","guvenliste","güvenliste" -> trustList(p);
                case "trustall","guvenhepsi","güvenhepsi" -> trustAll(p,args,true);
                case "untrustall","guvensilhepsi","güvensilhepsi" -> trustAll(p,args,false);
                case "map","harita" -> map(p);
                case "villager","koylu","köylü" -> toggle(p,"villager-player-damage");
                case "doors","kapi","kapı" -> toggle(p,"visitor-doors");
                case "trapdoors","tuzakkapisi","tuzakkapısı" -> toggle(p,"visitor-trapdoors");
                case "containers","sandiklar","sandıklar" -> toggle(p,"visitor-containers");
                case "fire","ates","ateş" -> toggle(p,"fire-spread");
                case "entry","giris","giriş" -> toggle(p,"visitor-entry");
                case "fly","uc","uç" -> flight.command(p,args,this::send);
                case "notices","bildirim","bildirimler" -> notices(p,args);
                case "pvp" -> toggle(p,"pvp");
                case "explosion","patlama" -> {
                    if(args.length==1)toggle(p,"explosions");
                    else if(args.length==2&&args[1].equalsIgnoreCase("mob"))toggle(p,"mob-explosions");
                    else send(p,"invalid-input");
                }
                case "mob" -> toggle(p,"mob-spawning");
                case "mobexplosion","mobpatlama" -> {if(args.length==1)toggle(p,"mob-explosions");else send(p,"invalid-input");}
                case "warn","uyar" -> warn(p,args);
                case "lang","dil" -> language(p,args);
                case "tp","isinlan","ışınlan" -> teleport(p,args);
                case "info","bilgi" -> info(p);
                case "list","liste" -> list(p,args);
                case "admin" -> {return admin(p,args);}
                default -> {return false;}
            }
        } catch(IllegalArgumentException ex){send(p,"invalid-input");}
        return true;
    }
    public void requestClaim(Player player) {
        if(!permission(player,"dyclaim.claim"))return;
        Chunk chunk=player.getLocation().getChunk();
        ClaimData existing=plugin.getClaimManager().getClaimAt(chunk);
        if(existing!=null){if(existing.getOwnerUUID().equals(player.getUniqueId()))send(player,"claim-already-owned");else send(player,"claim-already-claimed",Map.of("{owner}",existing.getOwnerName()));return;}
        if(!eligibleNew(player,chunk,true))return;
        double price=plugin.getEconomyManager().isEnabled()?plugin.getAcquisitionRules().price(chunk.getWorld().getName()):0;
        boolean paid=plugin.getEconomyManager().isEnabled();
        send(player,paid?"claim-confirmation":"claim-free",Map.of("{price}",plugin.getEconomyManager().formatMoney(price)));
        Runnable execute=()->{
            if(!player.isOnline()||!player.hasPermission("dyclaim.claim")||paid!=plugin.getEconomyManager().isEnabled()
                    ||Double.compare(price,paid?plugin.getAcquisitionRules().price(chunk.getWorld().getName()):0)!=0){send(player,"operation-changed");return;}
            acquire(player,chunk,price,true);
        };
        if(enabled("confirmations.required.claim"))plugin.getConfirmationManager().addPending(player.getUniqueId(),ConfirmationManager.ActionType.CLAIM,plugin.getClaimManager().getChunkKey(chunk),uuid->execute.run(),uuid->send(player,"confirm-cancelled"));
        else execute.run();
    }
    private boolean eligibleNew(Player player,Chunk chunk,boolean notify) {
        String error=plugin.getAcquisitionRules().check(player,chunk,null,false);
        if(error==null&&plugin.getCooldownManager().hasCooldown(player.getUniqueId()))error="acquire-cooldown";
        if(error!=null){if(notify)send(player,error);return false;}
        double price=plugin.getEconomyManager().isEnabled()?plugin.getAcquisitionRules().price(chunk.getWorld().getName()):0;
        if(price>0&&!plugin.getEconomyManager().hasEnough(player,price)){if(notify)send(player,"claim-no-money",Map.of("{price}",plugin.getEconomyManager().formatMoney(price)));return false;}
        return true;
    }
    private boolean acquire(Player p,Chunk chunk,double price,boolean notify) {
        if(!eligibleNew(p,chunk,notify))return false;
        boolean success;
        try(var admission=plugin.getAcquisitionRules().reserve(p,chunk,null,false)){
            if(admission.rejection()!=null){if(notify)send(p,admission.rejection());return false;}
            success=plugin.getTransactionManager().execute(admission.transaction(),"claim",plugin.getClaimManager().getChunkKey(chunk),p.getUniqueId(),null,price,0,()->{
                if(!plugin.getClaimManager().claimChunk(p,chunk))throw new IllegalStateException("Chunk occupied");
            });
        }
        if(!success){send(p,"transaction-failed");return false;}
        plugin.getCooldownManager().setCooldown(p.getUniqueId());
        send(p,"claim-success",Map.of("{chunk}",chunk.getX()+", "+chunk.getZ()));
        if(enabled("visualization.show-after-claim")&&(!auto.contains(p.getUniqueId())||enabled("auto-claim.show-borders")))plugin.getChunkVisualizer().showChunkBorders(p,chunk);
        return true;
    }
    private void toggle(Player p,String key) {
        if(!permission(p,"dyclaim.settings"))return;
        ClaimData c=owned(p,false);if(c==null)return;
        ProtectionPolicy.Value value=plugin.getAccessManager().policy(c,key);
        if(value.locked()){send(p,"setting-locked");return;}
        c.setChoice(key,!value.enabled());plugin.getClaimManager().saveAll();
        send(p,"setting-updated",Map.of("{setting}",plugin.getMessageManager().getMessage(p,"setting-"+key),"{value}",plugin.getMessageManager().getMessage(p,!value.enabled()?"state-enabled":"state-disabled")));
    }
    private UUID known(String name) {
        Player online=Bukkit.getPlayerExact(name);if(online!=null)return online.getUniqueId();
        for(OfflinePlayer offline:Bukkit.getOfflinePlayers())if(name.equalsIgnoreCase(offline.getName()))return offline.getUniqueId();
        return null;
    }
    private long duration(String input,boolean unlimited) {
        return Rules.expiry(input,now(),unlimited?Long.MAX_VALUE:plugin.getConfigManager().values().getLong("trust.maximum-duration-days")*86_400_000L,true);
    }
    private void trust(Player p,String[] args) {
        if(!permission(p,"dyclaim.trust"))return;
        ClaimData c=owned(p,false);if(c==null)return;
        if(args.length<2){send(p,"trust-usage");return;}
        long expiry=args.length>=3?duration(args[2],false):0;
        if(expiry!=0&&!enabled("trust.temporary-enabled")){send(p,"feature-disabled");return;}
        if(args[1].startsWith("clan:")) {
            String clan=plugin.getClanTrustManager().resolve(args[1].substring(5));
            if(clan==null){send(p,"clan-unavailable");return;}
            c.grantClan(clan,expiry);
        }else if(args[1].toLowerCase(Locale.ROOT).startsWith("group:")) {
            String group=GroupTrust.name(args[1].substring(6));
            if(group==null||!enabled("integrations.permission-groups.enabled")){send(p,"group-unavailable");return;}
            c.grantClan(GroupTrust.KEY+group,expiry);
        }else {
            UUID target=known(args[1]);if(target==null){send(p,"admin-player-not-found");return;}
            if(c.canManage(target)){send(p,"trust-self");return;}
            if(c.isVisitorBanned(target))c.unbanVisitor(target);
            c.grant(target,expiry);dev.dyclaim.api.ApiEvents.trust(plugin,c,target,true);
        }
        invalidate(c);plugin.getClaimManager().saveAll();send(p,"trust-added",Map.of("{player}",args[1]));
    }
    private void untrust(Player p,String[] args) {
        if(!permission(p,"dyclaim.trust"))return;ClaimData c=owned(p,false);if(c==null)return;
        if(args.length<2){send(p,"untrust-usage");return;}
        boolean removed;
        if(args[1].startsWith("clan:")){String id=plugin.getClanTrustManager().resolve(args[1].substring(5));removed=c.removeClan(id);}
        else if(args[1].toLowerCase(Locale.ROOT).startsWith("group:")){String group=GroupTrust.name(args[1].substring(6));removed=group!=null&&c.removeClan(GroupTrust.KEY+group);}
        else {UUID target=known(args[1]);removed=target!=null&&c.removeTrusted(target);if(removed)dev.dyclaim.api.ApiEvents.trust(plugin,c,target,false);}
        if(!removed){send(p,"trust-not-found",Map.of("{player}",args[1]));return;}
        c.touch();invalidate(c);plugin.getClaimManager().saveAll();send(p,"trust-removed",Map.of("{player}",args[1]));
    }
    /**
     * /claim trustall and /claim untrustall: the same grant or removal as /claim trust and /claim untrust, applied to every
     * claim the player manages. Claims with an unfinished payment and claims the target already manages are skipped.
     */
    private void trustAll(Player p,String[] args,boolean add) {
        if(!permission(p,"dyclaim.trust"))return;
        if(!enabled("trust.all-claims-command")){send(p,"feature-disabled");return;}
        if(add?(args.length<2||args.length>3):args.length!=2){send(p,add?"trust-all-usage":"untrust-all-usage");return;}
        long expiry=add&&args.length==3?duration(args[2],false):0;
        if(expiry!=0&&!enabled("trust.temporary-enabled")){send(p,"feature-disabled");return;}
        UUID target=known(args[1]);if(target==null){send(p,"admin-player-not-found");return;}
        if(target.equals(p.getUniqueId())){send(p,"trust-self");return;}
        int changed=0;
        for(ClaimData c:plugin.getClaimManager().getPlayerClaims(p.getUniqueId())){
            if(!c.canManage(p.getUniqueId())||c.canManage(target)||plugin.getTransactionManager().isLocked(c.getChunkKey()))continue;
            if(add){
                if(c.isVisitorBanned(target))c.unbanVisitor(target);
                c.grant(target,expiry);dev.dyclaim.api.ApiEvents.trust(plugin,c,target,true);
            }else{
                if(!c.removeTrusted(target))continue;
                c.touch();dev.dyclaim.api.ApiEvents.trust(plugin,c,target,false);
            }
            invalidate(c);changed++;
        }
        if(changed==0){send(p,add?"trust-all-none":"trust-not-found",Map.of("{player}",args[1]));return;}
        plugin.getClaimManager().saveAll();
        send(p,add?"trust-all-added":"trust-all-removed",Map.of("{player}",args[1],"{count}",String.valueOf(changed)));
    }
    /**
     * /claim map: the chunks around the player as coloured squares, north at the top. It only reads the claim index, so
     * it loads no chunk and is safe on any thread. Columns cover twice the radius because chat squares are narrow.
     */
    private void map(Player p) {
        if(!permission(p,"dyclaim.map"))return;
        if(!enabled("claim-map.enabled")){send(p,"feature-disabled");return;}
        int radius=Math.max(1,Math.min(10,plugin.getConfigManager().values().getInt("claim-map.radius",4)));
        MessageManager msg=plugin.getMessageManager();
        Location at=p.getLocation();String world=at.getWorld().getName();int cx=at.getBlockX()>>4,cz=at.getBlockZ()>>4;UUID self=p.getUniqueId();
        String you=msg.getMessage(p,"map-symbol-you"),own=msg.getMessage(p,"map-symbol-own"),trusted=msg.getMessage(p,"map-symbol-trusted"),
                other=msg.getMessage(p,"map-symbol-other"),server=msg.getMessage(p,"map-symbol-server"),sale=msg.getMessage(p,"map-symbol-sale"),wild=msg.getMessage(p,"map-symbol-wild");
        p.sendMessage(msg.getMessage(p,"map-header",Map.of("{prefix}",msg.getPrefix(),"{world}",world,"{x}",String.valueOf(cx),"{z}",String.valueOf(cz))));
        for(int dz=-radius;dz<=radius;dz++){
            StringBuilder row=new StringBuilder();
            for(int dx=-2*radius;dx<=2*radius;dx++){
                ClaimData c=plugin.getClaimManager().getClaimAt(world,cx+dx,cz+dz);
                row.append(dx==0&&dz==0?you:c==null?wild:c.canManage(self)?own:c.isServerClaim()?server:c.getMarketPrice()!=null?sale:c.allows(self,"build")?trusted:other);
            }
            p.sendMessage(row.toString());
        }
        ClaimData here=plugin.getClaimManager().getClaimAt(world,cx,cz);
        if(here!=null)display(p,"map-here",Map.of("{owner}",here.getOwnerName(),"{name}",here.getName()==null?here.getChunkDisplay():here.getName()));
        display(p,"map-legend");
    }
    private void trustPermission(Player p,String[] args) {
        if(!permission(p,"dyclaim.trust"))return;
        if(!enabled("trust.granular-permissions-enabled")){send(p,"feature-disabled");return;}
        ClaimData c=owned(p,false);if(c==null)return;
        if(args.length!=4||!TrustGrant.RIGHTS.contains(args[2])||!Set.of("allow","deny").contains(args[3])){send(p,"trustperm-usage");return;}
        UUID uuid=known(args[1]);TrustGrant grant=c.getTrustGrants().get(uuid);
        if(grant==null||!(grant.expiresAt==0||grant.expiresAt>now())){send(p,"trust-not-found",Map.of("{player}",args[1]));return;}
        if(!c.changeTrustPermission(uuid,args[2],args[3].equals("allow"))){send(p,"trust-not-found",Map.of("{player}",args[1]));return;}
        invalidate(c);plugin.getClaimManager().saveAll();send(p,"operation-success");
    }
    private void trustList(Player p) {
        if(!permission(p,"dyclaim.trust"))return;ClaimData c=owned(p,false);if(c==null)return;
        ClaimData view=c.snapshot();
        display(p,"trust-list-header");int count=0;
        for(var entry:view.getTrustGrants().entrySet()) {
            if(entry.getValue().expiresAt!=0&&entry.getValue().expiresAt<=now())continue;
            if(count++>=20)break;
            String name=Bukkit.getOfflinePlayer(entry.getKey()).getName();
            display(p,"trust-list-entry",Map.of("{player}",name==null?entry.getKey().toString():name));
            if(entry.getValue().expiresAt!=0||!entry.getValue().permissions.containsAll(TrustGrant.RIGHTS))
                display(p,"trust-list-details",Map.of("{rights}",String.join(", ",entry.getValue().permissions.stream().sorted().map(right->dev.dyclaim.util.CommandWords.display(right,"tr".equals(plugin.getMessageManager().getPreferredLanguage(p)))).toList()),"{expiry}",entry.getValue().expiresAt==0?dev.dyclaim.util.CommandWords.display("permanent","tr".equals(plugin.getMessageManager().getPreferredLanguage(p))):displayDate(entry.getValue().expiresAt)));
        }
        for(String clan:view.getClanGrants().keySet()){
            if(count++>=20)break;
            if(clan.startsWith(GroupTrust.KEY))display(p,"trust-list-group",Map.of("{group}",clan.substring(GroupTrust.KEY.length())));
            else display(p,"trust-list-clan",Map.of("{clan}",clan));
        }
        if(count==0)display(p,"trust-list-empty");
    }
    private boolean unchanged(ClaimData c,UUID id,long revision,UUID owner) {
        return sameSnapshot(c,id,revision,owner)&&!plugin.getTransactionManager().isLocked(c.getChunkKey());
    }
    private boolean sameSnapshot(ClaimData c,UUID id,long revision,UUID owner){
        ClaimData view=c.snapshot();
        return plugin.getClaimManager().getByKey(c.getChunkKey())==c&&view.getId().equals(id)&&view.getRevision()==revision&&view.getOwnerUUID().equals(owner);
    }
    private void coowner(Player p,String[] args) {
        if(!permission(p,"dyclaim.coowner"))return;if(!enabled("ownership.coowner-enabled")){send(p,"feature-disabled");return;}
        ClaimData c=owned(p,true);if(c==null)return;
        if(args.length<2){send(p,"coowner-usage");return;}
        if(args[1].equals("remove")) {
            if(!plugin.getClaimManager().changeCoowner(c,null,p.getUniqueId(),c.getRevision())){send(p,"operation-changed");return;}
            invalidate(c);plugin.getClaimManager().saveAll();send(p,"operation-success");return;
        }
        if(args.length!=3||!args[1].equals("add")){send(p,"coowner-usage");return;}
        Player target=Bukkit.getPlayerExact(args[2]);
        if(target==null||target==p){send(p,"admin-player-not-found");return;}
        if(c.getCoowner()!=null){send(p,"coowner-full");return;}
        UUID owner=c.getOwnerUUID(),id=c.getId();long revision=c.getRevision();
        String error=plugin.getAcquisitionRules().check(target,p.getLocation().getChunk(),c,true);
        if(error!=null){send(p,error);return;}
        send(target,"coowner-offer",Map.of("{owner}",p.getName(),"{chunk}",c.getChunkKey()));
        plugin.getConfirmationManager().addPending(target.getUniqueId(),ConfirmationManager.ActionType.COOWNER,c.getChunkKey(),uuid->{
            if(plugin.getPlatformTasks().isRegionThreaded()){acceptRegionalOwnership(p,target,c,true,id,revision,owner);return;}
            if(!p.isOnline()||!target.isOnline()||!p.hasPermission("dyclaim.coowner")||!enabled("ownership.coowner-enabled")||!unchanged(c,id,revision,owner)){send(target,"operation-changed");return;}
            World world=Bukkit.getWorld(c.getWorld());if(world==null){send(target,"operation-changed");return;}
            try(var admission=plugin.getAcquisitionRules().reserve(target,world.getChunkAt(c.getChunkX(),c.getChunkZ()),c,true)){
                if(admission.rejection()!=null){send(target,admission.rejection());return;}
                if(!sameSnapshot(c,id,revision,owner)){send(target,"operation-changed");return;}
                if(!plugin.getTransactionManager().execute(admission.transaction(),"coowner",c.getChunkKey(),null,null,0,0,()->{
                    if(!plugin.getClaimManager().changeCoowner(c,target.getUniqueId(),owner,revision))throw new IllegalStateException("Coowner claim changed");
                    invalidate(c);
                })){send(target,"transaction-failed");return;}
            }
            send(target,"operation-success");send(p,"operation-success");
        },uuid->send(target,"confirm-cancelled"));send(p,"offer-sent");
    }
    private void transfer(Player p,String[] args) {
        if(!permission(p,"dyclaim.transfer"))return;if(!enabled("ownership.transfer-enabled")){send(p,"feature-disabled");return;}
        ClaimData c=owned(p,true);if(c==null)return;
        if(args.length!=2){send(p,"transfer-usage");return;}
        Player target=Bukkit.getPlayerExact(args[1]);if(target==null||target==p){send(p,"admin-player-not-found");return;}
        if(c.getMarketPrice()!=null){send(p,"cancel-market-first");return;}
        String error=plugin.getAcquisitionRules().check(target,p.getLocation().getChunk(),c,false);if(error!=null){send(p,error);return;}
        UUID owner=c.getOwnerUUID(),id=c.getId();long revision=c.getRevision();
        send(target,"transfer-offer",Map.of("{owner}",p.getName(),"{chunk}",c.getChunkKey()));
        // Recipient consent is mandatory even when clickable buttons are hidden.
        plugin.getConfirmationManager().addPending(target.getUniqueId(),ConfirmationManager.ActionType.TRANSFER,c.getChunkKey(),uuid->{
            if(plugin.getPlatformTasks().isRegionThreaded()){acceptRegionalOwnership(p,target,c,false,id,revision,owner);return;}
            if(!p.isOnline()||!target.isOnline()||!p.hasPermission("dyclaim.transfer")||!enabled("ownership.transfer-enabled")||!unchanged(c,id,revision,owner)){send(target,"operation-changed");return;}
            World world=Bukkit.getWorld(c.getWorld());if(world==null){send(target,"operation-changed");return;}
            try(var admission=plugin.getAcquisitionRules().reserve(target,world.getChunkAt(c.getChunkX(),c.getChunkZ()),c,false)){
                if(admission.rejection()!=null){send(target,admission.rejection());return;}
                if(!sameSnapshot(c,id,revision,owner)){send(target,"operation-changed");return;}
                if(!plugin.getTransactionManager().execute(admission.transaction(),"transfer",c.getChunkKey(),null,null,0,0,()->plugin.getClaimManager().transfer(c,target))){send(target,"transaction-failed");return;}
            }
            send(target,"operation-success");send(p,"operation-success");
        },uuid->send(target,"confirm-cancelled"));send(p,"offer-sent");
    }
    /** Consent arrives on the recipient; source permissions and claim hooks have different owners. */
    private void acceptRegionalOwnership(Player source,Player target,ClaimData claim,boolean coowner,UUID id,long revision,UUID owner){
        if(!target.isOnline()){return;}
        UUID recipient=target.getUniqueId();long generation=purgeGeneration;
        String permission=coowner?"dyclaim.coowner":"dyclaim.transfer",setting=coowner?"ownership.coowner-enabled":"ownership.transfer-enabled";
        var tasks=plugin.getPlatformTasks();
        tasks.playerLater(source,()->{
            if(generation!=purgeGeneration||!source.isOnline()||!source.hasPermission(permission)||!enabled(setting)||!unchanged(claim,id,revision,owner)){send(target,"operation-changed");return;}
            World world=Bukkit.getWorld(claim.getWorld());if(world==null){send(target,"operation-changed");return;}
            tasks.regionLater(world,claim.getChunkX(),claim.getChunkZ(),()->{
                if(generation!=purgeGeneration||!enabled(setting)||plugin.getServer().getPlayer(recipient)!=target||!unchanged(claim,id,revision,owner)){send(target,"operation-changed");return;}
                try(var admission=plugin.getAcquisitionRules().reserve(target,world.getChunkAt(claim.getChunkX(),claim.getChunkZ()),claim,coowner)){
                    if(admission.rejection()!=null){send(target,admission.rejection());return;}
                    if(!sameSnapshot(claim,id,revision,owner)){send(target,"operation-changed");return;}
                    boolean committed=plugin.getTransactionManager().execute(admission.transaction(),coowner?"coowner":"transfer",claim.getChunkKey(),null,null,0,0,()->{
                        if(coowner){
                            if(!plugin.getClaimManager().changeCoowner(claim,recipient,owner,revision))throw new IllegalStateException("Coowner claim changed");
                            invalidate(claim);
                        }else plugin.getClaimManager().transfer(claim,target);
                    });
                    if(!committed){send(target,"transaction-failed");return;}
                }
                send(target,"operation-success");send(source,"operation-success");
            },1);
        },1);
    }
    private void market(Player p,String[] args) {
        if(!permission(p,"dyclaim.market"))return;if(!enabled("market.enabled")){send(p,"feature-disabled");return;}
        if(!plugin.getEconomyManager().isEnabled()){send(p,"economy-required");return;}
        if(args.length<2){send(p,"market-usage");return;}
        if(args[1].equals("list")||args[1].equals("cancel")) {
            ClaimData c=owned(p,true);if(c==null)return;
            if(args[1].equals("cancel"))c.setMarketPrice(null);
            else {if(args.length!=3){send(p,"market-usage");return;}c.setMarketPrice(Rules.marketPrice(args[2],plugin.getConfigManager().values().getDouble("market.minimum-price"),plugin.getConfigManager().values().getDouble("market.maximum-price")));}
            invalidate(c);plugin.getClaimManager().saveAllSync();send(p,"operation-success");return;
        }
        if(!args[1].equals("buy")){send(p,"market-usage");return;}
        ClaimData c=plugin.getClaimManager().getClaimAt(p.getLocation().getChunk());
        if(c==null||c.getMarketPrice()==null||c.getOwnerUUID().equals(p.getUniqueId())){send(p,"market-unavailable");return;}
        String error=plugin.getAcquisitionRules().check(p,p.getLocation().getChunk(),c,false);if(error!=null){send(p,error);return;}
        double price=c.getMarketPrice(),tax=plugin.getConfigManager().values().getDouble("market.tax-percent");
        double income=Rules.money(price-Rules.money(price*tax/100));
        UUID owner=c.getOwnerUUID(),id=c.getId();long revision=c.getRevision();
        send(p,"market-confirm",Map.of("{price}",plugin.getEconomyManager().formatMoney(price),"{income}",plugin.getEconomyManager().formatMoney(income),"{chunk}",c.getChunkKey()));
        Runnable buy=()->{
            if(!p.isOnline()||!p.hasPermission("dyclaim.market")||!enabled("market.enabled")||!plugin.getEconomyManager().isEnabled()||!unchanged(c,id,revision,owner)
                    ||Double.compare(tax,plugin.getConfigManager().values().getDouble("market.tax-percent"))!=0){send(p,"operation-changed");return;}
            World world=Bukkit.getWorld(c.getWorld());if(world==null){send(p,"operation-changed");return;}
            long generation=purgeGeneration;
            Runnable purchase=()->purchaseClaim(p,c,id,revision,owner,price,income,tax,generation,world);
            if(plugin.getPlatformTasks().isRegionThreaded())plugin.getPlatformTasks().regionLater(world,c.getChunkX(),c.getChunkZ(),purchase,1);
            else purchase.run();
        };
        if(enabled("confirmations.required.market-purchase"))plugin.getConfirmationManager().addPending(p.getUniqueId(),ConfirmationManager.ActionType.MARKET,c.getChunkKey(),uuid->buy.run(),uuid->send(p,"confirm-cancelled"));else buy.run();
    }
    private void purchaseClaim(Player player,ClaimData claim,UUID id,long revision,UUID owner,double price,double income,double tax,long generation,World world){
        if(generation!=purgeGeneration||plugin.getServer().getPlayer(player.getUniqueId())!=player||!enabled("market.enabled")||!plugin.getEconomyManager().isEnabled()
                ||!unchanged(claim,id,revision,owner)||Double.compare(tax,plugin.getConfigManager().values().getDouble("market.tax-percent"))!=0){send(player,"operation-changed");return;}
        try(var admission=plugin.getAcquisitionRules().reserve(player,world.getChunkAt(claim.getChunkX(),claim.getChunkZ()),claim,false)){
            if(admission.rejection()!=null){send(player,admission.rejection());return;}
            if(!sameSnapshot(claim,id,revision,owner)){send(player,"operation-changed");return;}
            if(!plugin.getEconomyManager().hasEnough(player,price)){send(player,"claim-no-money",Map.of("{price}",plugin.getEconomyManager().formatMoney(price)));return;}
            if(plugin.getTransactionManager().execute(admission.transaction(),"market",claim.getChunkKey(),player.getUniqueId(),owner,price,income,()->plugin.getClaimManager().transfer(claim,player))){
                send(player,"operation-success");Player seller=Bukkit.getPlayer(owner);if(seller!=null)send(seller,"operation-success");
            }else send(player,"transaction-failed");
        }
    }
    private void auto(Player p,String[] args) {
        if(!permission(p,"dyclaim.auto"))return;
        boolean turnOn=args.length==1?!auto.contains(p.getUniqueId()):parseToggle(args[1]);
        if(turnOn&&(!enabled("auto-claim.enabled")||(enabled("auto-claim.require-economy")&&!plugin.getEconomyManager().isEnabled())
                ||(!enabled("auto-claim.allow-zero-price")&&(!plugin.getEconomyManager().isEnabled()||plugin.getAcquisitionRules().price(p.getWorld().getName())==0)))){send(p,"auto-unavailable");return;}
        if(turnOn)auto.add(p.getUniqueId());else auto.remove(p.getUniqueId());send(p,turnOn?"auto-enabled":"auto-disabled");
    }
    private void notices(Player p,String[] args) {
        if(!enabled("notification.player-toggle")){send(p,"feature-disabled");return;}
        if(args.length>2){send(p,"notices-usage");return;}
        boolean show=args.length==1?state.quietNotices.contains(p.getUniqueId()):parseToggle(args[1]);
        if(show)state.quietNotices.remove(p.getUniqueId());else state.quietNotices.add(p.getUniqueId());
        save();send(p,show?"notices-enabled":"notices-disabled");
    }
    static boolean parseToggle(String value){return switch(value.toLowerCase(Locale.ROOT)){case "on","enable","ac","aç"->true;case "off","disable","kapat"->false;default->throw new IllegalArgumentException("toggle");};}
    private void name(Player p,String[] args) {
        if(!permission(p,"dyclaim.name"))return;ClaimData c=owned(p,false);if(c==null)return;
        String text=String.join(" ",Arrays.copyOfRange(args,1,args.length)).trim();
        if(text.isBlank()||text.length()>plugin.getConfigManager().values().getInt("names.maximum-length")||text.matches("[0-9]+")||text.contains("&")||text.contains("§")||text.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("name");
        if(plugin.getClaimManager().getPlayerClaims(c.getOwnerUUID()).stream().anyMatch(other->other!=c&&text.equalsIgnoreCase(other.getName()))){send(p,"name-duplicate");return;}
        c.setName(text);plugin.getClaimManager().saveAll();send(p,"operation-success");
    }
    private void greeting(Player p,String[] args) {
        if(!permission(p,"dyclaim.message"))return;
        if(!enabled("claim-messages.enabled")){send(p,"feature-disabled");return;}
        ClaimData c=owned(p,false);if(c==null)return;
        if(args.length<2){send(p,"message-usage");return;}
        if(args.length==2&&Set.of("clear","temizle","sil").contains(args[1].toLowerCase(Locale.ROOT))){c.setGreeting(null);plugin.getClaimManager().saveAll();send(p,"message-cleared");return;}
        String text=String.join(" ",Arrays.copyOfRange(args,1,args.length)).trim();
        int max=plugin.getConfigManager().values().getInt("claim-messages.maximum-length",64);
        boolean colors=enabled("claim-messages.allow-colors");
        if(text.isBlank()||text.length()>max||text.contains("§")||(!colors&&text.contains("&"))||text.chars().anyMatch(Character::isISOControl)){send(p,"message-invalid",Map.of("{max}",String.valueOf(max)));return;}
        c.setGreeting(text);plugin.getClaimManager().saveAll();send(p,"message-set");
    }
    /** Owner-managed bans; ejection reuses the warning system's safe exit search. */
    private void visitorBan(Player p,String[] args) {
        if(!permission(p,"dyclaim.ban"))return;
        if(!enabled("claim-entry-bans.enabled")){send(p,"feature-disabled");return;}
        ClaimData c=owned(p,false);if(c==null)return;
        if(args.length<2||args.length>3){send(p,"visitor-ban-usage");return;}
        UUID target=known(args[1]);if(target==null){send(p,"admin-player-not-found");return;}
        if(target.equals(p.getUniqueId())||c.canManage(target)){send(p,"visitor-ban-self");return;}
        Player online=Bukkit.getPlayer(target);
        if(online!=null&&(online.hasPermission("dyclaim.ban.exempt")||online.hasPermission("dyclaim.admin"))){send(p,"visitor-ban-exempt");return;}
        // Only bans that are still running count toward the limit; expired temporary bans used to fill it for good.
        if(!c.isVisitorBanned(target)&&c.activeVisitorBans()>=plugin.getConfigManager().values().getInt("claim-entry-bans.maximum-per-claim",50)){send(p,"visitor-ban-full");return;}
        long expiry=args.length==3?duration(args[2],false):0;
        boolean wasTrusted=c.isTrusted(target);
        c.removeTrusted(target);c.banVisitor(target,expiry);invalidate(c);plugin.getClaimManager().saveAll();
        if(wasTrusted)dev.dyclaim.api.ApiEvents.trust(plugin,c,target,false);
        send(p,"visitor-banned",Map.of("{player}",args[1]));
        if(online!=null){
            ClaimData banned=c;
            onPlayer(online,()->{if(claimAt(online.getLocation())==banned&&entryBanned(online,banned)){send(online,"visitor-ban-received",Map.of("{owner}",banned.getOwnerName()));eject(online,banned);}});
        }
    }
    private void visitorUnban(Player p,String[] args) {
        if(!permission(p,"dyclaim.ban"))return;
        if(!enabled("claim-entry-bans.enabled")){send(p,"feature-disabled");return;}
        ClaimData c=owned(p,false);if(c==null)return;
        if(args.length!=2){send(p,"visitor-unban-usage");return;}
        UUID target=known(args[1]);
        if(target==null||!c.unbanVisitor(target)){send(p,"visitor-ban-not-found",Map.of("{player}",args[1]));return;}
        plugin.getClaimManager().saveAll();send(p,"visitor-unbanned",Map.of("{player}",args[1]));
    }
    private void visitorBanList(Player p) {
        if(!permission(p,"dyclaim.ban"))return;
        if(!enabled("claim-entry-bans.enabled")){send(p,"feature-disabled");return;}
        ClaimData c=owned(p,false);if(c==null)return;
        long now=now();boolean tr="tr".equals(plugin.getMessageManager().getPreferredLanguage(p));
        var bans=new TreeMap<String,Long>(String.CASE_INSENSITIVE_ORDER);
        c.getVisitorBans().forEach((uuid,expiry)->{if(expiry==0||expiry>now)bans.put(ClaimImporter.nameOf(uuid,null),expiry);});
        if(bans.isEmpty()){display(p,"visitor-ban-list-empty");return;}
        display(p,"visitor-ban-list-header");
        bans.forEach((name,expiry)->display(p,"visitor-ban-list-entry",Map.of("{player}",name,"{expiry}",expiry==0?dev.dyclaim.util.CommandWords.display("permanent",tr):displayDate(expiry))));
    }
    private void spawn(Player p) {
        if(!permission(p,"dyclaim.setspawn"))return;ClaimData c=owned(p,false);if(c==null)return;
        Location l=p.getLocation();if(!TeleportManager.safe(l)){send(p,"tp-unsafe");return;}
        c.setSpawn(l.getX(),l.getY(),l.getZ(),l.getYaw(),l.getPitch());plugin.getClaimManager().saveAll();send(p,"operation-success");
    }
    private void teleport(Player p,String[] args) {
        if(!permission(p,"dyclaim.teleport"))return;
        List<ClaimData> claims=plugin.getClaimManager().getPlayerClaims(p.getUniqueId());if(claims.isEmpty()){send(p,"tp-no-claims");return;}
        if(args.length<2){send(p,"tp-usage",Map.of("{max}",String.valueOf(claims.size())));return;}
        ClaimData destination=null;String selector=String.join(" ",Arrays.copyOfRange(args,1,args.length));
        try{int index=Integer.parseInt(selector)-1;if(index>=0&&index<claims.size())destination=claims.get(index);}catch(NumberFormatException ignored){for(ClaimData c:claims)if(selector.equalsIgnoreCase(c.getName()))destination=c;}
        if(destination==null){send(p,"tp-invalid-number");return;}plugin.getTeleportManager().startTeleport(p,destination);
    }
    private void info(Player p) {
        if(!permission(p,"dyclaim.info"))return;ClaimData c=plugin.getClaimManager().getClaimAt(p.getLocation().getChunk());if(c==null){display(p,"info-not-claimed");return;}
        p.sendMessage(plugin.getMessageManager().getMessage(p,"info-header",Map.of("{prefix}",plugin.getMessageManager().getPrefix())));
        display(p,"info-owner",Map.of("{owner}",c.getOwnerName()));
        display(p,"info-chunk",Map.of("{chunk}",c.getChunkDisplay()));
        display(p,"info-world",Map.of("{world}",c.getWorld()));
        display(p,"info-date",Map.of("{date}",displayDate(c.getClaimedAt())));
        if(c.getName()!=null)display(p,"info-name",Map.of("{name}",c.getName()));
        if(c.getGreeting()!=null&&enabled("claim-messages.enabled"))display(p,"info-greeting",Map.of("{message}",enabled("claim-messages.allow-colors")?MessageManager.colorize(c.getGreeting()):c.getGreeting().replace("&","")));
        if(c.getCoowner()!=null)display(p,"claim-coowner",Map.of("{player}",Objects.toString(Bukkit.getOfflinePlayer(c.getCoowner()).getName(),c.getCoowner().toString())));
        for(String key:List.of("pvp","explosions","mob-explosions","mob-spawning","villager-player-damage","visitor-doors","visitor-trapdoors","visitor-containers","fire-spread","visitor-entry")) {
            var value=plugin.getAccessManager().policy(c,key);
            String status=plugin.getMessageManager().getMessage(p,value.enabled()?"state-enabled":"state-disabled");
            String legacy=switch(key){case "pvp"->"info-pvp";case "explosions"->"info-explosion";case "mob-spawning"->"info-mob";default->null;};
            if(legacy!=null)display(p,legacy,Map.of("{status}",status));
            else display(p,"info-setting",Map.of("{setting}",plugin.getMessageManager().getMessage(p,"setting-"+key),"{status}",status));
            if(value.locked())display(p,"info-setting-locked",Map.of("{setting}",plugin.getMessageManager().getMessage(p,"setting-"+key)));
        }
        if(c.getMarketPrice()!=null)display(p,"claim-market",Map.of("{price}",plugin.getEconomyManager().formatMoney(c.getMarketPrice())));
        if(c.canManage(p.getUniqueId())||p.hasPermission("dyclaim.admin")){
            display(p,"info-trusted",Map.of("{trusted}",String.valueOf(c.snapshot().getTrustGrants().values().stream().filter(grant->grant.expiresAt==0||grant.expiresAt>now()).count())));
            if(c.hasSpawn())display(p,"info-custom-spawn");
            if(enabled("claim-entry-bans.enabled")){long bans=c.snapshot().getVisitorBans().values().stream().filter(e->e==0||e>now()).count();if(bans>0)display(p,"info-visitor-bans",Map.of("{count}",String.valueOf(bans)));}
        }
        var view=c.snapshot();
        String role=view.getOwnerUUID().equals(p.getUniqueId())?"owner":p.getUniqueId().equals(view.getCoowner())?"coowner":plugin.getAccessManager().bypass(p)?"bypass":"visitor";
        var grant=view.getTrustGrants().get(p.getUniqueId());
        if(role.equals("visitor")&&grant!=null&&grant.allowsExpiry(now()))role="trusted";
        boolean tr="tr".equals(plugin.getMessageManager().getPreferredLanguage(p));
        String rights=dev.dyclaim.model.TrustGrant.RIGHTS.stream().sorted().filter(right->plugin.getAccessManager().allows(p,c,right))
                .map(right->dev.dyclaim.util.CommandWords.display(right,tr)).collect(java.util.stream.Collectors.joining(", "));
        display(p,"info-access",Map.of("{role}",plugin.getMessageManager().getMessage(p,"access-role-"+role),"{rights}",rights.isEmpty()?plugin.getMessageManager().getMessage(p,"access-none"):rights));
        if(role.equals("trusted")&&grant.expiresAt>now()){
            long seconds=Math.max(1,(grant.expiresAt-now()+999)/1000);
            String remaining=seconds>=86400?(seconds/86400)+"d "+((seconds%86400)/3600)+"h":seconds>=3600?(seconds/3600)+"h "+((seconds%3600)/60)+"m":seconds>=60?(seconds/60)+"m "+(seconds%60)+"s":seconds+"s";
            display(p,"info-access-expiry",Map.of("{remaining}",remaining));
        }
        p.sendMessage(plugin.getMessageManager().getMessage(p,"info-footer"));
    }
    private String displayDate(long timestamp){return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(timestamp));}
    private void list(Player p,String[] args) {
        if(!permission(p,"dyclaim.list"))return;
        List<ClaimData> claims=plugin.getClaimManager().getPlayerClaims(p.getUniqueId());
        var query=dev.dyclaim.util.ClaimListQuery.parse(args);var rows=query.select(claims);int page=query.page();
        if(page>Math.max(1,(rows.size()+9)/10))throw new IllegalArgumentException("page");
        if(rows.isEmpty()){display(p,claims.isEmpty()?"list-empty":"list-no-matches");return;}
        p.sendMessage(plugin.getMessageManager().getMessage(p,"list-header",Map.of("{prefix}",plugin.getMessageManager().getPrefix())));
        if(rows.size()>10)display(p,"list-page",Map.of("{page}",String.valueOf(page),"{pages}",String.valueOf((rows.size()+9)/10)));
        if(args.length>2||args.length==2&&!args[1].matches("\\d+"))display(p,"list-filtered",Map.of("{count}",String.valueOf(rows.size()),"{total}",String.valueOf(claims.size())));
        for(int i=(page-1)*10;i<Math.min(page*10,rows.size());i++){
            ClaimData c=rows.get(i).claim();
            Map<String,String> row=new HashMap<>(Map.of("{number}",String.valueOf(rows.get(i).number()),"{world}",c.getWorld(),"{x}",String.valueOf(c.getChunkX()),"{z}",String.valueOf(c.getChunkZ()),"{date}",displayDate(c.getClaimedAt()),"{chunk}",c.getChunkKey()));
            if(c.getName()!=null){row.put("{name}",c.getName());display(p,"list-named-entry",row);}else display(p,"list-entry",row);
        }
        int limit=plugin.getAcquisitionRules().limit(p);display(p,"list-footer",Map.of("{count}",String.valueOf(claims.size()),"{max}",limit==Integer.MAX_VALUE?"∞":String.valueOf(limit)));
        if(limit!=Integer.MAX_VALUE&&enabled("claim.playtime-bonus.enabled")){
            var bonus=plugin.getAcquisitionRules().playtimeBonus(p);
            display(p,bonus.maxed()?"list-playtime-bonus-max":"list-playtime-bonus",Map.of("{bonus}",String.valueOf(bonus.claims()),"{hours}",String.valueOf(bonus.hoursToNext())));
        }
    }
    private void language(Player p,String[] args){if(args.length!=2||!("auto".equals(args[1])||MessageManager.LANGUAGES.contains(args[1])))throw new IllegalArgumentException("language");if(args[1].equals("auto"))state.languages.remove(p.getUniqueId());else state.languages.put(p.getUniqueId(),args[1]);save();send(p,"operation-success");}
    private boolean admin(Player p,String[] args) {
        if(args.length<2)return false;
        String sub=args[1].toLowerCase(Locale.ROOT);
        if(!Set.of("bypass","koruma-atla","ban","yasakla","unban","yasakkaldir","purge","temizle","transactions","islemler","give","ver","delete","sil","bulksell","toplusat","server","sunucu").contains(sub))return false;
        if(!permission(p,"dyclaim.admin"))return true;
        switch(sub) {
            case "bypass","koruma-atla" -> {if(!permission(p,"dyclaim.admin.bypass"))return true;boolean value=args.length<3?!plugin.getAccessManager().bypass(p):parseToggle(args[2]);plugin.getAccessManager().setBypass(p,value);send(p,value?"bypass-enabled":"bypass-disabled");}
            case "ban","yasakla" -> {if(!enabled("admin.claim-bans.enabled")){send(p,"feature-disabled");return true;}if(args.length<4){send(p,"ban-usage");return true;}UUID target=known(args[2]);if(target==null){send(p,"admin-player-not-found");return true;}state.bans.put(target,duration(args[3],true));save();send(p,"operation-success");}
            case "unban","yasakkaldir" -> {if(args.length!=3){send(p,"ban-usage");return true;}UUID target=known(args[2]);if(target==null){send(p,"admin-player-not-found");return true;}state.bans.remove(target);save();send(p,"operation-success");}
            case "transactions","islemler" -> {
                var entries=plugin.getTransactionManager().unresolved();
                if(entries.isEmpty())send(p,"transactions-empty");
                else {send(p,"transactions-header");for(var entry:entries)send(p,"transactions-entry",Map.of("{id}",entry.id.toString(),"{chunk}",entry.chunk,"{stage}",entry.stage.toString()));}
            }
            case "give","ver" -> adminGive(p,args);
            case "server","sunucu" -> serverClaim(p,args);
            case "delete","sil","bulksell","toplusat" -> adminDelete(p,args,sub.equals("bulksell")||sub.equals("toplusat"));
            case "purge","temizle" -> {
                if(!permission(p,"dyclaim.admin.purge"))return true;
                if(args.length!=3){send(p,"purge-usage");return true;}
                int days=Integer.parseInt(args[2]);if(days<=0||days>100000)throw new IllegalArgumentException("days");
                List<ClaimData> candidates=purgeCandidates(days);send(p,"purge-preview",Map.of("{count}",String.valueOf(candidates.size()),"{players}",String.valueOf(candidates.stream().map(ClaimData::getOwnerUUID).distinct().count())));
                plugin.getConfirmationManager().addPending(p.getUniqueId(),ConfirmationManager.ActionType.PURGE,uuid->{if(!p.hasPermission("dyclaim.admin")||!p.hasPermission("dyclaim.admin.purge")){send(p,"no-permission");return;}purge(candidates,days,p);},uuid->send(p,"confirm-cancelled"));
            }
        }
        return true;
    }
    /** /claim admin server [remove]: protects the chunk for the server, with no owner, price or limit. */
    private void serverClaim(Player p,String[] args) {
        if(!permission(p,"dyclaim.admin.serverclaims"))return;
        Chunk chunk=p.getLocation().getChunk();ClaimData existing=plugin.getClaimManager().getClaimAt(chunk);
        if(args.length>=3&&Set.of("remove","kaldir","kaldır").contains(args[2].toLowerCase(Locale.ROOT))){
            if(existing==null||!existing.isServerClaim()){send(p,"server-claim-none");return;}
            if(!plugin.getClaimManager().unclaimChunk(chunk)){send(p,"transaction-failed");return;}
            send(p,"server-claim-removed");return;
        }
        if(existing!=null){send(p,existing.isServerClaim()?"server-claim-exists":"server-claim-owned");return;}
        if(plugin.getClaimManager().serverClaim(chunk.getWorld().getName(),chunk.getX(),chunk.getZ())==null){send(p,"transaction-failed");return;}
        send(p,"server-claim-created");
    }
    private void adminGive(Player p,String[] args) {
        if(args.length!=3){send(p,"admin-usage-give");return;}Player target=Bukkit.getPlayerExact(args[2]);if(target==null){send(p,"admin-player-not-found");return;}
        Chunk chunk=p.getLocation().getChunk();ClaimData old=plugin.getClaimManager().getClaimAt(chunk);
        try(var admission=plugin.getAcquisitionRules().reserve(target,chunk,old,false)){
            if(admission.rejection()!=null){send(p,admission.rejection());return;}
            if(!plugin.getTransactionManager().execute(admission.transaction(),"admin-give",plugin.getClaimManager().getChunkKey(chunk),null,null,0,0,()->{
                if(old==null){if(!plugin.getClaimManager().claimChunk(target,chunk,dev.dyclaim.api.event.ClaimCreateEvent.Cause.ADMIN))throw new IllegalStateException("Given chunk changed");}
                else plugin.getClaimManager().transfer(old,target);
            })){send(p,"transaction-failed");return;}
        }
        send(p,"operation-success");
    }
    private void adminDelete(Player p,String[] args,boolean refund) {
        List<ClaimData> selected;
        if(refund&&args.length==2)selected=new ArrayList<>(plugin.getClaimManager().getAllClaims().values());
        else if(args.length>=4&&Set.of("all","tumu","tümü").contains(args[3])) {
            UUID target=known(args[2]);if(target==null){send(p,"admin-player-not-found");return;}
            selected=plugin.getClaimManager().getPlayerClaims(target).stream().filter(c->c.getOwnerUUID().equals(target)).toList();
        }else if(refund&&args.length==3){UUID target=known(args[2]);if(target==null){send(p,"admin-player-not-found");return;}selected=plugin.getClaimManager().getPlayerClaims(target).stream().filter(c->c.getOwnerUUID().equals(target)).toList();}
        else {
            if(args.length<3){send(p,"admin-usage-delete");return;}ClaimData c=plugin.getClaimManager().getClaimAt(p.getLocation().getChunk());
            UUID target=known(args[2]);if(c==null||target==null||!c.getOwnerUUID().equals(target)){send(p,"sell-not-owner");return;}selected=List.of(c);
        }
        Map<UUID,Long> versions=new HashMap<>();Map<UUID,Double> refunds=new HashMap<>();for(ClaimData c:selected){versions.put(c.getId(),c.getRevision());refunds.put(c.getId(),plugin.getClaimManager().refund(c));}
        send(p,"purge-preview",Map.of("{count}",String.valueOf(selected.size()),"{players}",String.valueOf(selected.stream().map(ClaimData::getOwnerUUID).distinct().count())));
        plugin.getConfirmationManager().addPending(p.getUniqueId(),ConfirmationManager.ActionType.ADMIN,uuid->{
            if(!p.hasPermission("dyclaim.admin")){send(p,"no-permission");return;}
            for(ClaimData c:selected)if(plugin.getClaimManager().getByKey(c.getChunkKey())!=c||c.getRevision()!=versions.get(c.getId())||Double.compare(refunds.get(c.getId()),plugin.getClaimManager().refund(c))!=0){send(p,"operation-changed");return;}
            plugin.getClaimManager().backup("admin-delete");Iterator<ClaimData> iterator=selected.iterator();
            long generation=purgeGeneration;
            new BatchTask(){public void execute(){
                if(generation!=purgeGeneration||!p.hasPermission("dyclaim.admin")){cancel();return;}
                int n=0;
                while(iterator.hasNext()&&n++<plugin.getConfigManager().values().getInt("admin.purge.batch-size")){
                    if(generation!=purgeGeneration){cancel();return;}
                    ClaimData c=iterator.next();
                    if(plugin.getClaimManager().getByKey(c.getChunkKey())==c&&c.getRevision()==versions.get(c.getId())&&!plugin.getTransactionManager().isLocked(c.getChunkKey())){
                        if(refund&&Double.compare(refunds.get(c.getId()),plugin.getClaimManager().refund(c))!=0){send(p,"operation-changed");cancel();return;}
                        if(refund)plugin.getClaimManager().refundAndRemove(c);else plugin.getClaimManager().remove(c.getChunkKey());
                    }
                }
                if(generation!=purgeGeneration){cancel();return;}
                plugin.getClaimManager().saveAllSync();if(!iterator.hasNext()){send(p,"operation-success");cancel();}
            }}.start(p);
        },uuid->send(p,"confirm-cancelled"));
    }
    private void recordSeen(Player p){
        var tasks=plugin.getPlatformTasks();
        if(tasks.isRegionThreaded()&&!tasks.ownsEntity(p)){
            // A disabled plugin cannot schedule foreign entity work; preserve its last verified record.
            if(plugin.isEnabled())tasks.playerLater(p,()->{if(p.isOnline()){recordSeenOwned(p);save();}},1);
            return;
        }
        recordSeenOwned(p);
    }
    private void recordSeenOwned(Player p){Seen seen=new Seen();seen.at=now();seen.exempt=p.hasPermission("dyclaim.admin")||p.hasPermission("dyclaim.admin.purge.exempt");state.lastSeen.put(p.getUniqueId(),seen);}
    private boolean inactive(UUID uuid,int days) {
        if(Bukkit.getPlayer(uuid)!=null)return false;
        Seen seen=state.lastSeen.get(uuid);
        return seen!=null&&!seen.exempt&&seen.at>0&&now()-seen.at>=days*86_400_000L;
    }
    private boolean purgeEligible(ClaimData c,int days){return inactive(c.getOwnerUUID(),days)&&(c.getCoowner()==null||!enabled("admin.purge.protect-active-coowners")||inactive(c.getCoowner(),days))&&!plugin.getTransactionManager().isLocked(c.getChunkKey());}
    private List<ClaimData> purgeCandidates(int days){return plugin.getClaimManager().getAllClaims().values().stream().filter(c->purgeEligible(c,days)).toList();}
    private void purge(List<ClaimData> candidates,int days,Player requester) {
        if(candidates.isEmpty()){if(requester!=null)send(requester,"operation-success");return;}
        long generation=purgeGeneration;
        plugin.getClaimManager().backup("purge");Iterator<ClaimData> iterator=candidates.iterator();
        new BatchTask(){int removed=0;public void execute(){
            if(generation!=purgeGeneration){cancel();return;}
            if((requester==null&&!enabled("admin.purge.scheduled-enabled"))||(requester!=null&&(!requester.hasPermission("dyclaim.admin")||!requester.hasPermission("dyclaim.admin.purge")))){cancel();return;}
            int batch=plugin.getConfigManager().values().getInt("admin.purge.batch-size");int count=0;
            while(iterator.hasNext()&&count++<batch){
                if(generation!=purgeGeneration){cancel();return;}
                ClaimData c=iterator.next();if(plugin.getClaimManager().getByKey(c.getChunkKey())==c&&purgeEligible(c,days)){
                UUID id=c.getId();boolean result=enabled("admin.purge.refund")?plugin.getClaimManager().refundAndRemove(c):plugin.getClaimManager().remove(c.getChunkKey());
                if(result){removed++;plugin.getLogger().info("Purge removed claim "+id+" "+c.getChunkKey());}
            }}
            if(generation!=purgeGeneration){cancel();return;}
            plugin.getClaimManager().saveAllSync();if(!iterator.hasNext()){if(requester!=null)send(requester,"purge-complete",Map.of("{count}",String.valueOf(removed)));cancel();}
        }}.start(requester);
    }
    /** Player-authorized batches stay with that player; scheduled maintenance is global data work. */
    private abstract class BatchTask implements Runnable {
        private volatile BukkitTask handle;
        private volatile boolean cancelled;
        abstract void execute();
        public final void run(){if(!cancelled)execute();}
        final void cancel(){cancelled=true;if(handle!=null)handle.cancel();}
        final void start(Player player){
            handle=player==null?plugin.getPlatformTasks().globalTimer(this,1,1):plugin.getPlatformTasks().playerTimer(player,this,1,1);
            if(cancelled&&handle!=null)handle.cancel();
        }
    }
    private String warningKey(ClaimData claim,UUID uuid){return claim.getId()+":"+uuid;}
    private boolean eligibleWarning(Player target,ClaimData c) {
        return !c.canManage(target.getUniqueId())&&!c.isTrusted(target.getUniqueId())&&!plugin.getClanTrustManager().allows(target.getUniqueId(),c,"build")
                &&!target.hasPermission("dyclaim.admin")&&!target.hasPermission("dyclaim.admin.bypass")&&!target.hasPermission("dyclaim.warn.exempt");
    }
    private void warn(Player p,String[] args) {
        if(!permission(p,"dyclaim.warn"))return;if(!enabled("warnings.enabled")){send(p,"feature-disabled");return;}ClaimData c=owned(p,false);if(c==null)return;
        if(args.length!=2){send(p,"warn-usage");return;}Player target=Bukkit.getPlayerExact(args[1]);
        if(target==null){send(p,"warn-ineligible");return;}
        if(plugin.getPlatformTasks().isRegionThreaded()){
            UUID id=c.getId(),owner=c.getOwnerUUID();long revision=c.getRevision(),generation=purgeGeneration;
            plugin.getPlatformTasks().playerLater(p,()->{
                if(generation!=purgeGeneration||!p.isOnline()||!p.hasPermission("dyclaim.warn")||!enabled("warnings.enabled")||!unchanged(c,id,revision,owner)||!c.canManage(p.getUniqueId())){send(p,"operation-changed");return;}
                plugin.getPlatformTasks().playerLater(target,()->{
                    if(generation!=purgeGeneration||!target.isOnline()||!enabled("warnings.enabled")||!unchanged(c,id,revision,owner)){send(p,"operation-changed");return;}
                    applyWarning(p,target,c);
                },1);
            },1);return;
        }
        applyWarning(p,target,c);
    }
    private void applyWarning(Player p,Player target,ClaimData c){
        if(target==null||plugin.getClaimManager().getClaimAt(target.getLocation().getChunk())!=c||!eligibleWarning(target,c)){send(p,"warn-ineligible");return;}
        String key=warningKey(c,target.getUniqueId());WarningChain chain=state.warnings.computeIfAbsent(key,k->new WarningChain());
        if(!chain.stage.equals("pending")){send(p,"warn-already-applied");return;}
        long now=now(),cooldown=plugin.getConfigManager().values().getLong("warnings.cooldown-seconds")*1000,window=plugin.getConfigManager().values().getLong("warnings.window-seconds")*1000;
        if(WarningRules.record(chain.times,now,cooldown,window)==0){send(p,"warn-cooldown");return;}
        int needed=plugin.getConfigManager().values().getInt("warnings.required-count");
        chain.target=target.getUniqueId();chain.name=target.getName();
        send(target,"warning-received",Map.of("{count}",String.valueOf(chain.times.size()),"{max}",String.valueOf(needed),"{type}",plugin.getMessageManager().getMessage(target,"punishment-"+plugin.getConfigManager().values().getString("warnings.punishment.type")),"{duration}",plugin.getConfigManager().values().getString("warnings.punishment.duration")));
        send(p,"operation-success");if(enabled("warnings.sound-enabled"))target.playSound(target.getLocation(),Sound.valueOf(plugin.getConfigManager().values().getString("warnings.sound")),(float)plugin.getConfigManager().values().getDouble("warnings.sound-volume"),(float)plugin.getConfigManager().values().getDouble("warnings.sound-pitch"));
        if(chain.times.size()>=needed) {
            chain.mode=plugin.getConfigManager().values().getString("warnings.punishment.type");
            chain.until=Rules.expiry(plugin.getConfigManager().values().getString("warnings.punishment.duration"),now,Long.MAX_VALUE,false);
            // Persist before the external ban. An interrupted application is never silently retried.
            chain.stage="applying";save();
            if(chain.mode.equals("server-ban")) {
                org.bukkit.BanList<org.bukkit.profile.PlayerProfile> bans=Bukkit.getBanList(BanList.Type.PROFILE);
                bans.addBan(target.getPlayerProfile(),plugin.getMessageManager().getMessage(target,"warning-ban-reason"),new Date(chain.until),"DyClaim");
                chain.stage="applied";save();target.kickPlayer(plugin.getMessageManager().getMessage(target,"warning-ban-reason"));
            }else{chain.stage="applied";save();eject(target,c);}
        }else save();
    }
    private boolean entryBanned(Player p,ClaimData c){
        // Owners and coowners are never kept out; answering them first skips the ban, policy and warning lookups.
        if(c.canManage(p.getUniqueId()))return false;
        if(visitorBanned(p,c)||closedToVisitor(p,c))return true;
        // Most servers hold no warning chains; skip building the lookup key on every step.
        if(state.warnings.isEmpty())return false;
        WarningChain chain=state.warnings.get(warningKey(c,p.getUniqueId()));return chain!=null&&plugin.getAccessManager().settings().warnings&&"applied".equals(chain.stage)&&"claim-entry-ban".equals(chain.mode)&&chain.until>now()&&eligibleWarning(p,c);
    }
    private boolean visitorBanned(Player p,ClaimData c){
        // The claim's own ban list is checked first: it is a map lookup and almost always empty.
        return c.isVisitorBanned(p.getUniqueId())&&plugin.getAccessManager().settings().entryBans&&!c.canManage(p.getUniqueId())
                &&!p.hasPermission("dyclaim.admin")&&!p.hasPermission("dyclaim.ban.exempt")&&!plugin.getAccessManager().bypass(p);
    }
    /** A claim with visitor entry turned off admits only its managers, trusted players, trusted groups and exempt staff. */
    private boolean closedToVisitor(Player p,ClaimData c){
        return !plugin.getAccessManager().enabled(c,"visitor-entry")&&!p.hasPermission("dyclaim.admin")&&!p.hasPermission("dyclaim.ban.exempt")&&!plugin.getAccessManager().member(p,c);
    }
    private void eject(Player p,ClaimData c) {
        if(plugin.getPlatformTasks().isRegionThreaded()){regionalEjection.start(p,c);return;}
        World world=p.getWorld();
        for(int radius=1;radius<=8;radius++)for(int dx=-radius;dx<=radius;dx++)for(int dz=-radius;dz<=radius;dz++) {
            if(Math.abs(dx)!=radius&&Math.abs(dz)!=radius)continue;int x=c.getChunkX()+dx,z=c.getChunkZ()+dz;
            if(!world.isChunkLoaded(x,z)||plugin.getClaimManager().isChunkClaimed(world.getName(),x,z))continue;
            Location loc=new Location(world,x*16+8.5,world.getHighestBlockYAt(x*16+8,z*16+8)+1,z*16+8.5);
            if(TeleportManager.safe(loc)){p.teleport(loc);return;}
        }
        send(p,"entry-exit-unavailable");
    }
    @EventHandler public void join(PlayerJoinEvent event){recordSeen(event.getPlayer());saveSoon();ClaimData c=plugin.getClaimManager().getClaimAt(event.getPlayer().getLocation().getChunk());if(c!=null&&entryBanned(event.getPlayer(),c))eject(event.getPlayer(),c);}
    @EventHandler public void quit(PlayerQuitEvent event){Player p=event.getPlayer();plugin.getMessageManager().forget(p.getUniqueId());recordSeen(p);auto.remove(p.getUniqueId());autoAttempt.remove(p.getUniqueId());banNotice.remove(p.getUniqueId());plugin.getConfirmationManager().cancelPending(p.getUniqueId());plugin.getAccessManager().quit(p.getUniqueId());plugin.getChunkVisualizer().cleanupPlayer(p);flight.quit(p);saveSoon();}
    @EventHandler public void world(PlayerChangedWorldEvent event){auto.remove(event.getPlayer().getUniqueId());plugin.getChunkVisualizer().cleanupPlayer(event.getPlayer());}
    @EventHandler public void respawn(PlayerRespawnEvent event){Player p=event.getPlayer();if(flight.active(p.getUniqueId()))plugin.getPlatformTasks().playerLater(p,()->{if(p.isOnline())flight.update(p,claimAt(p.getLocation()),this::send);},1);}
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void fall(org.bukkit.event.entity.EntityDamageEvent event){
        if(event.getCause()==org.bukkit.event.entity.EntityDamageEvent.DamageCause.FALL&&event.getEntity() instanceof Player p&&flight.consumeFallProtection(p.getUniqueId()))event.setCancelled(true);
    }
    /** Block coordinates on every platform: same chunk as getChunk(), without building a chunk object on each move. */
    private ClaimData claimAt(Location location){
        return plugin.getClaimManager().getClaimAt(location.getWorld().getName(),location.getBlockX()>>4,location.getBlockZ()>>4);
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void entry(PlayerMoveEvent event){
        Location destination=event.getTo();if(destination==null)return;
        // Turning the head fires a move event without changing the block; the entry rules only change with the position.
        Location origin=event.getFrom();
        if(!(event instanceof PlayerTeleportEvent)&&origin.getBlockX()==destination.getBlockX()&&origin.getBlockY()==destination.getBlockY()
                &&origin.getBlockZ()==destination.getBlockZ()&&origin.getWorld()==destination.getWorld())return;
        Player p=event.getPlayer();ClaimData to=claimAt(destination);
        if(to!=null&&entryBanned(p,to)){
            ClaimData from=claimAt(event.getFrom());if(from!=to)event.setCancelled(true);else plugin.getPlatformTasks().playerLater(p,()->eject(p,to),1);
            // Movement fires many times per second; tell the visitor at most every few seconds.
            if(now()-banNotice.getOrDefault(p.getUniqueId(),0L)>3000){
                if(visitorBanned(p,to)){banNotice.put(p.getUniqueId(),now());send(p,"visitor-ban-entry",Map.of("{owner}",to.getOwnerName()));}
                else if(closedToVisitor(p,to)){banNotice.put(p.getUniqueId(),now());send(p,"visitor-entry-closed",Map.of("{owner}",to.getOwnerName()));}
            }
        }
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void move(PlayerMoveEvent event){
        if(event.getTo()==null)return;
        if(event.getFrom().getWorld()==event.getTo().getWorld()&&(event.getFrom().getBlockX()>>4)==(event.getTo().getBlockX()>>4)&&(event.getFrom().getBlockZ()>>4)==(event.getTo().getBlockZ()>>4))return;
        Player p=event.getPlayer();ClaimData from=claimAt(event.getFrom()),to=claimAt(event.getTo());
        if(from!=to)flight.update(p,to,this::send);
        if(from!=null&&from!=to&&!state.warnings.isEmpty()&&plugin.getAccessManager().settings().resetWarningsOnExit){String key=warningKey(from,p.getUniqueId());WarningChain chain=state.warnings.get(key);if(chain!=null&&chain.stage.equals("pending")){state.warnings.remove(key);saveSoon();}}
        if(!auto.contains(p.getUniqueId())||event instanceof PlayerTeleportEvent||p.isInsideVehicle()||to!=null)return;
        if(plugin.getPlatformTasks().isRegionThreaded()){
            Location target=event.getTo();String world=target.getWorld().getName();int x=target.getBlockX()>>4,z=target.getBlockZ()>>4;long generation=purgeGeneration;
            plugin.getPlatformTasks().playerLater(p,()->{
                if(generation!=purgeGeneration||!p.isOnline()||!auto.contains(p.getUniqueId())||p.isInsideVehicle())return;
                Location current=p.getLocation();
                if(!world.equals(current.getWorld().getName())||(current.getBlockX()>>4)!=x||(current.getBlockZ()>>4)!=z||claimAt(current)!=null)return;
                autoClaim(p,current.getChunk());
            },1);return;
        }
        autoClaim(p,event.getTo().getChunk());
    }
    private void autoClaim(Player p,Chunk chunk){
        if(!enabled("auto-claim.enabled")||!p.hasPermission("dyclaim.auto")||!p.hasPermission("dyclaim.claim")){auto.remove(p.getUniqueId());send(p,"auto-disabled");return;}
        long last=autoAttempt.getOrDefault(p.getUniqueId(),0L);if(now()-last<1000)return;autoAttempt.put(p.getUniqueId(),now());
        double price=plugin.getEconomyManager().isEnabled()?plugin.getAcquisitionRules().price(chunk.getWorld().getName()):0;
        if((enabled("auto-claim.require-economy")&&!plugin.getEconomyManager().isEnabled())||(!enabled("auto-claim.allow-zero-price")&&price==0)){auto.remove(p.getUniqueId());send(p,"auto-disabled");return;}
        String rejection=plugin.getAcquisitionRules().check(p,chunk,null,false);
        if(rejection!=null){if(Set.of("acquire-limit","claim-banned","claiming-disabled").contains(rejection)){auto.remove(p.getUniqueId());send(p,rejection);send(p,"auto-disabled");}return;}
        if(plugin.getCooldownManager().hasCooldown(p.getUniqueId()))return;
        if(!acquire(p,chunk,price,true)){auto.remove(p.getUniqueId());send(p,"auto-disabled");}
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void teleportEntry(PlayerTeleportEvent event){entry(event);}
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void teleportExit(PlayerTeleportEvent event){move(event);}
    public void reloadTasks(){
        regionalEjection.reset();
        purgeGeneration++;
        if(mobTask!=null)mobTask.cancel();if(purgeTask!=null)purgeTask.cancel();mobTask=null;purgeTask=null;
        if(regionalMobs!=null)regionalMobs.close();regionalMobs=null;
        mobClaims=Collections.emptyIterator();mobEntities=Collections.emptyIterator();auto.clear();
        flight.reload(this::onPlayer);
        var tasks=plugin.getPlatformTasks();
        if(enabled("protection.mobs.remove-on-entry.enabled")){
            Runnable scan=this::scanMobs;
            if(tasks.isRegionThreaded()){
                regionalMobs=new dev.dyclaim.platform.RegionalMobSweep(tasks,()->plugin.getClaimManager().getAllClaims().values(),plugin.getClaimManager()::getByKey,Bukkit::getWorld,
                        c->!enabled("protection.mobs.remove-on-entry.only-when-spawning-disabled")||!plugin.getAccessManager().enabled(c,"mob-spawning"),
                        this::removeMob,()->plugin.getConfigManager().values().getInt("protection.mobs.remove-on-entry.batch-size"));
                scan=regionalMobs::tick;
            }
            mobTask=tasks.globalTimer(scan,20,plugin.getConfigManager().values().getLong("protection.mobs.remove-on-entry.interval-ticks"));
        }
        if(enabled("admin.purge.scheduled-enabled")){
            long interval=plugin.getConfigManager().values().getLong("admin.purge.check-interval-minutes")*1200;
            purgeTask=tasks.globalTimer(()->{int days=plugin.getConfigManager().values().getInt("admin.purge.inactive-days");purge(purgeCandidates(days),days,null);},interval,interval);
        }
    }
    private void scanMobs(){
        var cfg=plugin.getConfigManager().values();int budget=cfg.getInt("protection.mobs.remove-on-entry.batch-size");
        for(int processed=0;processed<budget;processed++) {
            if(mobEntities.hasNext()) {
                Entity e=mobEntities.next();
                // A claim's spawning choice can change while this snapshot is consumed.
                boolean cleanupAllowed=!cfg.getBoolean("protection.mobs.remove-on-entry.only-when-spawning-disabled")||!plugin.getAccessManager().enabled(scanningClaim,"mob-spawning");
                if(cleanupAllowed&&e.isValid()&&e instanceof Mob&&plugin.getClaimManager().getClaimAt(e.getLocation().getChunk())==scanningClaim&&removeMob(e))e.remove();continue;
            }
            if(!mobClaims.hasNext()){mobClaims=new ArrayList<>(plugin.getClaimManager().getAllClaims().keySet()).iterator();return;}
            ClaimData c=plugin.getClaimManager().getByKey(mobClaims.next());if(c==null)continue;
            if(cfg.getBoolean("protection.mobs.remove-on-entry.only-when-spawning-disabled")&&plugin.getAccessManager().enabled(c,"mob-spawning"))continue;
            World w=Bukkit.getWorld(c.getWorld());if(w==null||!w.isChunkLoaded(c.getChunkX(),c.getChunkZ()))continue;
            scanningClaim=c;mobEntities=Arrays.asList(w.getChunkAt(c.getChunkX(),c.getChunkZ()).getEntities()).iterator();
        }
    }
    private boolean removeMob(Entity entity){
        var cfg=plugin.getConfigManager().values();String prefix="protection.mobs.remove-on-entry.";
        if(cfg.getBoolean(prefix+"protect-named")&&entity.getCustomName()!=null)return false;
        if(cfg.getBoolean(prefix+"protect-tamed")&&entity instanceof Tameable tame&&tame.isTamed())return false;
        if(cfg.getStringList(prefix+"excluded-types").contains(entity.getType().name()))return false;
        return switch(cfg.getString(prefix+"entity-scope")){case "all-mobs"->true;case "list"->cfg.getStringList(prefix+"included-types").contains(entity.getType().name());default->entity instanceof Enemy;};
    }
    public void close(){regionalEjection.reset();purgeGeneration++;flight.close();synchronized(this){if(pendingStateSave!=null){pendingStateSave.cancel();pendingStateSave=null;}}if(mobTask!=null)mobTask.cancel();if(purgeTask!=null)purgeTask.cancel();if(regionalMobs!=null)regionalMobs.close();for(Player p:Bukkit.getOnlinePlayers())recordSeen(p);save();}
}


