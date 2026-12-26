package dev.dyclaim.platform;

import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.plugin.*;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The copper golem check must load without Paper's event and use it where it exists. */
class ItemTransportGuardTest {
    /** Same methods as Paper's ItemTransportingEntityValidateTargetEvent. */
    public static class TransportEvent extends EntityEvent {
        private static final HandlerList HANDLERS=new HandlerList();
        private final Block block;private boolean allowed=true;
        public TransportEvent(Entity entity,Block block){super(entity);this.block=block;}
        public boolean isAllowed(){return allowed;}
        public void setAllowed(boolean allowed){this.allowed=allowed;}
        public Block getBlock(){return block;}
        @Override public HandlerList getHandlers(){return HANDLERS;}
        public static HandlerList getHandlerList(){return HANDLERS;}
    }
    private final Plugin plugin=mock(Plugin.class);
    private final PluginManager manager=mock(PluginManager.class);
    private final Listener listener=new Listener(){};
    { Server server=mock(Server.class);when(plugin.getServer()).thenReturn(server);when(server.getPluginManager()).thenReturn(manager); }

    @Test void serversWithoutTheEventSkipTheCheck(){
        assertFalse(ItemTransportGuard.register(plugin,listener,(golem,chest)->true));
        assertFalse(ItemTransportGuard.register(plugin,listener,(golem,chest)->true,"java.lang.String"));
        verifyNoInteractions(manager);
    }
    @Test void aBlockedChestIsNoLongerAllowedAndOthersStayAllowed() throws Exception {
        AtomicReference<EventExecutor> executor=new AtomicReference<>();
        doAnswer(i->{executor.set(i.getArgument(3));return null;}).when(manager).registerEvent(eq(TransportEvent.class),eq(listener),any(),any(),eq(plugin));
        Block inside=mock(Block.class),outside=mock(Block.class);Entity golem=mock(Entity.class);
        assertTrue(ItemTransportGuard.register(plugin,listener,(who,chest)->who==golem&&chest==inside,TransportEvent.class.getName()));
        TransportEvent denied=new TransportEvent(golem,inside),free=new TransportEvent(golem,outside);
        executor.get().execute(listener,denied);executor.get().execute(listener,free);
        assertFalse(denied.isAllowed());assertTrue(free.isAllowed());
    }
}
