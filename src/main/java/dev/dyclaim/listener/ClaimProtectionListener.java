package dev.dyclaim.listener;

import dev.dyclaim.DyClaim;
import dev.dyclaim.model.ClaimData;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.block.BlockState;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.block.data.Directional;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.Location;
import org.bukkit.Material;

import java.util.Iterator;
import java.util.Set;

public class ClaimProtectionListener implements Listener {

    private final DyClaim plugin;

    private static final Set<String> HARMFUL_EFFECTS = Set.of("HARM","INSTANT_DAMAGE","POISON","WITHER","SLOW","SLOWNESS",
            "WEAKNESS","BLINDNESS","CONFUSION","NAUSEA","HUNGER","SLOW_DIGGING","MINING_FATIGUE",
            "LEVITATION","UNLUCK","BAD_OMEN","DARKNESS","INFESTED","OOZING","WEAVING","WIND_CHARGED","FREEZING");
    private static final org.bukkit.block.BlockFace[] POWER_FACES = {org.bukkit.block.BlockFace.NORTH,org.bukkit.block.BlockFace.SOUTH,org.bukkit.block.BlockFace.EAST,
            org.bukkit.block.BlockFace.WEST,org.bukkit.block.BlockFace.UP,org.bukkit.block.BlockFace.DOWN};

    public ClaimProtectionListener(DyClaim plugin) {
        this.plugin = plugin;
    }
    /** Boundary and farmland switches, read once per configuration load. */
    private dev.dyclaim.manager.HotSettings settings(){return plugin.getAccessManager().settings();}
    /** Fire may burn and spread inside a claim only when the boundary rule is off or the claim allows it. */
    private boolean fireBlocked(ClaimData claim){return claim!=null&&settings().externalFire&&!plugin.getAccessManager().enabled(claim,"fire-spread");}
    /*
     * Claims are found from block coordinates on every platform. getChunk() names the same chunk but builds a chunk
     * object through the chunk provider (and may load it) on each event; on Folia it would also touch foreign regions.
     */
    private ClaimData claimAt(Location location){
        return plugin.getClaimManager().getClaimAt(location.getWorld().getName(),location.getBlockX()>>4,location.getBlockZ()>>4);
    }
    private ClaimData claimAt(org.bukkit.block.Block block){
        return plugin.getClaimManager().getClaimAt(block.getWorld().getName(),block.getX()>>4,block.getZ()>>4);
    }

    /**
     * Entities a claim protects from visitors. Bukkit interfaces cover most of them; types that have no common interface,
     * or that only exist on newer servers, are recognised by name. protection.type-lists can add or open types.
     */
    private boolean guarded(Entity entity) {
        EntityType type=entity.getType();
        int listed=settings().types.entity(type==null?null:type.name());
        if(listed!=0)return listed>0;
        return entity instanceof Hanging||entity instanceof ArmorStand||entity instanceof Animals||entity instanceof Villager||entity instanceof Vehicle;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        ClaimData claim = claimAt(event.getBlock());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "build"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-block-break");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        if (event instanceof BlockMultiPlaceEvent multiple) {
            for (BlockState state : multiple.getReplacedBlockStates()) {
                ClaimData part = claimAt(state.getBlock());
                if (!plugin.getAccessManager().allows(player, part, "build")) {
                    event.setCancelled(true);
                    plugin.getMessageManager().sendPrefixed(player,"protection-block-place");
                    return;
                }
            }
        }
        ClaimData claim = claimAt(event.getBlock());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "build"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-block-place");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK)
            return;
        if (event.getClickedBlock() == null)
            return;

