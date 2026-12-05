package dev.dyclaim.manager;

import dev.dyclaim.DyClaim;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MessageManager {

    /** Shipped message languages. Commands and TAB words stay English except for Turkish. */
    public static final java.util.List<String> LANGUAGES = java.util.List.of("en", "tr", "de", "es", "ru");
    /** A MiniMessage tag such as <green>, <#55ff55>, <gradient:...> or </bold>. */
    private static final java.util.regex.Pattern TAG = java.util.regex.Pattern.compile("<[a-zA-Z#/!][^<>]*>");
    private static final boolean MINI_MESSAGE = present("net.kyori.adventure.text.minimessage.MiniMessage")
            && present("net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer");
    /** Players are Adventure audiences (Paper, Purpur, Folia); Spigot players only take legacy text. */
    private static final boolean AUDIENCE = MINI_MESSAGE && present("net.kyori.adventure.audience.Audience");

    private final DyClaim plugin;
    private final boolean components;
    private volatile Map<String,Map<String,String>> catalog=Map.of();
    /** Final prefixed text of messages sent without placeholders; rebuilt after a reload or a prefix change. */
    private volatile Formatting formatting;

    public MessageManager(DyClaim plugin) {
        this(plugin, AUDIENCE);
    }

    /** {@code components} false keeps every message on the legacy text path, as on Spigot. */
    MessageManager(DyClaim plugin, boolean components) {
        this.plugin = plugin;
        this.components = components && AUDIENCE;
        reload();
    }

    public synchronized void reload() {
        Map<String,Map<String,String>> next=new HashMap<>();
        for (String lang : LANGUAGES) {
            Map<String,String> messages=new HashMap<>();
            loadLanguage(lang, messages);
            next.put(lang, Map.copyOf(messages));
        }
        // Publish all complete languages together; readers retain the previous catalog during I/O.
        catalog=Map.copyOf(next);
    }

    public String getMessage(String key) {
        String msg = getMessageInternal(resolveConfiguredLanguage(), key);
        return colorize(msg);
    }

    public String getMessage(String key, Map<String, String> placeholders) {
        String msg = getMessageInternal(resolveConfiguredLanguage(), key);
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            msg = msg.replace(entry.getKey(), escapeTags(entry.getValue()));
        }
        return colorize(msg);
    }

    public String getMessage(CommandSender sender, String key) {
        String msg = getMessageInternal(resolveLanguage(sender), key);
        return colorize(msg);
    }

    public String getMessage(CommandSender sender, String key, Map<String, String> placeholders) {
        String msg = getMessageInternal(resolveLanguage(sender), key);
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            msg = msg.replace(entry.getKey(), escapeTags(entry.getValue()));
        }
        return colorize(msg);
    }

    public String getRawMessage(String key) {
        return getMessageInternal(resolveConfiguredLanguage(), key);
    }

    /** The coloured prefix of the last configured text; every message starts with it. */
    private volatile String[] prefixCache = {null, null};

    public String getPrefix() {
        String raw = plugin.getConfigManager().getPrefix();
        String[] cached = prefixCache;
        if (raw != null && raw.equals(cached[0])) return cached[1];
        String colored = colorize(raw) + " ";
        prefixCache = new String[]{raw, colored};
        return colored;
    }

    public String getPrefixed(String key) {
        return getPrefix() + getMessage(key);
    }

    public String getPrefixed(String key, Map<String, String> placeholders) {
        return getPrefix() + getMessage(key, placeholders);
    }

    /** Same text as {@code getPrefix() + getMessage(sender, key)}, built once per language, key, catalog and prefix. */
    public String getPrefixed(CommandSender sender, String key) {
        return formatted(resolveLanguage(sender), key).text;
    }

    /**
     * Sends {@link #getPrefixed(CommandSender, String)}. On servers with Adventure, players get a cached component, so the
     * text is not parsed again on every denial; messages with line breaks or web addresses, and Spigot, keep the text path.
     */
    public void sendPrefixed(CommandSender sender, String key) {
        if (sender instanceof Player player) {
            HotSettings hot = plugin.getConfigManager().hot();
            if (hot != null && hot.denialCooldownMillis > 0 && throttled(player.getUniqueId(), hot.denialCooldownMillis)) return;
            if (hot != null && hot.denialActionbar) {
                // protection-messages.display: actionbar shows the denial above the hotbar instead of filling the chat.
                player.spigot().sendMessage(net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                        net.md_5.bungee.api.chat.TextComponent.fromLegacyText(getMessage(player, key)));
                return;
            }
        }
        Formatted message = formatted(resolveLanguage(sender), key);
        if (components && sender instanceof Player) {
            Object component = message.component;
            if (component == null) {
                try {
                    component = MiniMessageBridge.component(message.text);
                    if (component == null) component = Formatted.TEXT_ONLY;
                } catch (RuntimeException | LinkageError unavailable) {
                    component = Formatted.TEXT_ONLY;
                }
                message.component = component;
            }
            if (component != Formatted.TEXT_ONLY && MiniMessageBridge.send(sender, component)) return;
        }
        sender.sendMessage(message.text);
    }

    /** Last protection message per player, for protection-messages.cooldown-ms. */
    private final Map<java.util.UUID, Long> lastDenial = new java.util.concurrent.ConcurrentHashMap<>();

    /** True when the player got a protection message less than {@code cooldown} milliseconds ago; otherwise records now. */
    boolean throttled(java.util.UUID player, long cooldown) {
        long now = System.currentTimeMillis();
        Long last = lastDenial.get(player);
        if (last != null && now - last < cooldown) return true;
        lastDenial.put(player, now);
        return false;
    }

    /** Drops per-player message state when the player leaves. */
    public void forget(java.util.UUID player) { lastDenial.remove(player); }

    private Formatted formatted(String lang, String key) {
        Map<String,Map<String,String>> view = catalog;
        String rawPrefix = plugin.getConfigManager().getPrefix();
        Formatting current = formatting;
        if (current == null || current.catalog != view || !java.util.Objects.equals(current.rawPrefix, rawPrefix)) {
            current = new Formatting(view, rawPrefix, colorize(rawPrefix) + " ");
            formatting = current;
        }
        Formatting source = current;
        return current.languages.computeIfAbsent(lang, ignored -> new java.util.concurrent.ConcurrentHashMap<>())
                .computeIfAbsent(key, ignored -> new Formatted(source.prefix + colorize(lookup(source.catalog, lang, key))));
    }

    /** Text built from one catalog and one prefix; a reload publishes a new catalog, which retires this object. */
    private static final class Formatting {
        final Map<String,Map<String,String>> catalog;
        final String rawPrefix;
        final String prefix;
        final Map<String,Map<String,Formatted>> languages = new java.util.concurrent.ConcurrentHashMap<>();
        Formatting(Map<String,Map<String,String>> catalog, String rawPrefix, String prefix) {
            this.catalog = catalog; this.rawPrefix = rawPrefix; this.prefix = prefix;
        }
    }

    /** One finished message; the Adventure component is made on first send and then reused. */
    private static final class Formatted {
        static final Object TEXT_ONLY = new Object();
        final String text;
        volatile Object component;
        Formatted(String text) { this.text = text; }
    }

    public String getPrefixed(CommandSender sender, String key, Map<String, String> placeholders) {
        return getPrefix() + getMessage(sender, key, placeholders);
    }

    public String getPreferredLanguage(CommandSender sender) {
        return resolveLanguage(sender);
    }

    private void loadLanguage(String lang, Map<String, String> target) {
        String fileName = "messages_" + lang + ".yml";
        File messagesFile = new File(plugin.getDataFolder(), fileName);
        if (!messagesFile.exists() && plugin.getResource(fileName) != null) {
            plugin.saveResource(fileName, false);
        }
        if (!messagesFile.exists()) {
            return;
        }

        FileConfiguration config = YamlConfiguration.loadConfiguration(messagesFile);
        YamlConfiguration defConfig = null;
        InputStream defStream = plugin.getResource(fileName);
        if (defStream != null) {
            InputStreamReader defReader = new InputStreamReader(defStream, StandardCharsets.UTF_8);
            defConfig = YamlConfiguration.loadConfiguration(defReader);
            config.setDefaults(defConfig);
        }

        for (String key : config.getKeys(true)) {
            if (config.isString(key)) {
                target.put(key, config.getString(key));
            }
        }

        if (defConfig != null) {
            for (String key : defConfig.getKeys(true)) {
                if (!target.containsKey(key) && defConfig.isString(key)) {
                    target.put(key, defConfig.getString(key));
                }
            }
            if (lang.equals("en") || lang.equals("tr")) refreshPreviousDefaults(lang, target, defConfig);
            upgradeShippedTexts(lang, target, defConfig);
        }
    }

    /** Texts still exactly as an earlier release shipped them follow the current wording; edited texts stay. */
    private void upgradeShippedTexts(String lang, Map<String,String> target, YamlConfiguration defaults) {
        InputStream stream = plugin.getResource("message-history_" + lang + ".yml");
        if (stream == null) return;
        YamlConfiguration history = YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
        for (String key : history.getKeys(false)) {
            String current = defaults.getString(key);
            if (current != null && history.getStringList(key).contains(target.get(key))) target.put(key, current);
        }
    }

    /** Refresh only recognized shipped defaults; preserve server-customized messages. */
    private void refreshPreviousDefaults(String lang, Map<String,String> target, YamlConfiguration defaults) {
        boolean tr = lang.equals("tr");
        for (String key : java.util.List.of("help-list","help-trust","help-tp","trust-usage","tp-usage","tp-invalid-number",
                "list-named-entry","trustperm-usage","coowner-usage","transfer-usage","market-usage","ban-usage","purge-usage","warn-usage")) {
            String current = defaults.getString(key);
            if (current == null) continue;
            String previous = switch (key) {
                case "help-list" -> current.replace(tr ? " [sayfa]" : " [page]", "");
                case "help-trust", "trust-usage" -> current.replace(tr ? " [süre]" : " [duration]", "");
                case "help-tp" -> current.replace(tr ? "ışınlan <numara|isim>" : "tp <number|name>", tr ? "tp <numara>" : "tp <number>");
                case "tp-usage" -> current.replace(tr ? "ışınlan <1-{max}|isim>" : "tp <1-{max}|name>", "tp <1-{max}>");
                case "tp-invalid-number" -> tr ? current.replace("/claim liste", "/claim list") : current;
                case "list-named-entry" -> "&7{number}. {name} | {chunk}";
                case "coowner-usage" -> tr
                        ? "&e/claim ortak ekle <oyuncu> | çıkar. Ortak sahip satış, devir, silme veya sahip değiştirme yapamaz."
                        : "&e/claim coowner add <player> | remove. A coowner cannot sell, transfer, delete or replace owners.";
                default -> current.replace(tr ? "&cKullanım: " : "&cUsage: ", "");
            };
            if (previous.equals(target.get(key))) target.put(key, current);
        }
        // Upgrade known shipped command text in memory; never overwrite custom translations.
        for(String key:java.util.List.of("help-explosion","help-mobexplosion","help-trustperm","trustperm-usage")) {
            String current=defaults.getString(key);if(current==null)continue;
            String previous=switch(key) {
                case "help-explosion" -> tr ? "&6/claim patlama &7- Patlama aç/kapat (claim'inizde)" : "&6/claim explosion &7- Toggle explosions (in your claim)";
                case "help-mobexplosion" -> current.replace(tr?"/claim patlama mob":"/claim explosion mob",tr?"/claim mobpatlama":"/claim mobexplosion");
                default -> current.replace(tr?"/claim güven ":"/claim trust ",tr?"/claim güvenizin ":"/claim trustperm ");
            };
            String stored=target.get(key);
            if(previous.equals(stored)||(key.equals("trustperm-usage")&&previous.replace(tr?"&cKullanım: ":"&cUsage: ","").equals(stored)))target.put(key,current);
        }
    }

    private String resolveConfiguredLanguage() {
        String configured = plugin.getConfigManager().getLang().toLowerCase(Locale.ROOT);
        return LANGUAGES.contains(configured) ? configured : "en";
    }

    private String resolveLanguage(CommandSender sender) {
        String configured = plugin.getConfigManager().getLang().toLowerCase(Locale.ROOT);
        if (LANGUAGES.contains(configured)) return configured;
        if(sender instanceof Player player && plugin.getFeatureManager()!=null) {
            String selected=plugin.getFeatureManager().language(player.getUniqueId());
            if(selected!=null && LANGUAGES.contains(selected))return selected;
        }
        if (sender instanceof Player player) {
            String locale = player.getLocale();
            if (locale != null && locale.length() >= 2) {
                String prefix = locale.substring(0, 2).toLowerCase(Locale.ROOT);
                if (LANGUAGES.contains(prefix)) return prefix;
            }
        }
        return "en";
    }

    private String getMessageInternal(String lang, String key) {
        return lookup(catalog, lang, key);
    }

    private static String lookup(Map<String,Map<String,String>> view, String lang, String key) {
        Map<String, String> selected = view.getOrDefault(lang, Map.of());
        String value = selected.get(key);
        if (value != null) {
            return value;
        }
        String fallback = view.getOrDefault("en", Map.of()).get(key);
        return fallback != null ? fallback : "&cMessage not found: " + key;
    }

    /**
     * Applies '&' colour codes and, when the server ships Adventure (Paper, Purpur, Folia), MiniMessage tags.
     * Text without tags is never handed to MiniMessage; on Spigot only '&' codes apply.
     */
    @SuppressWarnings("deprecation")
    public static String colorize(String text) {
        if (text == null)
            return "";
        String result = text;
        if (MINI_MESSAGE && (TAG.matcher(result).find() || result.contains("\\<"))) {
            try {
                result = MiniMessageBridge.toLegacy(result);
            } catch (RuntimeException | LinkageError ignored) {
                // Malformed tags keep the original text with '&' codes only.
            }
        }
        return ChatColor.translateAlternateColorCodes('&', result);
    }

    /**
     * Makes text from players or the server safe to place inside a message: MiniMessage tags in it
     * are shown as typed instead of being applied. Without Adventure the text is returned unchanged.
     */
    public static String escapeTags(String text) {
        if (!MINI_MESSAGE || text == null || text.indexOf('<') < 0) return text;
        return text.replace("\\", "\\\\").replace("<", "\\<");
    }

    private static boolean present(String className) {
        try {
            Class.forName(className, false, MessageManager.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }
}

