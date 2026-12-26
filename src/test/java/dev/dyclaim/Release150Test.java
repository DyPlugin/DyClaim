package dev.dyclaim;

import dev.dyclaim.command.ClaimCommand;
import dev.dyclaim.listener.ClaimProtectionListener;
import dev.dyclaim.manager.*;
import dev.dyclaim.model.ClaimData;
import dev.dyclaim.platform.core.TypeRules;
import dev.dyclaim.util.OfflineNames;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.inventory.*;
import org.bukkit.projectiles.BlockProjectileSource;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 1.5.0: Minecraft 26.4 types, radius claims, unstuck, visitor log, three visitor settings, type lists and fixes. */
class Release150Test extends ManagerFixture {
    private static final List<String> COMMANDS=List.of("radius","unstuck","visitors","redstone","pickup","pearls");
    private Location at(Chunk chunk){return TestBlocks.at(mock(Location.class),chunk);}
    private Block block(Material type,Chunk chunk){Block b=TestBlocks.at(mock(Block.class),chunk);when(b.getType()).thenReturn(type);return b;}
    private <T extends Entity> T entity(Class<T> kind,EntityType type,Chunk chunk){T e=mock(kind);Location l=at(chunk);when(e.getType()).thenReturn(type);when(e.getLocation()).thenReturn(l);return e;}
    private List<String> sent(Player p){var captor=org.mockito.ArgumentCaptor.forClass(String.class);verify(p,atLeast(0)).sendMessage(captor.capture());return captor.getAllValues();}
    private void messagesWithPlaceholdersReturnTheirKey(){
        when(plugin.getMessageManager().getMessage(any(org.bukkit.command.CommandSender.class),anyString(),anyMap())).thenAnswer(i->i.getArgument(1));
        when(plugin.getMessageManager().getPrefix()).thenReturn("");
    }
    private static TypeRules builtIn(){return new TypeRules(List.of(),List.of(),List.of(),List.of());}
    private PlayerInteractEvent click(Player p,Block b,Material item){
        return new PlayerInteractEvent(p,Action.RIGHT_CLICK_BLOCK,item==null?null:stack(item),b,BlockFace.UP);
    }
    private ItemStack stack(Material type){ItemStack s=mock(ItemStack.class);when(s.getType()).thenReturn(type);return s;}
    private void drain(){while(!timers.isEmpty()){var due=List.copyOf(timers);timers.clear();due.forEach(Runnable::run);}}

