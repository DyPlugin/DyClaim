package dev.dyclaim.util;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import java.lang.reflect.Method;
import java.util.UUID;

/** Finds a player who has joined before by name, without going through every player file when the server can avoid it. */
public final class OfflineNames {
    /** Paper and its forks answer from the server's user cache; Spigot has no such method. */
    private static final Method CACHED=cachedLookup();
    private OfflineNames() {}
    private static Method cachedLookup(){try{return Server.class.getMethod("getOfflinePlayerIfCached",String.class);}catch(ReflectiveOperationException|LinkageError missing){return null;}}
    public static UUID find(Server server,String name){
        if(CACHED!=null&&server!=null)try{
            OfflinePlayer cached=(OfflinePlayer)CACHED.invoke(server,name);
            if(cached!=null&&cached.hasPlayedBefore())return cached.getUniqueId();
        }catch(ReflectiveOperationException|RuntimeException|LinkageError unavailable){/* fall back to the complete list */}
        for(OfflinePlayer offline:Bukkit.getOfflinePlayers())if(name.equalsIgnoreCase(offline.getName()))return offline.getUniqueId();
        return null;
    }
}
