package dev.dyclaim;

import dev.dyclaim.command.ClaimCommand;
import dev.dyclaim.listener.ClaimProtectionListener;
import dev.dyclaim.listener.PlayerListener;
import dev.dyclaim.manager.*;
import dev.dyclaim.model.ClaimData;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 1.4.0: faster lookups, fixes, the claim map, trust in all claims, pet protection, playtime bonus, notice sounds and quieter denials. */
class Release140Test extends ManagerFixture {
    private Location at(Chunk chunk,int blockX,int blockZ){
        Location l=mock(Location.class);TestBlocks.at(l,chunk);when(l.getWorld()).thenReturn(world);when(l.getBlockX()).thenReturn(blockX);when(l.getBlockZ()).thenReturn(blockZ);return l;
    }
    private List<String> sent(Player p){
        var captor=org.mockito.ArgumentCaptor.forClass(String.class);verify(p,atLeast(0)).sendMessage(captor.capture());return captor.getAllValues();
    }
    private void messagesWithPlaceholdersReturnTheirKey(){
        when(plugin.getMessageManager().getMessage(any(org.bukkit.command.CommandSender.class),anyString(),anyMap())).thenAnswer(i->i.getArgument(1));
        when(plugin.getMessageManager().getPrefix()).thenReturn("");
    }

    // Speed: chunk index
    @Test void chunkIndexFindsEveryClaimThroughGrowthRemovalAndNegativeCoordinates(){
        UUID owner=UUID.randomUUID();List<ClaimData> made=new ArrayList<>();
        for(int x=-30;x<30;x++)for(int z=-20;z<20;z+=3)made.add(claims.importClaim(owner,"Owner","world",x,z));
        for(ClaimData c:made)assertSame(c,claims.getClaimAt("world",c.getChunkX(),c.getChunkZ()));
        assertNull(claims.getClaimAt("world",0,2));assertNull(claims.getClaimAt("other",0,0));
        for(int i=0;i<made.size();i+=2)assertTrue(claims.remove(made.get(i).getChunkKey()));
        for(int i=0;i<made.size();i++)assertEquals(i%2==0?null:made.get(i),claims.getClaimAt("world",made.get(i).getChunkX(),made.get(i).getChunkZ()));
        ClaimData again=claims.importClaim(owner,"Owner","world",made.get(0).getChunkX(),made.get(0).getChunkZ());
        assertSame(again,claims.getClaimAt("world",again.getChunkX(),again.getChunkZ()));
        assertSame(again,claims.getClaimAt(again.getWorld(),again.getChunkX(),again.getChunkZ()));
        // Extreme coordinates pack into distinct cells.
        ClaimData far=claims.importClaim(owner,"Owner","world",Integer.MIN_VALUE/16,Integer.MAX_VALUE/16);
        assertSame(far,claims.getClaimAt("world",Integer.MIN_VALUE/16,Integer.MAX_VALUE/16));assertNull(claims.getClaimAt("world",Integer.MAX_VALUE/16,Integer.MIN_VALUE/16));
    }
    @Test void readersOnOtherThreadsAlwaysSeeUnchangedClaimsWhileTheIndexGrowsAndShrinks() throws Exception {
        UUID owner=UUID.randomUUID();List<ClaimData> fixed=new ArrayList<>();
        for(int i=0;i<50;i++)fixed.add(claims.importClaim(owner,"Owner","world",i,1000));
        AtomicBoolean done=new AtomicBoolean();AtomicReference<String> error=new AtomicReference<>();
        Thread reader=new Thread(()->{while(!done.get())for(ClaimData c:fixed)if(claims.getClaimAt("world",c.getChunkX(),c.getChunkZ())!=c)error.set("lost "+c.getChunkKey());});
        reader.start();
        for(int round=0;round<5;round++){
            List<ClaimData> added=new ArrayList<>();
            for(int i=0;i<400;i++)added.add(claims.importClaim(owner,"Owner","world",i,round));
            for(ClaimData c:added)claims.remove(c.getChunkKey());
        }
        done.set(true);reader.join();
        assertNull(error.get());
    }
    @Test void policyAnswersArePreparedOnceAndMatchTheOriginalRules(){
        Chunk inside=chunk(0,0);Player owner=player("Owner",inside);claims.claimChunk(owner,inside);ClaimData claim=claims.getClaimAt(inside);
        HotSettings hot=HotSettings.of(values);
        for(String key:List.of("pvp","explosions","mob-explosions","mob-spawning","visitor-doors","visitor-entry","fire-spread")){
            assertSame(hot.resolve(claim,key),hot.resolve(claim,key),key);
            assertEquals(ProtectionPolicy.resolve(values,claim,key),hot.resolve(claim,key),key);
            claim.setChoice(key,true);assertEquals(ProtectionPolicy.resolve(values,claim,key),hot.resolve(claim,key),key);assertSame(hot.resolve(claim,key),hot.resolve(claim,key));
            claim.setChoice(key,false);assertEquals(ProtectionPolicy.resolve(values,claim,key),hot.resolve(claim,key),key);
        }
    }
    @Test void ownersWalkingInTheirClosedClaimNeedNoPermissionOrPolicyLookups(){
        Chunk inside=chunk(0,0);Player owner=player("Owner",inside);claims.claimChunk(owner,inside);claims.getClaimAt(inside).setChoice("visitor-entry",false);
        when(owner.hasPermission(anyString())).thenThrow(new AssertionError("permission lookup for the owner"));
        PlayerMoveEvent move=new PlayerMoveEvent(owner,at(inside,1,1),at(inside,5,5));
        features.entry(move);assertFalse(move.isCancelled());
    }
    @Test void headTurnsDoNotRunTheEntryRulesButStepsStillDo(){
        Chunk inside=chunk(0,0);Player owner=player("Owner",chunk(1,0));claims.claimChunk(owner,inside);claims.getClaimAt(inside).setChoice("visitor-entry",false);
        Player visitor=player("Visitor",inside);when(visitor.hasPermission(anyString())).thenReturn(false);
        timers.clear();Location spot=at(inside,3,3);features.entry(new PlayerMoveEvent(visitor,spot,at(inside,3,3)));
        assertTrue(timers.isEmpty(),"turning the head schedules no ejection");
        features.entry(new PlayerMoveEvent(visitor,spot,at(inside,4,3)));
        assertEquals(1,timers.size(),"a step inside the closed claim still pushes the visitor out");
    }