    // Blocks, items and entities added after 1.20
    @Test void blocksAddedAfterMinecraft120AreProtectedByName(){
        TypeRules rules=builtIn();
        for(String type:List.of("CRAFTER","OAK_SHELF","POPLAR_SHELF","COPPER_CHEST","WAXED_OXIDIZED_COPPER_CHEST","POPLAR_DOOR","POPLAR_BUTTON","PALE_OAK_TRAPDOOR","STRAW_BED","POPLAR_HANGING_SIGN"))
            assertTrue(rules.use(type).guarded(),type);
        assertEquals("build",rules.use("WAXED_COPPER_GOLEM_STATUE").right());assertTrue(rules.use("WAXED_COPPER_GOLEM_STATUE").guarded());
        for(String type:List.of("COPPER_CHEST","EXPOSED_COPPER_CHEST","CRAFTER","RED_SHULKER_BOX","SMOKER"))assertTrue(rules.use(type).storage(),type);
        for(String type:List.of("OAK_SHELF","ENDER_CHEST","CHISELED_BOOKSHELF"))assertFalse(rules.use(type).storage(),type);
        for(String type:List.of("STONE","BEDROCK","SHELF_MUSHROOM","POPLAR_PLANKS","BRITTLE_ICE","BOOKSHELF"))assertFalse(rules.use(type).guarded(),type);
        for(String type:List.of("ALLAY","COPPER_GOLEM","HAPPY_GHAST","SULFUR_CUBE","CUSHION","MANNEQUIN","NAUTILUS","END_CRYSTAL"))assertEquals(1,rules.entity(type),type);
        for(String type:List.of("CREAKING","BREEZE","FROSTBITE","ZOMBIE_NAUTILUS"))assertEquals(0,rules.entity(type),type);
        assertTrue(TypeRules.trampled("BRITTLE_ICE"));assertTrue(TypeRules.hazard("SULFUR_SPIKE"));assertTrue(TypeRules.hazard("ICICLE"));
    }
    @Test void everyRightThatGuardedA140BlockStaysTheSame(){
        TypeRules rules=builtIn();
        Map<String,String> before=Map.of("OAK_DOOR","doors","OAK_FENCE_GATE","doors","OAK_TRAPDOOR","trapdoors","STONE_BUTTON","redstone","LEVER","redstone","COMPARATOR","redstone","CHEST","containers","ANVIL","containers","CHISELED_BOOKSHELF","containers","RED_BED","containers");
        before.forEach((type,right)->{assertEquals(right,rules.use(type).right(),type);assertTrue(rules.use(type).guarded(),type);});
    }
    @Test void itemsThatChangeABlockNeedTheBuildRight(){
        for(String[] pair:new String[][]{{"FLINT_AND_STEEL","TNT"},{"FIRE_CHARGE","RED_CANDLE"},{"BRUSH","SUSPICIOUS_SAND"},{"IRON_AXE","OXIDIZED_LIGHTNING_ROD"},{"IRON_AXE","POPLAR_LOG"},{"HONEYCOMB","COPPER_BARS"},
                {"GLASS_BOTTLE","BEEHIVE"},{"SHEARS","CAVE_VINES"},{"ENDER_EYE","END_PORTAL_FRAME"},{"FROSTBITE_SPAWN_EGG","STONE"},{"BONE_MEAL","GRASS_BLOCK"}})assertTrue(TypeRules.modifies(pair[0],pair[1]),pair[0]+" on "+pair[1]);
        for(String[] pair:new String[][]{{"FLINT_AND_STEEL","STONE"},{"BRUSH","SAND"},{"APPLE","TNT"},{"BONE_MEAL","CHEST"}})assertFalse(TypeRules.modifies(pair[0],pair[1]),pair[0]+" on "+pair[1]);
    }
    @Test void visitorsCannotUseTheNewlyCoveredBlocksButTheOwnerCan(){
        Chunk home=chunk(0,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);var listener=new ClaimProtectionListener(plugin);
        for(Material type:List.of(Material.CRAFTER,Material.FLOWER_POT,Material.POTTED_CACTUS,Material.CAKE,Material.CANDLE,Material.WATER_CAULDRON,Material.SWEET_BERRY_BUSH,Material.DAYLIGHT_DETECTOR,Material.SMOKER)){
            var denied=click(visitor,block(type,home),null);listener.onPlayerInteract(denied);assertEquals(org.bukkit.event.Event.Result.DENY,denied.useInteractedBlock(),type.name());
            var allowed=click(owner,block(type,home),null);listener.onPlayerInteract(allowed);assertNotEquals(org.bukkit.event.Event.Result.DENY,allowed.useInteractedBlock(),type.name());
        }
        var tnt=click(visitor,block(Material.TNT,home),Material.FLINT_AND_STEEL);listener.onPlayerInteract(tnt);assertEquals(org.bukkit.event.Event.Result.DENY,tnt.useInteractedBlock());
        var stone=click(visitor,block(Material.STONE,home),null);listener.onPlayerInteract(stone);assertNotEquals(org.bukkit.event.Event.Result.DENY,stone.useInteractedBlock());
        var bedrock=click(visitor,block(Material.BEDROCK,home),null);listener.onPlayerInteract(bedrock);assertNotEquals(org.bukkit.event.Event.Result.DENY,bedrock.useInteractedBlock(),"BED also matched bedrock");
    }
    @Test void visitorContainersAlsoOpensCrafters(){
        Chunk home=chunk(0,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);claims.getClaimAt(home).setChoice("visitor-containers",true);
        var open=click(visitor,block(Material.CRAFTER,home),null);new ClaimProtectionListener(plugin).onPlayerInteract(open);assertNotEquals(org.bukkit.event.Event.Result.DENY,open.useInteractedBlock());
    }
    @Test void mobsWithoutTheAnimalInterfaceAreProtected(){
        Chunk home=chunk(0,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);var listener=new ClaimProtectionListener(plugin);
        for(Entity target:List.of(entity(Allay.class,EntityType.ALLAY,home),entity(IronGolem.class,EntityType.IRON_GOLEM,home),entity(Cod.class,EntityType.COD,home),entity(EnderCrystal.class,EntityType.ENDER_CRYSTAL,home))){
            var use=new PlayerInteractEntityEvent(visitor,target);listener.onPlayerInteractEntity(use);assertTrue(use.isCancelled());
            var hit=hit(visitor,target);listener.onEntityDamage(hit);verify(hit).setCancelled(true);
            var own=hit(owner,target);listener.onEntityDamage(own);verify(own,never()).setCancelled(true);
        }
        var zombie=hit(visitor,entity(Zombie.class,EntityType.ZOMBIE,home));listener.onEntityDamage(zombie);verify(zombie,never()).setCancelled(anyBoolean());
        var boat=hit(visitor,entity(Boat.class,EntityType.BOAT,home));listener.onEntityDamage(boat);verify(boat,never()).setCancelled(anyBoolean());
    }
    private EntityDamageByEntityEvent hit(Entity attacker,Entity target){
        var event=mock(EntityDamageByEntityEvent.class);when(event.getEntity()).thenReturn(target);when(event.getDamager()).thenReturn(attacker);when(event.getCause()).thenReturn(EntityDamageEvent.DamageCause.ENTITY_ATTACK);return event;
    }
    @Test void bucketsRodsAndPlacedEntitiesFollowTheClaim(){
        Chunk home=chunk(0,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);var listener=new ClaimProtectionListener(plugin);
        Entity fish=entity(Cod.class,EntityType.COD,home),cow=entity(Cow.class,EntityType.COW,home),item=entity(Item.class,EntityType.DROPPED_ITEM,home);
        for(Player p:List.of(visitor,owner)){
            boolean denied=p==visitor;
            var bucket=new PlayerBucketEntityEvent(p,fish,stack(Material.WATER_BUCKET),stack(Material.COD_BUCKET),EquipmentSlot.HAND);listener.onBucketEntity(bucket);assertEquals(denied,bucket.isCancelled());
            var rod=new PlayerFishEvent(p,cow,mock(FishHook.class),PlayerFishEvent.State.CAUGHT_ENTITY);listener.onFish(rod);assertEquals(denied,rod.isCancelled());
            var stand=new EntityPlaceEvent(entity(ArmorStand.class,EntityType.ARMOR_STAND,home),p,block(Material.STONE,home),BlockFace.UP);listener.onEntityPlace(stand);assertEquals(denied,stand.isCancelled());
        }
        var loot=new PlayerFishEvent(visitor,item,mock(FishHook.class),PlayerFishEvent.State.CAUGHT_ENTITY);listener.onFish(loot);assertFalse(loot.isCancelled());
    }
    @Test void projectilesCannotChangeClaimedBlocksForVisitorsOrMobs(){
        Chunk home=chunk(0,0),wild=chunk(1,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);var listener=new ClaimProtectionListener(plugin);
        Block inside=block(Material.STONE,home),outside=block(Material.STONE,wild),pot=block(Material.DECORATED_POT,home);
        BlockProjectileSource near=mock(BlockProjectileSource.class),far=mock(BlockProjectileSource.class);when(near.getBlock()).thenReturn(inside);when(far.getBlock()).thenReturn(outside);
        Map<org.bukkit.projectiles.ProjectileSource,Boolean> shooters=new LinkedHashMap<>();shooters.put(owner,false);shooters.put(visitor,true);shooters.put(mock(Skeleton.class),true);shooters.put(near,false);shooters.put(far,true);
        shooters.forEach((shooter,denied)->{
            Arrow arrow=mock(Arrow.class);when(arrow.getShooter()).thenReturn(shooter);
            var event=mock(EntityChangeBlockEvent.class);when(event.getEntity()).thenReturn(arrow);when(event.getBlock()).thenReturn(pot);
            listener.onEntityChangeBlock(event);verify(event,times(denied?1:0)).setCancelled(true);
        });
        verify(visitor).sendMessage("protection-block-break");
    }
    @Test void copperGolemsOutsideCannotUseChestsInside(){
        Chunk home=chunk(0,0),wild=chunk(1,0);Player owner=player("Owner",home);claims.claimChunk(owner,home);var listener=new ClaimProtectionListener(plugin);
        Entity outside=entity(Entity.class,null,wild),inside=entity(Entity.class,null,home);Block chest=block(Material.CHEST,home);
        assertTrue(listener.blocksTransport(outside,chest));assertFalse(listener.blocksTransport(inside,chest));
        values.set("protection.boundaries.block-cross-owner-hoppers",false);assertFalse(listener.blocksTransport(outside,chest));
    }