        Player player = event.getPlayer();
        ClaimData claim = claimAt(event.getClickedBlock());
        if (claim == null)
            return;
        String typeName = event.getClickedBlock().getType().name();
        var use = settings().types.use(typeName);
        if(event.getItem()!=null&&!plugin.getAccessManager().allows(player,claim,"build")) {
            String item=event.getItem().getType().name();
            if(dev.dyclaim.platform.core.TypeRules.modifies(item,typeName)) {
                event.setCancelled(true);
                plugin.getMessageManager().sendPrefixed(player,"protection-interact");
                return;
            }
        }
        // Blocks the claim does not protect need no access lookup at all.
        if(!use.guarded()||plugin.getAccessManager().allows(player,claim,use.right()))return;
        if(use.storage()&&plugin.getAccessManager().allowsStorage(player,claim))return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-interact");
    }

    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void signChange(SignChangeEvent event) {
        ClaimData claim=claimAt(event.getBlock());
        if(!plugin.getAccessManager().allows(event.getPlayer(),claim,"build"))event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        boolean mob=isMobExplosion(event.getEntity());
        Iterator<Block> iterator = event.blockList().iterator();
        while (iterator.hasNext()) {
            Block block = iterator.next();
            ClaimData claim = claimAt(block);
            if (claim != null && !plugin.getAccessManager().enabled(claim, mob?"mob-explosions":"explosions")) {
                iterator.remove();
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        Iterator<Block> iterator = event.blockList().iterator();
        while (iterator.hasNext()) {
            Block block = iterator.next();
            ClaimData claim = claimAt(block);
            if (claim != null && !plugin.getAccessManager().enabled(claim, "explosions")) {
                iterator.remove();
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim))
            return;
        Player attacker = getPlayerAttacker(event.getDamager());
        if (attacker == null) {
            if(event.getDamager() instanceof Projectile projectile
                    &&projectile.getShooter() instanceof org.bukkit.projectiles.BlockProjectileSource source) {
                ClaimData target=claimAt(victim.getLocation());
                ClaimData origin=claimAt(source.getBlock());
                if((target!=null&&!plugin.getAccessManager().enabled(target,"pvp"))
                        ||(origin!=null&&!plugin.getAccessManager().enabled(origin,"pvp")))event.setCancelled(true);
            }
            return;
        }

        // An own ender pearl, arrow or firework is no fight between players.
        if (attacker == victim || attacker.getUniqueId().equals(victim.getUniqueId())) return;
        if (blocksPvp(attacker,victim)) {
            event.setCancelled(true);
            notifyPlayer(attacker,"protection-pvp");
        }
    }

    /**
     * protection.pets.protect-from-players: a tamed animal can only be hurt by its owner (and admins in bypass mode),
     * inside and outside claims. Off by default.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPetDamage(EntityDamageByEntityEvent event) {
        if (!settings().petProtection || !(event.getEntity() instanceof Tameable pet) || !pet.isTamed()) return;
        AnimalTamer owner = pet.getOwner();
        if (owner == null) return;
        Player attacker = getPlayerAttacker(event.getDamager());
        if (attacker == null || attacker.getUniqueId().equals(owner.getUniqueId()) || plugin.getAccessManager().bypass(attacker)) return;
        event.setCancelled(true);
        notifyPlayer(attacker, "protection-pet");
    }

    private Player getPlayerAttacker(Entity damager) {
        if (damager instanceof Player player)
            return player;
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player player)
            return player;
        if (damager instanceof Tameable tame && tame.getOwner() != null)
            return org.bukkit.Bukkit.getPlayer(tame.getOwner().getUniqueId());
        if (damager instanceof TNTPrimed tnt && tnt.getSource() instanceof Player player)
            return player;
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL
                && event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.REINFORCEMENTS
                && event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.PATROL) {
            return;
        }
        if (!(event.getEntity() instanceof Enemy))
            return;
        ClaimData claim = claimAt(event.getLocation());
        if (claim != null && !plugin.getAccessManager().enabled(claim, "mob-spawning")) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Player player = event.getPlayer();
        ClaimData claim = claimAt(event.getBlock());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "build"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-block-place");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        Player player = event.getPlayer();
        ClaimData claim = claimAt(event.getBlock());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "build"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-block-break");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        Entity remover = event.getRemover();
        if (remover == null)
            return;
        Player player = null;
        if (remover instanceof Player p)
            player = p;
        else if (remover instanceof Projectile proj && proj.getShooter() instanceof Player p)
            player = p;
        if (player == null)
            return;
        ClaimData claim = claimAt(event.getEntity().getLocation());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "entities"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-entity");
    }

    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void hangingExplosion(HangingBreakEvent event) {
        if(event.getCause()!=HangingBreakEvent.RemoveCause.EXPLOSION)return;
        ClaimData claim=claimAt(event.getEntity().getLocation());
        if(claim==null)return;
        String setting=event instanceof HangingBreakByEntityEvent byEntity
                &&isMobExplosion(byEntity.getRemover())
                ?"mob-explosions":"explosions";
        if(!plugin.getAccessManager().enabled(claim,setting))event.setCancelled(true);
    }

    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void explosionEntityDamage(EntityDamageEvent event) {
        if(event.getCause()!=EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
                &&event.getCause()!=EntityDamageEvent.DamageCause.BLOCK_EXPLOSION)return;
        Entity entity=event.getEntity();
        if(!guarded(entity))return;
        ClaimData claim=claimAt(entity.getLocation());
        if(claim==null)return;
        String setting=event instanceof EntityDamageByEntityEvent byEntity
                &&isMobExplosion(byEntity.getDamager())
                ?"mob-explosions":"explosions";
        if(!plugin.getAccessManager().enabled(claim,setting))event.setCancelled(true);
    }

    private boolean isMobExplosion(Entity source) {
        // Bukkit may report the projectile itself, rather than its living shooter.
        if(source instanceof Projectile projectile)
            return projectile.getShooter() instanceof LivingEntity && !(projectile.getShooter() instanceof Player);
        return source instanceof LivingEntity && !(source instanceof Player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        Player player = event.getPlayer();
        if (player == null)
            return;
        ClaimData claim = claimAt(event.getEntity().getLocation());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "entities"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-entity");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if(!settings().crossOwnerPistons)return;
        ClaimData piston=claimAt(event.getBlock());
        if(crosses(piston,claimAt(event.getBlock().getRelative(event.getDirection())))){event.setCancelled(true);return;}
        for (Block block : event.getBlocks()) {
            ClaimData source=claimAt(block),destination=claimAt(block.getRelative(event.getDirection()));
            if(crosses(piston,source)||crosses(source,destination)||crosses(piston,destination)){event.setCancelled(true);return;}
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if(!settings().crossOwnerPistons)return;
        ClaimData piston=claimAt(event.getBlock());
        for (Block block : event.getBlocks()) {
            // Slime and honey also drag blocks sideways past the piston, so the place they end up in counts too.
            ClaimData source=claimAt(block),destination=claimAt(block.getRelative(event.getDirection()));
            if(crosses(piston,source)||crosses(piston,destination)){event.setCancelled(true);return;}
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockSpread(BlockSpreadEvent event) {
        if(!settings().externalFire)return;
        if (event.getSource().getType().name().contains("FIRE")) {
            ClaimData claim = claimAt(event.getBlock());
            if (fireBlocked(claim)) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent event) {
        if (event.getCause() == BlockIgniteEvent.IgniteCause.SPREAD
                || event.getCause() == BlockIgniteEvent.IgniteCause.LAVA
                || event.getCause() == BlockIgniteEvent.IgniteCause.LIGHTNING) {
            ClaimData claim = claimAt(event.getBlock());
            if (fireBlocked(claim)) {
                event.setCancelled(true);
            }
        }
        if (event.getPlayer() != null) {
            ClaimData claim = claimAt(event.getBlock());
            if (claim == null)
                return;
            if (plugin.getAccessManager().allows(event.getPlayer(), claim, "build"))
                return;
            event.setCancelled(true);
            plugin.getMessageManager().sendPrefixed(event.getPlayer(),"protection-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        if(!settings().externalFluid)return;
        var from=event.getBlock();var to=event.getToBlock();
        if(from.getWorld()==to.getWorld()&&(from.getX()>>4)==(to.getX()>>4)&&(from.getZ()>>4)==(to.getZ()>>4))return;
        ClaimData fromClaim=claimAt(from),toClaim=claimAt(to);
        if (crosses(fromClaim,toClaim)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        ClaimData claim = claimAt(event.getBlock());
        if (claim == null)
            return;

        Entity entity = event.getEntity();
        if(event.getBlock().getType()==Material.FARMLAND && !(entity instanceof Player)
                && settings().farmlandMobs){event.setCancelled(true);return;}
        if (entity instanceof Enderman || entity instanceof Wither || entity instanceof WitherSkull) {
            event.setCancelled(true);
        }
        if (entity instanceof Projectile projectile && !(entity instanceof WitherSkull)) {
            projectileChange(event,projectile,claim);
            return;
        }
        if (entity instanceof Player player) {
            if (!plugin.getAccessManager().allows(player, claim, "build")) {
                event.setCancelled(true);
            }
        }
    }

    /** Arrows, tridents, wind charges and other projectiles break pots, chorus, dripstone and icicles, light candles and prime TNT. */
    private void projectileChange(EntityChangeBlockEvent event,Projectile projectile,ClaimData claim) {
        var shooter=projectile.getShooter();
        if(shooter instanceof Player player) {
            if(plugin.getAccessManager().allows(player,claim,"build"))return;
            event.setCancelled(true);notifyPlayer(player,"protection-block-break");
        }else if(shooter instanceof org.bukkit.projectiles.BlockProjectileSource source) {
            if(crosses(claimAt(source.getBlock()),claim))event.setCancelled(true);
        }else event.setCancelled(true);
    }

    /** Armor stands, boats, minecarts and end crystals; paintings, item frames and cushions arrive as hanging entities. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent event) {
        Player player = event.getPlayer();
        if (player == null) return;
        ClaimData claim = claimAt(event.getEntity().getLocation());
        if (claim == null || plugin.getAccessManager().allows(player, claim, "build") || plugin.getAccessManager().allows(player, claim, "entities")) return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player, "protection-entity");
    }

    /** Fish, axolotls, tadpoles and other entities taken away in a bucket. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEntity(PlayerBucketEntityEvent event) {
        denyEntity(event, event.getPlayer(), event.getEntity());
    }

    /** A fishing rod drags animals, armor stands and item frames out of a claim. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_ENTITY || event.getCaught() == null || !guarded(event.getCaught())) return;
        denyEntity(event, event.getPlayer(), event.getCaught());
    }

    private void denyEntity(org.bukkit.event.Cancellable event, Player player, Entity entity) {
        ClaimData claim = claimAt(entity.getLocation());
        if (claim == null || plugin.getAccessManager().allows(player, claim, "entities")) return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player, "protection-entity");
    }

    /** visitor-pickup off: visitors leave the claim's dropped items alone. Items they dropped themselves stay theirs. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        ClaimData claim = claimAt(event.getItem().getLocation());
        if (claim == null || claim.canManage(player.getUniqueId()) || plugin.getAccessManager().enabled(claim, "visitor-pickup")) return;
        if (player.getUniqueId().equals(event.getItem().getThrower()) || plugin.getAccessManager().member(player, claim)) return;
        // The event repeats every tick while the player stands on the item, so it stays silent.
        event.setCancelled(true);
    }

    /**
     * Copper golems carry items between chests on their own. A golem standing outside a claim may not use the chests inside
     * it, like a hopper across the border. Paper 1.21.9 and newer have this event; its two methods are passed in by name.
     */
    public boolean blocksTransport(Entity carrier, Block container) {
        return settings().crossOwnerHoppers && crosses(claimAt(carrier.getLocation()), claimAt(container));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        Entity entity = event.getRightClicked();
        ClaimData claim = claimAt(entity.getLocation());
        if (claim == null || entity instanceof Player)
            return;
        if (plugin.getAccessManager().allows(player, claim, "entities"))
            return;

        if (guarded(entity)) {
            event.setCancelled(true);
            plugin.getMessageManager().sendPrefixed(player,"protection-entity");
        }
    }

    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void interactAtEntity(PlayerInteractAtEntityEvent event) { onPlayerInteractEntity(event); }

    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void leash(PlayerLeashEntityEvent event) {
        ClaimData claim=claimAt(event.getEntity().getLocation());
        if(!plugin.getAccessManager().allows(event.getPlayer(),claim,"entities"))event.setCancelled(true);
    }

    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void unleash(PlayerUnleashEntityEvent event) {
        ClaimData claim=claimAt(event.getEntity().getLocation());
        if(!plugin.getAccessManager().allows(event.getPlayer(),claim,"entities"))event.setCancelled(true);
    }

    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void vehicleEnter(VehicleEnterEvent event) {
        if(!(event.getEntered() instanceof Player player))return;
        ClaimData claim=claimAt(event.getVehicle().getLocation());
        if(!plugin.getAccessManager().allows(player,claim,"entities"))event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        Player player = event.getPlayer();
        ClaimData claim = claimAt(event.getRightClicked().getLocation());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "entities"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-entity");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        Player player = getPlayerAttacker(event.getAttacker());
        if (player == null) return;
        ClaimData claim = claimAt(event.getVehicle().getLocation());
        if (claim == null)
            return;
        if (plugin.getAccessManager().allows(player, claim, "entities"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(player,"protection-entity");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        boolean pearl = event.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL;
        if (!pearl && event.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT)
            return;
        if (event.getTo() == null)
            return;
        Location destination=event.getTo();
        ClaimData claim = plugin.getPlatformTasks().isRegionThreaded()
                ?plugin.getClaimManager().getClaimAt(destination.getWorld().getName(),destination.getBlockX()>>4,destination.getBlockZ()>>4)
                :claimAt(destination);
        if (claim == null)
            return;
        if (pearl ? mayPearlInto(event.getPlayer(), claim) : plugin.getAccessManager().allows(event.getPlayer(), claim, "build"))
            return;
        event.setCancelled(true);
        plugin.getMessageManager().sendPrefixed(event.getPlayer(),pearl ? "protection-pearl" : "protection-entity");
    }

    /** visitor-pearls off: pearls are for the claim's own people. */
    private boolean mayPearlInto(Player player, ClaimData claim) {
        return plugin.getAccessManager().enabled(claim, "visitor-pearls") || plugin.getAccessManager().member(player, claim);
    }

    /** Folia sends no teleport event for ender pearls, so the pearl is stopped where it lands. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPearlLand(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof EnderPearl pearl) || !plugin.getPlatformTasks().isRegionThreaded()
                || !(pearl.getShooter() instanceof Player player))
            return;
        Location at = pearl.getLocation();
        ClaimData claim = plugin.getClaimManager().getClaimAt(at.getWorld().getName(), at.getBlockX() >> 4, at.getBlockZ() >> 4);
        if (claim == null || mayPearlInto(player, claim))
            return;
        event.setCancelled(true);
        pearl.remove();
        plugin.getMessageManager().sendPrefixed(player, "protection-pearl");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        Entity entity = event.getEntity();
        if (entity instanceof Player)
            return;
        if(event.getDamager() instanceof Projectile projectile
                &&projectile.getShooter() instanceof org.bukkit.projectiles.BlockProjectileSource source&&guarded(entity)) {
            ClaimData target=claimAt(entity.getLocation());
            ClaimData origin=claimAt(source.getBlock());
            if(target!=null&&crosses(origin,target)){event.setCancelled(true);return;}
        }
        if(entity instanceof Villager) {
            Player attacker=getPlayerAttacker(event.getDamager());
            ClaimData claim=claimAt(entity.getLocation());
            if(attacker!=null&&claim!=null&&!plugin.getAccessManager().bypass(attacker)
                    &&(!plugin.getAccessManager().enabled(claim,"villager-player-damage")||!plugin.getAccessManager().allows(attacker,claim,"entities"))) {
                event.setCancelled(true);plugin.getMessageManager().sendPrefixed(attacker,"protection-villager");
            }
            return;
        }

        // Boats and minecarts are handled by onVehicleDestroy.
        if ((!(entity instanceof Vehicle) || entity instanceof LivingEntity) && guarded(entity)) {

            Player attacker = getPlayerAttacker(event.getDamager());
            if (attacker == null)
                return;

            ClaimData claim = claimAt(entity.getLocation());
            if (claim == null)
                return;
            if (plugin.getAccessManager().allows(attacker, claim, "entities"))
                return;
            event.setCancelled(true);
            plugin.getMessageManager().sendPrefixed(attacker,"protection-entity");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteractPhysical(PlayerInteractEvent event) {
        if (event.getAction() != Action.PHYSICAL)
            return;
        if (event.getClickedBlock() == null)
            return;

        String typeName = event.getClickedBlock().getType().name();
        if(typeName.contains("PRESSURE")) {
            ClaimData claim=claimAt(event.getClickedBlock());
            if(!plugin.getAccessManager().allows(event.getPlayer(),claim,"redstone"))event.setCancelled(true);
            return;
        }
        if (dev.dyclaim.platform.core.TypeRules.trampled(typeName)) {
            if(typeName.equals("FARMLAND")&&!settings().farmlandVisitors)return;
            Player player = event.getPlayer();
            ClaimData claim = claimAt(event.getClickedBlock());
            if (claim == null)
                return;
            if (plugin.getAccessManager().allows(player, claim, "build"))
                return;
            event.setCancelled(true);
        }
    }

    public static boolean crosses(ClaimData source,ClaimData destination) {
        if(source==null&&destination==null)return false;
        return source==null||destination==null||!source.getOwnerUUID().equals(destination.getOwnerUUID());
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void dispense(BlockDispenseEvent event) {
        if(!settings().crossOwnerDispensers)return;
        if(!(event.getBlock().getBlockData() instanceof Directional facing))return;
        ClaimData source=claimAt(event.getBlock());
        ClaimData destination=claimAt(event.getBlock().getRelative(facing.getFacing()));
        if(crosses(source,destination))event.setCancelled(true);
    }
    private void filterGrowth(ClaimData from,Player player,java.util.List<BlockState> blocks) {
        if(!settings().externalGrowth)return;
        blocks.removeIf(state->{
            ClaimData to=claimAt(state.getBlock());
            return to!=null&&(player!=null?!plugin.getAccessManager().allows(player,to,"build"):crosses(from,to));
        });
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void structureGrow(StructureGrowEvent event) { filterGrowth(claimAt(event.getLocation()),event.getPlayer(),event.getBlocks()); }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void fertilize(BlockFertilizeEvent event) { filterGrowth(claimAt(event.getBlock()),event.getPlayer(),event.getBlocks()); }
    private boolean blocksPvp(Player attacker, Player victim) {
        if(!plugin.getAccessManager().actorKnown(attacker)||!plugin.getAccessManager().actorKnown(victim))return true;
        if(plugin.getAccessManager().bypass(attacker))return false;
        ClaimData from=plugin.getAccessManager().actorClaim(attacker);
        ClaimData to=plugin.getAccessManager().actorClaim(victim);
        return (from!=null&&!plugin.getAccessManager().enabled(from,"pvp"))
                ||(to!=null&&!plugin.getAccessManager().enabled(to,"pvp"));
    }
    private void notifyPlayer(Player player,String key){
        Runnable message=()->{if(player.isOnline())plugin.getMessageManager().sendPrefixed(player,key);};
        var tasks=plugin.getPlatformTasks();
        if(tasks.isRegionThreaded()&&!tasks.ownsEntity(player))tasks.playerLater(player,message,1);else message.run();
    }
    private boolean harmful(java.util.Collection<org.bukkit.potion.PotionEffect> effects) {
        return effects.stream().anyMatch(effect->HARMFUL_EFFECTS.contains(effect.getType().getName()));
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void potionSplash(PotionSplashEvent event) {
        if(!(event.getPotion().getShooter() instanceof Player attacker)||!harmful(event.getPotion().getEffects()))return;
        for(LivingEntity entity:event.getAffectedEntities()) {
            if(entity instanceof Player victim&&attacker!=victim&&blocksPvp(attacker,victim))event.setIntensity(victim,0);
        }
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true)
    public void lingeringPotion(AreaEffectCloudApplyEvent event) {
        AreaEffectCloud cloud=event.getEntity();
        if(!(cloud.getSource() instanceof Player attacker))return;
        java.util.List<org.bukkit.potion.PotionEffect> effects=new java.util.ArrayList<>(cloud.getCustomEffects());
        if(cloud.getBasePotionType()!=null)effects.addAll(cloud.getBasePotionType().getPotionEffects());
        if(!harmful(effects))return;
        event.getAffectedEntities().removeIf(entity->entity instanceof Player victim&&attacker!=victim&&blocksPvp(attacker,victim));
    }
    /** True only for an inventory that sits in a storage block; minecarts, boats and animals never count. */
    private boolean storageBlock(Inventory inventory){Location loc=inventory.getLocation();return loc!=null&&dev.dyclaim.manager.AccessManager.isStorage(loc.getBlock().getType().name());}
    private ClaimData inventoryClaim(Inventory inventory){Location loc=inventory.getLocation();return loc==null?null:claimAt(loc);}
    private static boolean sameChunk(Location a,Location b){
        return a!=null&&b!=null&&a.getWorld()==b.getWorld()&&(a.getBlockX()>>4)==(b.getBlockX()>>4)&&(a.getBlockZ()>>4)==(b.getBlockZ()>>4);
    }
    private java.util.List<Inventory> inventoryParts(Inventory inventory) {
        if(inventory instanceof DoubleChestInventory chest)return java.util.List.of(chest.getLeftSide(),chest.getRightSide());
        return java.util.List.of(inventory);
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void inventoryOpen(InventoryOpenEvent event) {
        if(!(event.getPlayer() instanceof Player player))return;
        for(Inventory part:inventoryParts(event.getInventory())) {
            ClaimData claim=inventoryClaim(part);
            if(plugin.getAccessManager().allows(player,claim,"containers"))continue;
            if(claim!=null&&plugin.getAccessManager().enabled(claim,"visitor-containers")&&storageBlock(part))continue;
            event.setCancelled(true);return;
        }
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void hopper(InventoryMoveItemEvent event) {
        if(!settings().crossOwnerHoppers)return;
        Inventory from=event.getSource(),to=event.getDestination();
        // Most hopper moves stay inside one chunk, which always belongs to one claim; those need no claim lookup.
        if(!(from instanceof DoubleChestInventory)&&!(to instanceof DoubleChestInventory)&&sameChunk(from.getLocation(),to.getLocation()))return;
        for(Inventory source:inventoryParts(from))for(Inventory target:inventoryParts(to))
            if(crosses(inventoryClaim(source),inventoryClaim(target))){event.setCancelled(true);return;}
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void hopperPickup(InventoryPickupItemEvent event) {
        if(!settings().crossOwnerHoppers)return;
        for(Inventory part:inventoryParts(event.getInventory()))
            if(crosses(inventoryClaim(part),claimAt(event.getItem().getLocation()))){event.setCancelled(true);return;}
    }
    @EventHandler(priority=EventPriority.HIGH,ignoreCancelled=true) public void burn(BlockBurnEvent event){
        if(settings().externalFire&&fireBlocked(claimAt(event.getBlock())))event.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGH) public void redstone(BlockRedstoneEvent event){
        if(event.getNewCurrent()<=event.getOldCurrent()||!settings().externalRedstone)return;
        ClaimData target=claimAt(event.getBlock());if(target==null)return;
        for(org.bukkit.block.BlockFace face:POWER_FACES) {
            Block neighbor=event.getBlock().getRelative(face);
            if(neighbor.getBlockPower()>0&&crosses(claimAt(neighbor),target)){event.setNewCurrent(event.getOldCurrent());return;}
        }
    }
}