    // Fixes
    @Test void trustChangesNoLongerRewriteTheStateFileWhenNothingInItChanged() throws Exception {
        Chunk inside=chunk(0,0);Player owner=player("Owner",inside);player("Friend",null);claims.claimChunk(owner,inside);
        Files.deleteIfExists(dir.resolve("state.json"));
        features.handle(owner,new String[]{"trust","Friend"});verify(owner).sendMessage("trust-added");
        features.handle(owner,new String[]{"untrust","Friend"});verify(owner).sendMessage("trust-removed");
        assertFalse(Files.exists(dir.resolve("state.json")),"state.json was written on the server thread for a trust change");
    }
    @Test void expiredTemporaryBansNoLongerFillTheBanLimit(){
        Chunk inside=chunk(0,0);Player owner=player("Owner",inside);Player guest=player("Guest",chunk(5,5));claims.claimChunk(owner,inside);
        ClaimData claim=claims.getClaimAt(inside);values.set("claim-entry-bans.maximum-per-claim",2);when(guest.hasPermission(anyString())).thenReturn(false);
        claim.getVisitorBans().put(UUID.randomUUID(),System.currentTimeMillis()-60_000);claim.getVisitorBans().put(UUID.randomUUID(),System.currentTimeMillis()-1);
        assertEquals(0,claim.activeVisitorBans());
        features.handle(owner,new String[]{"ban","Guest"});
        verify(owner).sendMessage("visitor-banned");verify(owner,never()).sendMessage("visitor-ban-full");
        assertEquals(Set.of(guest.getUniqueId()),claim.getVisitorBans().keySet(),"expired bans are dropped when a new ban is written");
    }
    @Test void visitorBansAndSettingsCanBeReadWhileAnotherThreadChangesThem() throws Exception {
        ClaimData claim=new ClaimData(UUID.randomUUID(),"Owner","world",0,0);UUID watched=UUID.randomUUID();claim.banVisitor(watched,0);
        AtomicBoolean done=new AtomicBoolean();AtomicReference<Throwable> error=new AtomicReference<>();
        Thread writer=new Thread(()->{for(int i=0;i<20_000;i++){UUID other=UUID.randomUUID();claim.banVisitor(other,0);claim.unbanVisitor(other);claim.setChoice("visitor-doors",i%2==0);}done.set(true);});
        writer.start();
        try{while(!done.get()){for(var entry:claim.getVisitorBans().entrySet())assertNotNull(entry.getValue());assertTrue(claim.isVisitorBanned(watched));claim.getChoice("visitor-doors");}}
        catch(Throwable t){error.set(t);}
        writer.join();assertNull(error.get());
    }
    @Test void entryNoticesShowPvpInThePlayersOwnLanguage(){
        Chunk inside=chunk(1,0);Player owner=player("Owner",inside);claims.claimChunk(owner,inside);Player visitor=player("Visitor",chunk(0,0));
        when(config.isShowEnter()).thenReturn(true);var listener=new PlayerListener(plugin);
        listener.onPlayerMove(new PlayerMoveEvent(visitor,new Location(world,8,64,8),new Location(world,24,64,8)));
        verify(plugin.getMessageManager()).getMessage(visitor,"notice-pvp-off");
        claims.getClaimAt(inside).setChoice("pvp",true);
        listener.onPlayerMove(new PlayerMoveEvent(visitor,new Location(world,8,64,8),new Location(world,24,64,8)));
        verify(plugin.getMessageManager()).getMessage(visitor,"notice-pvp-on");
    }