    // protection.type-lists
    @Test void typeListsAddAndOpenBlocksAndEntitiesIncludingPatterns(){
        TypeRules rules=new TypeRules(List.of("minecraft:vault","*_PLANKS"),List.of("cake","*_SHELF"),List.of("ARMADILLO","ZOMBIE"),List.of("SNOWMAN","CO*"));
        assertTrue(rules.use("VAULT").guarded());assertTrue(rules.use("OAK_PLANKS").guarded());assertFalse(rules.use("CAKE").guarded());assertFalse(rules.use("OAK_SHELF").guarded());assertTrue(rules.use("CHEST").guarded());
        assertEquals(1,rules.entity("ZOMBIE"));assertEquals(-1,rules.entity("SNOW_GOLEM"));assertEquals(-1,rules.entity("COPPER_GOLEM"));assertEquals(1,rules.entity("ALLAY"));
        Chunk home=chunk(0,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);
        values.set("protection.type-lists.open-blocks",List.of("CHEST"));values.set("protection.type-lists.open-entities",List.of("COW"));var listener=new ClaimProtectionListener(plugin);
        var chest=click(visitor,block(Material.CHEST,home),null);listener.onPlayerInteract(chest);assertNotEquals(org.bukkit.event.Event.Result.DENY,chest.useInteractedBlock());
        var cow=new PlayerInteractEntityEvent(visitor,entity(Cow.class,EntityType.COW,home));listener.onPlayerInteractEntity(cow);assertFalse(cow.isCancelled());
    }
    @Test void renamedMobsStayOnTheCleanupExclusionList(){
        // SNOWMAN became SNOW_GOLEM in 1.20.5; the list compared the old word with the new name and removed the golem.
        var names=new TypeRules.Names(List.of("SNOWMAN","MOOSHROOM"));
        assertTrue(names.contains("SNOW_GOLEM"));assertTrue(names.contains("SNOWMAN"));assertTrue(names.contains("MUSHROOM_COW"));assertFalse(names.contains("COW"));
    }
    @Test void validatorAcceptsUnknownTypeNamesAndRejectsBadValues() throws Exception {
        YamlConfiguration valid=load("config.yml");ConfigManager.validate(valid);
        valid.set("protection.mobs.remove-on-entry.excluded-types",List.of("SULFUR_CUBE","COPPER_GOLEM"));valid.set("protection.type-lists.open-blocks",List.of("*_SHELF","minecraft:icicle"));
        ConfigManager.validate(valid);
        Map<String,Object> bad=Map.of("claim-radius.maximum-radius",6,"unstuck.warmup-seconds",-1,"unstuck.cooldown-seconds",90000,"visitor-log.entries",0,"protection.type-lists.open-blocks",List.of("CA KE"),
                "protection.type-lists.protect-entities","COW","protection.mobs.remove-on-entry.included-types",List.of("*"),"visitor-log.enabled","maybe","protection.visitor-pickup.player-toggle","yes");
        for(var entry:bad.entrySet()){YamlConfiguration copy=new YamlConfiguration();copy.loadFromString(valid.saveToString());copy.setDefaults(load("config.yml"));copy.set(entry.getKey(),entry.getValue());assertThrows(RuntimeException.class,()->ConfigManager.validate(copy),entry.getKey());}
        assertFalse(valid.getBoolean("visitor-log.enabled"));assertTrue(valid.getBoolean("protection.visitor-pickup.default"));assertTrue(valid.getBoolean("protection.visitor-pearls.default"));assertFalse(valid.getBoolean("protection.visitor-redstone.default"));
    }

