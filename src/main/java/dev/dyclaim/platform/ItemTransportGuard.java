package dev.dyclaim.platform;

import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.plugin.Plugin;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.BiPredicate;

/**
 * Copper golems choose the chest they walk to in a Paper event that Spigot and servers older than 1.21.9 do not have.
 * The event class is looked up by name, so the plugin loads everywhere and the check exists where the event does.
 */
public final class ItemTransportGuard {
    public static final String EVENT="io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent";
    private ItemTransportGuard() {}
    /** Returns false when the server has no such event. */
    public static boolean register(Plugin plugin,Listener listener,BiPredicate<Entity,Block> blocked){return register(plugin,listener,blocked,EVENT);}
    static boolean register(Plugin plugin,Listener listener,BiPredicate<Entity,Block> blocked,String name){
        try{
            Class<? extends Event> type=Class.forName(name).asSubclass(Event.class);
            var lookup=MethodHandles.publicLookup();
            MethodHandle allowed=lookup.findVirtual(type,"isAllowed",MethodType.methodType(boolean.class)),
                    allow=lookup.findVirtual(type,"setAllowed",MethodType.methodType(void.class,boolean.class)),
                    block=lookup.findVirtual(type,"getBlock",MethodType.methodType(Block.class));
            plugin.getServer().getPluginManager().registerEvent(type,listener,EventPriority.HIGH,(ignored,event)->{
                if(!type.isInstance(event))return;
                try{if((boolean)allowed.invoke(event)&&blocked.test(((EntityEvent)event).getEntity(),(Block)block.invoke(event)))allow.invoke(event,false);}
                catch(Throwable failure){throw new EventException(failure);}
            },plugin);
            return true;
        }catch(ReflectiveOperationException|LinkageError|ClassCastException unavailable){return false;}
    }
}