    // Claim map
    @Test void claimMapShowsOwnTrustedOtherAndWildChunksAroundThePlayer(){
        messagesWithPlaceholdersReturnTheirKey();
        Chunk home=chunk(0,0);Player owner=player("Owner",home);Player other=player("Other",chunk(0,1));Player friend=player("Friend",chunk(-1,0));
        claims.claimChunk(owner,home);claims.claimChunk(owner,chunk(1,0));claims.claimChunk(other,chunk(0,1));claims.claimChunk(friend,chunk(-1,0));
        claims.getClaimAt("world",-1,0).grant(owner.getUniqueId(),0);claims.serverClaim("world",0,-1);
        features.handle(owner,new String[]{"map"});
        List<String> rows=sent(owner).stream().filter(row->row!=null&&row.startsWith("map-symbol-")).toList();
        assertEquals(9,rows.size(),"radius 4 gives nine rows");
        String wild="map-symbol-wild";
        assertEquals(wild.repeat(7)+"map-symbol-trusted"+"map-symbol-you"+"map-symbol-own"+wild.repeat(7),rows.get(4));
        assertEquals(wild.repeat(8)+"map-symbol-other"+wild.repeat(8),rows.get(5));
        assertEquals(wild.repeat(8)+"map-symbol-server"+wild.repeat(8),rows.get(3));
        assertTrue(sent(owner).contains("map-legend"));
        clearInvocations(owner);claims.getClaimAt("world",0,1).setMarketPrice(50.0);features.handle(owner,new String[]{"harita"});
        assertEquals(wild.repeat(8)+"map-symbol-sale"+wild.repeat(8),sent(owner).stream().filter(row->row!=null&&row.startsWith("map-symbol-")).toList().get(5));
    }
    @Test void claimMapFollowsItsSwitchRadiusAndPermission(){
        messagesWithPlaceholdersReturnTheirKey();Player p=player("Owner",chunk(0,0));
        values.set("claim-map.radius",1);features.handle(p,new String[]{"map"});
        assertEquals(3,sent(p).stream().filter(row->row!=null&&row.startsWith("map-symbol-")).count());
        values.set("claim-map.enabled",false);features.handle(p,new String[]{"map"});verify(p).sendMessage("feature-disabled");
        values.set("claim-map.enabled",true);when(p.hasPermission("dyclaim.map")).thenReturn(false);features.handle(p,new String[]{"map"});verify(p).sendMessage("no-permission");
    }