    // Visitor settings
    @Test void redstonePickupAndPearlSettingsKeepOldBehaviourUntilToggled(){
        Chunk home=chunk(0,0),wild=chunk(1,0);Player owner=player("Owner",home),visitor=player("Visitor",home),friend=player("Friend",home);claims.claimChunk(owner,home);ClaimData claim=claims.getClaimAt(home);claim.grant(friend.getUniqueId(),0);var listener=new ClaimProtectionListener(plugin);
        var press=click(visitor,block(Material.STONE_BUTTON,home),null);listener.onPlayerInteract(press);assertEquals(org.bukkit.event.Event.Result.DENY,press.useInteractedBlock());
        assertFalse(pickup(listener,visitor,home,null));assertFalse(pearl(listener,visitor,wild,home));
        for(String word:List.of("kızıltaş","pickup","inci"))features.handle(owner,new String[]{word});
        press=click(visitor,block(Material.STONE_BUTTON,home),null);listener.onPlayerInteract(press);assertNotEquals(org.bukkit.event.Event.Result.DENY,press.useInteractedBlock());
        assertTrue(pickup(listener,visitor,home,null));assertFalse(pickup(listener,visitor,home,visitor.getUniqueId()),"own drops can be taken back");
        assertFalse(pickup(listener,owner,home,null));assertFalse(pickup(listener,friend,home,null));
        assertTrue(pearl(listener,visitor,wild,home));verify(visitor).sendMessage("protection-pearl");assertFalse(pearl(listener,friend,wild,home));assertFalse(pearl(listener,visitor,home,wild));
        values.set("protection.visitor-pearls.forced-value",true);assertFalse(pearl(listener,visitor,wild,home));
        clearInvocations(owner);features.handle(owner,new String[]{"pearls"});verify(owner).sendMessage("setting-locked");
    }
    private boolean pickup(ClaimProtectionListener listener,Player p,Chunk where,UUID thrower){
        Item item=entity(Item.class,EntityType.DROPPED_ITEM,where);when(item.getThrower()).thenReturn(thrower);var event=new EntityPickupItemEvent(p,item,0);listener.onPickup(event);return event.isCancelled();
    }
    private boolean pearl(ClaimProtectionListener listener,Player p,Chunk from,Chunk to){
        var event=new PlayerTeleportEvent(p,at(from),at(to),PlayerTeleportEvent.TeleportCause.ENDER_PEARL);listener.onPlayerTeleport(event);return event.isCancelled();
    }

    @Test void onFoliaThePearlItselfIsStoppedWhereItLands(){
        Chunk home=chunk(0,0),wild=chunk(5,5);Player owner=player("Owner",home),visitor=player("Visitor",wild);claims.claimChunk(owner,home);
        ClaimProtectionListener listener=new ClaimProtectionListener(plugin);values.set("protection.visitor-pearls.forced-value",false);values.set("protection.visitor-pearls.default",false);
        assertFalse(lands(listener,visitor,home),"other servers use the teleport event");
        var regions=mock(dev.dyclaim.platform.PlatformTasks.class);when(regions.isRegionThreaded()).thenReturn(true);when(plugin.getPlatformTasks()).thenReturn(regions);
        assertTrue(lands(listener,visitor,home));verify(visitor).sendMessage("protection-pearl");
        assertFalse(lands(listener,owner,home));assertFalse(lands(listener,visitor,wild));
    }
    private boolean lands(ClaimProtectionListener listener,Player p,Chunk where){
        EnderPearl pearl=entity(EnderPearl.class,EntityType.ENDER_PEARL,where);when(pearl.getShooter()).thenReturn(p);
        var event=new org.bukkit.event.entity.ProjectileHitEvent(pearl);listener.onPearlLand(event);verify(pearl,event.isCancelled()?times(1):never()).remove();return event.isCancelled();
    }

