package dev.dyclaim.manager;

import dev.dyclaim.DyClaim;
import dev.dyclaim.model.ClaimData;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.potion.*;
import org.bukkit.scheduler.BukkitTask;
import java.util.*;

public class TeleportManager implements Listener {
    private final DyClaim plugin;
    private final Map<UUID,BukkitTask> pending=new HashMap<>();
    private final Map<UUID,PotionEffect> effects=new HashMap<>();
    private volatile dev.dyclaim.platform.RegionalTeleportFlow regional;
    public TeleportManager(DyClaim plugin){this.plugin=plugin;}
    public static boolean safe(Location loc) {
        World w=loc.getWorld();if(w==null||loc.getY()<w.getMinHeight()+1||loc.getY()+1>=w.getMaxHeight()||!w.getWorldBorder().isInside(loc))return false;
        var feet=loc.getBlock();var head=feet.getRelative(0,1,0);var floor=feet.getRelative(0,-1,0);
        return feet.isPassable()&&head.isPassable()&&!feet.isLiquid()&&!head.isLiquid()&&floor.getType().isSolid()
                &&!hazard(feet)&&!hazard(head)&&!hazard(floor);
    }
    private static boolean hazard(org.bukkit.block.Block block){return dev.dyclaim.platform.core.TypeRules.hazard(block.getType().name());}
    /**
     * A safe spot to stand in one block column, or null. Under a bedrock roof (the Nether) the highest block is the roof
     * itself, so the column is searched downwards from just below it.
     */
    public static Location surface(World w,int x,int z) {
        int roof=w.getMinHeight()+w.getLogicalHeight();
        if(w.getLogicalHeight()<=0||roof>=w.getMaxHeight()){Location loc=new Location(w,x+0.5,w.getHighestBlockYAt(x,z)+1,z+0.5);return safe(loc)?loc:null;}
        int open=0;
        for(int y=roof-2;y>=w.getMinHeight();y--){
            var block=w.getBlockAt(x,y,z);
            if(block.isPassable()&&!block.isLiquid()){open++;continue;}
            if(open>=2){Location loc=new Location(w,x+0.5,y+1,z+0.5);if(safe(loc))return loc;}
            open=0;
        }
        return null;
    }
    public Location destination(ClaimData c) {
        World w=Bukkit.getWorld(c.getWorld());if(w==null)return null;
        if(c.hasSpawn()){Location loc=new Location(w,c.getSpawnX(),c.getSpawnY(),c.getSpawnZ(),c.getSpawnYaw(),c.getSpawnPitch());if(safe(loc))return loc;}
        int minX=c.getChunkX()*16,minZ=c.getChunkZ()*16;
        for(int radius=0;radius<=8;radius++)for(int dx=-radius;dx<=radius;dx++)for(int dz=-radius;dz<=radius;dz++) {
            if(Math.max(Math.abs(dx),Math.abs(dz))!=radius)continue;
            int x=minX+8+dx,z=minZ+8+dz;if(x<minX||x>=minX+16||z<minZ||z>=minZ+16)continue;
            Location loc=surface(w,x,z);if(loc!=null)return loc;
        }
        return null;
    }
    public void startTeleport(Player player,ClaimData claim) {
        if(plugin.getPlatformTasks().isRegionThreaded()){
            regionalFlow().start(player,claim);return;
        }
        if(pending.containsKey(player.getUniqueId())){send(player,"tp-already-pending");return;}
        if(destination(claim.snapshot())==null){send(player,"tp-unsafe");return;}
        UUID uuid=player.getUniqueId(),id=claim.getId();String key=claim.getChunkKey();
        int warmup=plugin.getConfigManager().getTeleportWarmup();
        PotionEffect previous=player.getPotionEffect(PotionEffectType.BLINDNESS);if(previous!=null)effects.put(uuid,previous);
        player.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS,warmup*20+20,0,false,false));
        player.sendMessage(plugin.getMessageManager().getPrefixed(player,"tp-warmup",Map.of("{seconds}",String.valueOf(warmup))));
        pending.put(uuid,plugin.getPlatformTasks().playerLater(player,()->{
            pending.remove(uuid);restore(player);
            ClaimData current=plugin.getClaimManager().getByKey(key);
            if(!player.isOnline()||!player.hasPermission("dyclaim.teleport")||current==null||!current.getId().equals(id)||!plugin.getAccessManager().allows(player,current,"teleport")){send(player,"operation-changed");return;}
            Location target=destination(current.snapshot());if(target==null){send(player,"tp-unsafe");return;}
            if(player.teleport(target))send(player,"tp-success");else send(player,"tp-cancelled");
        },Math.max(1,warmup*20L)));
    }
    private dev.dyclaim.platform.RegionalTeleportFlow regionalFlow(){
        var flow=regional;
        if(flow==null)synchronized(this){
            flow=regional;
            if(flow==null){flow=new dev.dyclaim.platform.RegionalTeleportFlow(plugin,plugin.getPlatformTasks(),this::destination);regional=flow;}
        }
        return flow;
    }
    public void startTeleport(Player player,Location ignored){send(player,"tp-unsafe");}
    private void send(Player p,String key){p.sendMessage(plugin.getMessageManager().getPrefixed(p,key));}
    private void restore(Player p){p.removePotionEffect(PotionEffectType.BLINDNESS);PotionEffect previous=effects.remove(p.getUniqueId());if(previous!=null)p.addPotionEffect(previous);}
    private void cancel(Player p,boolean notify){if(regional!=null)regional.cancel(p,notify);BukkitTask task=pending.remove(p.getUniqueId());if(task!=null){task.cancel();restore(p);if(notify)send(p,"tp-cancelled");}}
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void move(PlayerMoveEvent e){if(e.getTo()!=null&&(e.getFrom().getWorld()!=e.getTo().getWorld()||e.getFrom().getBlockX()!=e.getTo().getBlockX()||e.getFrom().getBlockY()!=e.getTo().getBlockY()||e.getFrom().getBlockZ()!=e.getTo().getBlockZ()))cancel(e.getPlayer(),true);}
    @EventHandler public void quit(PlayerQuitEvent e){cancel(e.getPlayer(),false);}
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void teleport(PlayerTeleportEvent e){if(regional!=null&&regional.expectedTransfer(e.getPlayer(),e.getTo()))return;move(e);}
    public void close(){if(regional!=null){if(plugin.isEnabled())regional.reset();else regional.close();}for(UUID uuid:new HashSet<>(pending.keySet())){Player p=Bukkit.getPlayer(uuid);if(p!=null)cancel(p,false);else pending.remove(uuid).cancel();}}
}