    // Trust in all claims
    @Test void trustAllAndUntrustAllChangeEveryManagedClaimExceptLockedOnes(){
        Player owner=player("Owner",chunk(0,0));Player friend=player("Friend",chunk(9,9));
        for(int x=0;x<3;x++)assertTrue(claims.claimChunk(owner,chunk(x,0)));
        Player other=player("Other",chunk(5,0));claims.claimChunk(other,chunk(5,0));
        var lock=transactions.reserve(claims.getClaimAt("world",2,0).getChunkKey());
        claims.getClaimAt("world",1,0).banVisitor(friend.getUniqueId(),0);
        features.handle(owner,new String[]{"trustall","Friend"});verify(owner).sendMessage("trust-all-added");
        assertTrue(claims.getClaimAt("world",0,0).isTrusted(friend.getUniqueId()));
        assertTrue(claims.getClaimAt("world",1,0).isTrusted(friend.getUniqueId()));assertFalse(claims.getClaimAt("world",1,0).isVisitorBanned(friend.getUniqueId()));
        assertFalse(claims.getClaimAt("world",2,0).isTrusted(friend.getUniqueId()),"a claim with an unfinished payment is skipped");
        assertFalse(claims.getClaimAt("world",5,0).isTrusted(friend.getUniqueId()),"only the player's own claims change");
        lock.close();
        features.handle(owner,new String[]{"güvensilhepsi","Friend"});verify(owner).sendMessage("trust-all-removed");
        for(int x=0;x<3;x++)assertFalse(claims.getClaimAt("world",x,0).isTrusted(friend.getUniqueId()));
        features.handle(owner,new String[]{"untrustall","Friend"});verify(owner).sendMessage("trust-not-found");
    }
    @Test void trustAllSupportsDurationsAndItsSwitch(){
        Player owner=player("Owner",chunk(0,0));player("Friend",null);claims.claimChunk(owner,chunk(0,0));
        features.handle(owner,new String[]{"güvenhepsi","Friend","kalıcı"});assertTrue(claims.getClaimAt("world",0,0).isTrusted(UUID.nameUUIDFromBytes("Friend".getBytes(StandardCharsets.UTF_8))));
        features.handle(owner,new String[]{"trustall","Friend","2h"});
        assertTrue(claims.getClaimAt("world",0,0).getTrustGrants().get(UUID.nameUUIDFromBytes("Friend".getBytes(StandardCharsets.UTF_8))).expiresAt>System.currentTimeMillis());
        features.handle(owner,new String[]{"trustall"});verify(owner).sendMessage("trust-all-usage");
        features.handle(owner,new String[]{"trustall","Owner"});verify(owner).sendMessage("trust-self");
        values.set("trust.all-claims-command",false);features.handle(owner,new String[]{"trustall","Friend"});verify(owner).sendMessage("feature-disabled");
        values.set("trust.all-claims-command",true);Player lonely=player("Lonely",chunk(7,7));features.handle(lonely,new String[]{"trustall","Friend"});verify(lonely).sendMessage("trust-all-none");
    }