    // /claim radius
    private Player area(String name){
        for(int x=-3;x<=3;x++)for(int z=-3;z<=3;z++)chunk(x,z);
        values.set("claim.max-claims-per-player",100);values.set("economy.claim-price",10.0);when(config.getClaimPrice()).thenReturn(10.0);return player(name,world.getChunkAt(0,0));
    }
    @Test void radiusClaimsEveryFreeChunkOncePaysPerChunkAndWaitsOnceForEach(){
        messagesWithPlaceholdersReturnTheirKey();Player p=area("Owner"),other=player("Other",chunk(1,1));claims.claimChunk(other,world.getChunkAt(1,1));
        features.handle(p,new String[]{"radius","1"});verify(p).sendMessage("radius-confirm");assertEquals(0,claims.getPlayerClaimCount(p.getUniqueId()));
        timers.clear();assertTrue(confirmations.confirm(p.getUniqueId()));drain();
        assertEquals(8,claims.getPlayerClaimCount(p.getUniqueId()));assertEquals(other.getUniqueId(),claims.getClaimAt("world",1,1).getOwnerUUID());
        verify(economy,times(8)).withdraw(p.getUniqueId(),10.0);verify(p).sendMessage("radius-done");verify(plugin.getCooldownManager()).setCooldown(p.getUniqueId(),8);
        clearInvocations(p);features.handle(p,new String[]{"yarıçap","1"});verify(p).sendMessage("radius-nothing");
    }
    @Test void radiusStopsAtTheClaimLimitAndTakesTheNearestChunks(){
        Player p=area("Owner");values.set("claim.max-claims-per-player",3);values.set("confirmations.required.claim",false);
        features.handle(p,new String[]{"radius","2"});drain();
        assertEquals(3,claims.getPlayerClaimCount(p.getUniqueId()));assertNotNull(claims.getClaimAt("world",0,0));
        for(ClaimData c:claims.getPlayerClaims(p.getUniqueId()))assertTrue(Math.max(Math.abs(c.getChunkX()),Math.abs(c.getChunkZ()))<=1);
        clearInvocations(p);features.handle(p,new String[]{"radius","1"});verify(p).sendMessage("acquire-limit");
    }
    @Test void radiusStopsWhenAPaymentFailsOrTheServerReloads(){
        Player p=area("Owner");values.set("confirmations.required.claim",false);when(economy.withdraw(any(UUID.class),anyDouble())).thenReturn(true,true,false);
        features.handle(p,new String[]{"radius","1"});drain();assertEquals(2,claims.getPlayerClaimCount(p.getUniqueId()));verify(p).sendMessage("transaction-failed");
        when(economy.withdraw(any(UUID.class),anyDouble())).thenReturn(true);timers.clear();
        features.handle(p,new String[]{"radius","1"});features.reloadTasks();drain();assertEquals(3,claims.getPlayerClaimCount(p.getUniqueId()));verify(p).sendMessage("operation-changed");
    }
    @Test void radiusChecksItsSwitchNumberMoneyAndPermission(){
        Player p=area("Owner");
        for(String[] args:new String[][]{{"radius"},{"radius","0"},{"radius","3"},{"radius","x"}}){clearInvocations(p);features.handle(p,args);verify(p).sendMessage("radius-usage");}
        when(economy.hasEnough(any(OfflinePlayer.class),anyDouble())).thenReturn(false);features.handle(p,new String[]{"radius","1"});verify(p).sendMessage("claim-no-money");
        when(p.hasPermission("dyclaim.radius")).thenReturn(false);features.handle(p,new String[]{"radius","1"});verify(p).sendMessage("no-permission");
        when(p.hasPermission("dyclaim.radius")).thenReturn(true);values.set("claim-radius.enabled",false);features.handle(p,new String[]{"radius","1"});verify(p).sendMessage("feature-disabled");
        assertEquals(0,claims.getClaimCount());
    }
    @Test void severalClaimsWaitAsLongAsClaimingThemOneByOne(){
        when(config.isCooldownEnabled()).thenReturn(true);when(config.getCooldownSeconds()).thenReturn(60);var cooldowns=new CooldownManager(plugin);UUID id=UUID.randomUUID();
        cooldowns.setCooldown(id,5);assertTrue(cooldowns.hasCooldown(id));assertTrue(cooldowns.getRemainingSeconds(id)>290&&cooldowns.getRemainingSeconds(id)<=300);
    }