    // Pet protection
    @Test void petsCanOnlyBeHurtByTheirOwnerWhenProtectionIsOn(){
        Player owner=player("Owner",chunk(0,0)),stranger=player("Stranger",chunk(0,0));
        Wolf wolf=mock(Wolf.class);AnimalTamer tamer=mock(AnimalTamer.class);UUID ownerId=owner.getUniqueId();when(tamer.getUniqueId()).thenReturn(ownerId);
        when(wolf.isTamed()).thenReturn(true);when(wolf.getOwner()).thenReturn(tamer);
        var listener=new ClaimProtectionListener(plugin);
        var off=hit(stranger,wolf);listener.onPetDamage(off);assertFalse(off.isCancelled(),"off by default");
        values.set("protection.pets.protect-from-players",true);
        var denied=hit(stranger,wolf);listener.onPetDamage(denied);assertTrue(denied.isCancelled());verify(stranger).sendMessage("protection-pet");
        var allowed=hit(owner,wolf);listener.onPetDamage(allowed);assertFalse(allowed.isCancelled());
        when(stranger.hasPermission("dyclaim.admin.bypass")).thenReturn(true);var bypass=hit(stranger,wolf);listener.onPetDamage(bypass);assertFalse(bypass.isCancelled());
        when(wolf.isTamed()).thenReturn(false);when(stranger.hasPermission("dyclaim.admin.bypass")).thenReturn(false);
        var wild=hit(stranger,wolf);listener.onPetDamage(wild);assertFalse(wild.isCancelled());
    }
    /** A damage event whose cancelled flag behaves like the real one. */
    private EntityDamageByEntityEvent hit(Player attacker,Wolf wolf){
        EntityDamageByEntityEvent event=mock(EntityDamageByEntityEvent.class);AtomicBoolean cancelled=new AtomicBoolean();
        when(event.getEntity()).thenReturn(wolf);when(event.getDamager()).thenReturn(attacker);when(event.getCause()).thenReturn(EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        when(event.isCancelled()).thenAnswer(i->cancelled.get());doAnswer(i->{cancelled.set(i.getArgument(0));return null;}).when(event).setCancelled(anyBoolean());
        return event;
    }

    // Playtime bonus
    @Test void playTimeAddsClaimsUpToTheMaximum(){
        Player p=player("Owner",chunk(0,0));when(p.getStatistic(Statistic.PLAY_ONE_MINUTE)).thenReturn(12*72_000);
        var rules=plugin.getAcquisitionRules();
        assertEquals(10,rules.limit(p),"off by default");
        values.set("claim.playtime-bonus.enabled",true);
        assertEquals(12,rules.limit(p));assertEquals(3,rules.playtimeBonus(p).hoursToNext());assertFalse(rules.playtimeBonus(p).maxed());
        values.set("claim.playtime-bonus.maximum-bonus",1);assertEquals(11,rules.limit(p));assertTrue(rules.playtimeBonus(p).maxed());
        messagesWithPlaceholdersReturnTheirKey();claims.claimChunk(p,chunk(0,0));features.handle(p,new String[]{"list"});verify(p).sendMessage("list-playtime-bonus-max");
    }

    // Notice sounds and denial display
    @Test void enterAndLeaveSoundsPlayOnlyWhenTurnedOn(){
        Chunk inside=chunk(1,0);Player owner=player("Owner",inside);claims.claimChunk(owner,inside);Player visitor=player("Visitor",chunk(0,0));
        when(config.isShowEnter()).thenReturn(true);when(config.isShowLeave()).thenReturn(true);var listener=new PlayerListener(plugin);
        listener.onPlayerMove(new PlayerMoveEvent(visitor,new Location(world,8,64,8),new Location(world,24,64,8)));
        verify(visitor,never()).playSound(any(Location.class),any(Sound.class),anyFloat(),anyFloat());
        values.set("notification.sounds.enabled",true);
        listener.onPlayerMove(new PlayerMoveEvent(visitor,new Location(world,8,64,8),new Location(world,24,64,8)));
        verify(visitor).playSound(any(Location.class),eq(Sound.BLOCK_NOTE_BLOCK_PLING),eq(0.6f),eq(1.4f));
        listener.onPlayerMove(new PlayerMoveEvent(visitor,new Location(world,24,64,8),new Location(world,8,64,8)));
        verify(visitor).playSound(any(Location.class),eq(Sound.BLOCK_NOTE_BLOCK_BASS),eq(0.6f),eq(1.4f));
    }
    private long chatMessages(Player p){return mockingDetails(p).getInvocations().stream().filter(i->i.getMethod().getName().equals("sendMessage")).count();}
    @Test void protectionMessagesCanGoToTheActionBarAndBeRateLimited(){
        when(config.getLang()).thenReturn("en");when(config.getPrefix()).thenReturn("&7[DyClaim]");
        when(plugin.getResource(anyString())).thenAnswer(i->getClass().getResourceAsStream("/"+i.getArgument(0)));
        var messages=new MessageManager(plugin);Player p=player("Visitor",chunk(0,0));
        when(config.hot()).thenReturn(HotSettings.of(values));
        messages.sendPrefixed(p,"protection-block-break");messages.sendPrefixed(p,"protection-block-break");
        assertEquals(2,chatMessages(p),"chat and no cooldown by default");
        values.set("protection-messages.cooldown-ms",60_000);when(config.hot()).thenReturn(HotSettings.of(values));clearInvocations(p);
        messages.sendPrefixed(p,"protection-block-break");messages.sendPrefixed(p,"protection-block-place");
        assertEquals(1,chatMessages(p),"the second denial within the cooldown is skipped");
        messages.forget(p.getUniqueId());messages.sendPrefixed(p,"protection-block-break");assertEquals(2,chatMessages(p));
        values.set("protection-messages.cooldown-ms",0);values.set("protection-messages.display","actionbar");when(config.hot()).thenReturn(HotSettings.of(values));clearInvocations(p);
        Player.Spigot spigot=p.spigot();messages.sendPrefixed(p,"protection-block-break");
        verify(spigot).sendMessage(eq(ChatMessageType.ACTION_BAR),any(BaseComponent[].class));assertEquals(0,chatMessages(p));
    }

    // Configuration, help and languages
    @Test void validatorRejectsBadValuesForTheNewSettings() throws Exception {
        YamlConfiguration valid=new YamlConfiguration();valid.loadFromString(new String(getClass().getResourceAsStream("/config.yml").readAllBytes(),StandardCharsets.UTF_8));
        ConfigManager.validate(valid);
        Map<String,Object> bad=Map.of("claim-map.radius",11,"claim.playtime-bonus.hours-per-claim",0,"claim.playtime-bonus.maximum-bonus",-1,"protection-messages.display","bossbar",
                "protection-messages.cooldown-ms",-5,"notification.sounds.enter","NOT_A_SOUND","notification.sounds.volume",9.0);
        for(var entry:bad.entrySet()){
            YamlConfiguration copy=new YamlConfiguration();copy.loadFromString(valid.saveToString());copy.set(entry.getKey(),entry.getValue());
            assertThrows(RuntimeException.class,()->ConfigManager.validate(copy),entry.getKey());
        }
        // Defaults keep 1.3.x behaviour.
        assertFalse(valid.getBoolean("claim.playtime-bonus.enabled"));assertFalse(valid.getBoolean("protection.pets.protect-from-players"));
        assertFalse(valid.getBoolean("notification.sounds.enabled"));assertEquals("chat",valid.getString("protection-messages.display"));assertEquals(0,valid.getInt("protection-messages.cooldown-ms"));
    }
    @Test void newCommandsAreListedAfterTheMarketRowsAndCompleteInBothLanguages(){
        messagesWithPlaceholdersReturnTheirKey();Player p=player("Owner",chunk(0,0));var command=new ClaimCommand(plugin);
        command.onCommand(p,null,"claim",new String[]{"help","4"});
        var page=sent(p);assertTrue(page.containsAll(List.of("help-trustall","help-untrustall","help-map")),page.toString());
        assertTrue(command.onTabComplete(p,null,"claim",new String[]{""}).containsAll(List.of("trustall","untrustall","map")));
        values.set("claim-map.enabled",false);values.set("trust.all-claims-command",false);
        assertFalse(command.onTabComplete(p,null,"claim",new String[]{""}).contains("map"));assertFalse(command.onTabComplete(p,null,"claim",new String[]{""}).contains("trustall"));
        values.set("claim-map.enabled",true);values.set("trust.all-claims-command",true);
        when(config.getLang()).thenReturn("tr");var turkish=new MessageManager(plugin);when(plugin.getMessageManager()).thenReturn(turkish);
        assertTrue(command.onTabComplete(p,null,"claim",new String[]{""}).containsAll(List.of("harita","güvenhepsi","güvensilhepsi")));
    }
    @Test void everyLanguageHasTheNewTextsWithTheSamePlaceholders() throws Exception {
        Pattern placeholder=Pattern.compile("\\{[^}]+}");YamlConfiguration en=load("messages_en.yml");
        List<String> added=List.of("notice-pvp-on","notice-pvp-off","protection-pet","help-trustall","help-untrustall","help-map","trust-all-usage","untrust-all-usage","trust-all-added",
                "trust-all-removed","trust-all-none","map-header","map-legend","map-here","list-playtime-bonus","list-playtime-bonus-max","map-symbol-you","map-symbol-own","map-symbol-trusted",
                "map-symbol-other","map-symbol-server","map-symbol-sale","map-symbol-wild");
        for(String lang:MessageManager.LANGUAGES){
            YamlConfiguration messages=load("messages_"+lang+".yml");
            for(String key:added){
                assertTrue(messages.isString(key),lang+":"+key);
                Set<String> a=new HashSet<>(),b=new HashSet<>();var m=placeholder.matcher(en.getString(key));while(m.find())a.add(m.group());m=placeholder.matcher(messages.getString(key));while(m.find())b.add(m.group());
                assertEquals(a,b,lang+":"+key);
            }
            for(String key:List.of("help-trustall","help-untrustall","help-map"))assertTrue(messages.getString(key).matches("&6/[^\\r\\n]+ &7- .+"),lang+":"+key);
        }
    }
    @Test void unchangedOldTextsInEveryLanguageFollowTheNewDesignButEditedOnesStay() throws Exception {
        when(config.getLang()).thenReturn("de");when(plugin.getResource(anyString())).thenAnswer(i->getClass().getResourceAsStream("/"+i.getArgument(0)));
        YamlConfiguration old=new YamlConfiguration();
        old.set("help-header","&7&m----------&r {prefix} &eHilfe &7&m----------");old.set("info-owner","&eBesitzer: &f{owner}");old.set("info-world","Meine Welt: {world}");
        old.save(dir.resolve("messages_de.yml").toFile());
        var messages=new MessageManager(plugin);
        assertEquals(load("messages_de.yml").getString("help-header"),messages.getRawMessage("help-header"));
        assertEquals(load("messages_de.yml").getString("info-owner"),messages.getRawMessage("info-owner"));
        assertEquals("Meine Welt: {world}",messages.getRawMessage("info-world"));
    }
    private YamlConfiguration load(String resource) throws Exception {var config=new YamlConfiguration();config.loadFromString(new String(getClass().getResourceAsStream("/"+resource).readAllBytes(),StandardCharsets.UTF_8));return config;}
}