    // /claim unstuck and safe exits
    private void safeWorld(){
        Block air=mock(Block.class),ground=mock(Block.class);when(air.isPassable()).thenReturn(true);when(air.getType()).thenReturn(Material.AIR);when(ground.getType()).thenReturn(Material.GRASS_BLOCK);
        when(world.isChunkLoaded(anyInt(),anyInt())).thenReturn(true);when(world.getMaxHeight()).thenReturn(320);when(world.getHighestBlockYAt(anyInt(),anyInt())).thenReturn(63);
        WorldBorder border=mock(WorldBorder.class);when(border.isInside(any())).thenReturn(true);when(world.getWorldBorder()).thenReturn(border);
        when(world.getBlockAt(any(Location.class))).thenReturn(air);when(air.getRelative(0,1,0)).thenReturn(air);when(air.getRelative(0,-1,0)).thenReturn(ground);
    }
    @Test void unstuckMovesAVisitorOutAfterTheWaitAndThenCoolsDown(){
        safeWorld();Chunk home=chunk(0,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);when(visitor.teleport(any(Location.class))).thenReturn(true);
        features.handle(owner,new String[]{"unstuck"});verify(owner).sendMessage("unstuck-not-needed");
        timers.clear();features.handle(visitor,new String[]{"kurtar"});verify(visitor).sendMessage("unstuck-warmup");verify(visitor,never()).teleport(any(Location.class));
        features.handle(visitor,new String[]{"unstuck"});verify(visitor).sendMessage("unstuck-pending");
        drain();verify(visitor).teleport(argThat((Location l)->l.getY()==64&&(l.getBlockX()>>4)!=0||(l.getBlockZ()>>4)!=0));verify(visitor).sendMessage("unstuck-success");
        features.handle(visitor,new String[]{"unstuck"});verify(visitor).sendMessage("unstuck-cooldown");
        values.set("unstuck.enabled",false);features.handle(visitor,new String[]{"unstuck"});verify(visitor).sendMessage("feature-disabled");
    }
    @Test void movingOrFightingCancelsUnstuckButTurningTheHeadDoesNot(){
        safeWorld();Chunk home=chunk(0,0);Player owner=player("Owner",home),visitor=player("Visitor",home);claims.claimChunk(owner,home);
        features.handle(visitor,new String[]{"unstuck"});Location spot=at(home);features.entry(new PlayerMoveEvent(visitor,spot,at(home)));verify(visitor,never()).sendMessage("unstuck-cancelled");
        Location step=at(home);when(step.getBlockX()).thenReturn(1);features.entry(new PlayerMoveEvent(visitor,spot,step));verify(visitor).sendMessage("unstuck-cancelled");
        features.handle(visitor,new String[]{"unstuck"});features.combat(hit(owner,visitor));verify(visitor,times(2)).sendMessage("unstuck-cancelled");
        drain();verify(visitor,never()).teleport(any(Location.class));
    }
    @Test void exitsUnderABedrockRoofAreBelowIt(){
        // Nether: 256 high, 128 usable. The highest block is the roof, so players used to be put on top of it.
        World nether=mock(World.class);when(nether.getMaxHeight()).thenReturn(256);when(nether.getLogicalHeight()).thenReturn(128);when(nether.getHighestBlockYAt(anyInt(),anyInt())).thenReturn(127);
        WorldBorder border=mock(WorldBorder.class);when(border.isInside(any())).thenReturn(true);when(nether.getWorldBorder()).thenReturn(border);
        Map<Integer,Block> column=new HashMap<>();
        for(int y=-1;y<=130;y++){Block b=mock(Block.class);boolean open=y>=40&&y<=60||y>127;Material type=open?Material.AIR:y>=122&&y<=127?Material.BEDROCK:Material.NETHERRACK;when(b.isPassable()).thenReturn(open);when(b.getType()).thenReturn(type);column.put(y,b);}
        for(int y=0;y<=129;y++)for(int d:new int[]{-1,1}){Block next=column.get(y+d);when(column.get(y).getRelative(0,d,0)).thenReturn(next);}
        when(nether.getBlockAt(anyInt(),anyInt(),anyInt())).thenAnswer(i->column.get((int)i.getArgument(1)));when(nether.getBlockAt(any(Location.class))).thenAnswer(i->column.get(((Location)i.getArgument(0)).getBlockY()));
        Location exit=TeleportManager.surface(nether,8,8);assertNotNull(exit);assertEquals(40,exit.getBlockY());assertEquals(8.5,exit.getX());
    }

    // /claim visitors
    @Test void visitorLogIsOffByDefaultAndKeepsTheNewestVisitOfEachVisitor(){
        messagesWithPlaceholdersReturnTheirKey();Chunk home=chunk(0,0),wild=chunk(1,0);Player owner=player("Owner",home);claims.claimChunk(owner,home);
        Player a=player("Anna",home),b=player("Ben",home),staff=player("Staff",home);when(staff.hasPermission("dyclaim.admin")).thenReturn(true);
        features.handle(owner,new String[]{"visitors"});verify(owner).sendMessage("feature-disabled");
        walk(a,wild,home);values.set("visitor-log.enabled",true);features.handle(owner,new String[]{"visitors"});verify(owner).sendMessage("visitor-log-empty");
        for(Player p:List.of(a,b,a,staff,owner))walk(p,wild,home);
        clearInvocations(owner);features.handle(owner,new String[]{"ziyaretçiler"});assertEquals(List.of("visitor-log-header","visitor-log-entry","visitor-log-entry"),sent(owner));
        // The list is part of state.json and is read back after a restart.
        features.save();var restarted=new FeatureManager(plugin);clearInvocations(owner);restarted.handle(owner,new String[]{"visitors"});assertEquals(3,sent(owner).size());
        values.set("visitor-log.entries",1);walk(b,wild,home);clearInvocations(owner);features.handle(owner,new String[]{"visitors"});assertEquals(2,sent(owner).size());
        values.set("visitor-log.enabled",false);features.reloadTasks();values.set("visitor-log.enabled",true);clearInvocations(owner);features.handle(owner,new String[]{"visitors"});assertEquals(List.of("visitor-log-empty"),sent(owner));
    }
    @Test void onFoliaArrivingByTeleportIsNoticedByThePlayerTimer(){
        messagesWithPlaceholdersReturnTheirKey();Chunk home=chunk(0,0),wild=chunk(5,5);Player owner=player("Owner",home),guest=player("Guest",wild);claims.claimChunk(owner,home);values.set("visitor-log.enabled",true);
        var regions=mock(dev.dyclaim.platform.PlatformTasks.class);when(regions.isRegionThreaded()).thenReturn(true);when(regions.ownsEntity(any())).thenReturn(true);when(plugin.getPlatformTasks()).thenReturn(regions);when(plugin.getFeatureManager()).thenReturn(features);
        var tick=org.mockito.ArgumentCaptor.forClass(Runnable.class);plugin.getAccessManager().watchActor(guest);verify(regions).playerTimer(eq(guest),tick.capture(),eq(1L),eq(1L));
        tick.getValue().run();features.handle(owner,new String[]{"visitors"});verify(owner).sendMessage("visitor-log-empty");
        Location inside=at(home);when(guest.getLocation()).thenReturn(inside);tick.getValue().run();clearInvocations(owner);features.handle(owner,new String[]{"visitors"});assertEquals(List.of("visitor-log-header","visitor-log-entry"),sent(owner));
    }
    private void walk(Player p,Chunk from,Chunk to){features.move(new PlayerMoveEvent(p,at(from),at(to)));}

    // Fixes
    @Test void ownProjectilesAreNoPvp(){
        Chunk home=chunk(0,0);Player owner=player("Owner",home),other=player("Other",home);claims.claimChunk(owner,home);var listener=new ClaimProtectionListener(plugin);
        EnderPearl pearl=mock(EnderPearl.class);when(pearl.getShooter()).thenReturn(owner);
        var self=hit(pearl,owner);listener.onEntityDamageByEntity(self);verify(self,never()).setCancelled(anyBoolean());verify(owner,never()).sendMessage("protection-pvp");
        var foe=hit(pearl,other);listener.onEntityDamageByEntity(foe);verify(foe).setCancelled(true);
    }
    @Test void retractingPistonsCannotDragBlocksIntoAnotherClaim(){
        Chunk mine=chunk(0,0),theirs=chunk(1,0);Player owner=player("Owner",mine),other=player("Other",theirs);claims.claimChunk(owner,mine);claims.claimChunk(other,theirs);var listener=new ClaimProtectionListener(plugin);
        Block piston=block(Material.STICKY_PISTON,mine),moved=block(Material.SLIME_BLOCK,mine),foreign=block(Material.AIR,theirs),near=block(Material.AIR,mine);
        when(moved.getRelative(BlockFace.EAST)).thenReturn(foreign);when(moved.getRelative(BlockFace.WEST)).thenReturn(near);
        var out=new BlockPistonRetractEvent(piston,List.of(moved),BlockFace.EAST);listener.onPistonRetract(out);assertTrue(out.isCancelled());
        var within=new BlockPistonRetractEvent(piston,List.of(moved),BlockFace.WEST);listener.onPistonRetract(within);assertFalse(within.isCancelled());
    }
    @Test void minecartPassengersCannotRideIntoAClosedClaim(){
        safeWorld();Chunk home=chunk(0,0),wild=chunk(1,0);Player owner=player("Owner",home),visitor=player("Visitor",wild);claims.claimChunk(owner,home);claims.getClaimAt(home).setChoice("visitor-entry",false);
        when(visitor.hasPermission("dyclaim.ban.exempt")).thenReturn(false);when(visitor.isInsideVehicle()).thenReturn(true);Minecart cart=mock(Minecart.class);when(cart.getPassengers()).thenReturn(List.of(visitor));timers.clear();
        Location inside=new Location(world,8.5,64,8.5),outside=new Location(world,24.5,64,8.5);
        features.ride(new VehicleMoveEvent(cart,outside,outside));assertTrue(timers.isEmpty());
        features.ride(new VehicleMoveEvent(cart,outside,inside));verify(visitor).sendMessage("visitor-entry-closed");
        when(visitor.getLocation()).thenReturn(inside);drain();verify(visitor).leaveVehicle();verify(visitor).teleport(any(Location.class));
        when(cart.getPassengers()).thenReturn(List.of(owner));features.ride(new VehicleMoveEvent(cart,outside,inside));assertTrue(timers.isEmpty());
    }
    @Test void trustListShowsEveryPlayerOnPages(){
        messagesWithPlaceholdersReturnTheirKey();Chunk home=chunk(0,0);Player owner=player("Owner",home);claims.claimChunk(owner,home);bukkit.when(()->Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(mock(OfflinePlayer.class));
        for(int i=0;i<25;i++)claims.getClaimAt(home).grant(UUID.randomUUID(),0);
        features.handle(owner,new String[]{"trustlist"});assertEquals(20,Collections.frequency(sent(owner),"trust-list-entry"));verify(owner).sendMessage("help-page-next");
        clearInvocations(owner);features.handle(owner,new String[]{"trustlist","2"});assertEquals(5,Collections.frequency(sent(owner),"trust-list-entry"));verify(owner).sendMessage("help-page");
    }
    @Test void turkishAdminWordsWorkWithTurkishLetters(){
        Player admin=player("Admin",chunk(0,0));player("Guest",null);when(admin.hasPermission(anyString())).thenReturn(true);
        features.handle(admin,new String[]{"admin","işlemler"});verify(admin).sendMessage("transactions-empty");
        features.handle(admin,new String[]{"admin","yasakla","Guest","kalıcı"});features.handle(admin,new String[]{"admin","yasakkaldır","Guest"});verify(admin,times(2)).sendMessage("operation-success");
        when(plugin.getMessageManager().getPreferredLanguage(admin)).thenReturn("tr");
        assertTrue(new ClaimCommand(plugin).onTabComplete(admin,null,"claim",new String[]{"admin",""}).containsAll(List.of("yasakkaldır","işlemler")));
    }

    // Speed
    @Test void hopperMovesInsideOneChunkNeedNoClaimLookup(){
        Chunk home=chunk(0,0);claims=spy(claims);when(plugin.getClaimManager()).thenReturn(claims);Inventory from=mock(Inventory.class),to=mock(Inventory.class);Location a=at(home),b=at(home);when(from.getLocation()).thenReturn(a);when(to.getLocation()).thenReturn(b);
        var event=new InventoryMoveItemEvent(from,stack(Material.STONE),to,true);new ClaimProtectionListener(plugin).hopper(event);assertFalse(event.isCancelled());
        verify(claims,never()).getClaimAt(anyString(),anyInt(),anyInt());
    }
    @Test void namesComeFromTheServerCacheBeforeTheFullPlayerList(){
        Server server=mock(Server.class);OfflinePlayer cached=mock(OfflinePlayer.class),listed=mock(OfflinePlayer.class);UUID a=UUID.randomUUID(),b=UUID.randomUUID();
        when(cached.getUniqueId()).thenReturn(a);when(cached.hasPlayedBefore()).thenReturn(true);when(listed.getUniqueId()).thenReturn(b);when(listed.getName()).thenReturn("Ben");when(server.getOfflinePlayerIfCached("Anna")).thenReturn(cached);
        assertEquals(a,OfflineNames.find(server,"Anna"));bukkit.verify(Bukkit::getOfflinePlayers,never());
        bukkit.when(Bukkit::getOfflinePlayers).thenReturn(new OfflinePlayer[]{listed});assertEquals(b,OfflineNames.find(server,"ben"));assertNull(OfflineNames.find(server,"Cem"));
    }

    // Help, completion and languages
    @Test void newCommandsAppearInHelpAndCompletionOnlyWhileTheyAreOn(){
        messagesWithPlaceholdersReturnTheirKey();Player p=player("Owner",chunk(0,0));values.set("visitor-log.enabled",true);var command=new ClaimCommand(plugin);
        for(int page=1;page<=7;page++)command.onCommand(p,null,"claim",new String[]{"help",String.valueOf(page)});
        for(String name:COMMANDS)assertTrue(sent(p).contains("help-"+name),name);
        assertTrue(command.onTabComplete(p,null,"claim",new String[]{""}).containsAll(COMMANDS));assertEquals(List.of("1","2"),command.onTabComplete(p,null,"claim",new String[]{"radius",""}));
        for(String key:List.of("claim-radius","unstuck","visitor-log"))values.set(key+".enabled",false);
        var options=command.onTabComplete(p,null,"claim",new String[]{""});for(String name:List.of("radius","unstuck","visitors"))assertFalse(options.contains(name),name);
        when(plugin.getMessageManager().getPreferredLanguage(p)).thenReturn("tr");assertTrue(command.onTabComplete(p,null,"claim",new String[]{""}).containsAll(List.of("kızıltaş","toplama","inci")));
    }
    @Test void everyLanguageHasTheNewTextsWithTheSamePlaceholders() throws Exception {
        Pattern placeholder=Pattern.compile("\\{[^}]+}");YamlConfiguration en=load("messages_en.yml");List<String> keys=new ArrayList<>(en.getKeys(false));
        assertTrue(keys.containsAll(List.of("radius-done","unstuck-success","visitor-log-entry","protection-pearl","setting-visitor-pickup")));
        for(String lang:MessageManager.LANGUAGES){
            YamlConfiguration messages=load("messages_"+lang+".yml");assertEquals(new HashSet<>(keys),messages.getKeys(false),lang);
            for(String key:keys.subList(keys.indexOf("help-radius"),keys.size()))assertEquals(new TreeSet<>(placeholder.matcher(en.getString(key)).results().map(r->r.group()).toList()),new TreeSet<>(placeholder.matcher(messages.getString(key)).results().map(r->r.group()).toList()),lang+":"+key);
            for(String name:COMMANDS)assertTrue(messages.getString("help-"+name).matches("&6/claim [^\\r\\n]+ &7- .+"),lang+":"+name);
        }
        assertTrue(load("messages_tr.yml").getString("admin-help-unban").contains("yasakkaldır"));
        assertTrue(load("message-history_tr.yml").getStringList("admin-help-unban").stream().anyMatch(text->text.contains("yasakkaldir")));
    }
    private YamlConfiguration load(String resource) throws Exception {var config=new YamlConfiguration();config.loadFromString(new String(getClass().getResourceAsStream("/"+resource).readAllBytes(),StandardCharsets.UTF_8));return config;}
}
