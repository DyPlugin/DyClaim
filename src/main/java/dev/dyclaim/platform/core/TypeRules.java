package dev.dyclaim.platform.core;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which blocks and entities a claim protects, decided from type names. Names from newer Minecraft versions are plain text
 * here, so the same rules load on 1.20, where those types do not exist. Every answer is worked out once per type name.
 */
public final class TypeRules {
    /** What right-clicking a block needs: the trust right, whether the claim protects it, and whether it stores items. */
    public record Use(String right,boolean guarded,boolean storage){}
    /** These block names are matched as part of the type name, so wood, copper and colour variants are included. */
    private static final Set<String> GUARDED=Set.of("CHEST","FURNACE","HOPPER","DROPPER","DISPENSER","BARREL","SHULKER","ANVIL","BREWING","BEACON","DOOR","GATE",
            "TRAPDOOR","BUTTON","LEVER","PRESSURE","REPEATER","COMPARATOR","NOTE_BLOCK","JUKEBOX","ENCHANTING","CRAFTING","GRINDSTONE","STONECUTTER","LOOM",
            "CARTOGRAPHY","SMITHING","BELL","CAMPFIRE","COMPOSTER","LECTERN","RESPAWN_ANCHOR","LODESTONE","BED","DECORATED_POT","CHISELED_BOOKSHELF","SIGN");
    private static final Set<String> SMOKERS=Set.of("SMOKER","CRAFTER");
    /** Right-clicking these changes or empties the block itself, so it needs the same right as building. */
    private static final Set<String> CHANGED=Set.of("FLOWER_POT","CAKE","CAULDRON","DRAGON_EGG","SWEET_BERRY_BUSH","CAVE_VINES","CAVE_VINES_PLANT","REDSTONE_WIRE");
    private static final Set<String> TILLABLE=Set.of("GRASS_BLOCK","DIRT","PODZOL","COARSE_DIRT","MYCELIUM","ROOTED_DIRT","DIRT_PATH");
    /** Entity types without a Bukkit interface on every supported version. */
    private static final Set<String> ENTITIES=Set.of("ALLAY","WANDERING_TRADER","IRON_GOLEM","SNOW_GOLEM","SNOWMAN","COPPER_GOLEM","SULFUR_CUBE","MANNEQUIN","CUSHION",
            "HAPPY_GHAST","NAUTILUS","END_CRYSTAL","ENDER_CRYSTAL","COD","SALMON","TROPICAL_FISH","PUFFERFISH","TADPOLE","SQUID","GLOW_SQUID","DOLPHIN","AXOLOTL");
    /** Names changed in 1.20.5; a list written for either version keeps matching. */
    private static final Map<String,String> RENAMED=Map.of("SNOWMAN","SNOW_GOLEM","SNOW_GOLEM","SNOWMAN","MUSHROOM_COW","MOOSHROOM","MOOSHROOM","MUSHROOM_COW",
            "ENDER_CRYSTAL","END_CRYSTAL","END_CRYSTAL","ENDER_CRYSTAL");
    private static final Set<String> HAZARDS=Set.of("LAVA","FIRE","SOUL_FIRE","CACTUS","MAGMA_BLOCK","CAMPFIRE","SOUL_CAMPFIRE","POWDER_SNOW","SWEET_BERRY_BUSH","WITHER_ROSE",
            "POINTED_DRIPSTONE","BRITTLE_ICE","ICICLE","SULFUR_SPIKE","POTENT_SULFUR");

    /** A list of exact type names and patterns such as {@code *_SHELF}, as written in the configuration. */
    public static final class Names {
        private final Set<String> exact=new HashSet<>();
        private final List<java.util.regex.Pattern> patterns=new ArrayList<>();
        public Names(Collection<String> names){
            if(names!=null)for(String raw:names){
                String name=raw.trim().toUpperCase(Locale.ROOT);if(name.startsWith("MINECRAFT:"))name=name.substring(10);
                if(name.indexOf('*')>=0)patterns.add(java.util.regex.Pattern.compile(name.replace("*",".*")));
                else {exact.add(name);String renamed=RENAMED.get(name);if(renamed!=null)exact.add(renamed);}
            }
        }
        public boolean isEmpty(){return exact.isEmpty()&&patterns.isEmpty();}
        public boolean contains(String type){
            if(exact.contains(type))return true;
            for(var pattern:patterns)if(pattern.matcher(type).matches())return true;
            return false;
        }
        /** The name itself and, for a type renamed in 1.20.5, its other name. */
        public static List<String> spellings(String name){String other=RENAMED.get(name);return other==null?List.of(name):List.of(name,other);}
        /** Letters, digits, underscores and *, with an optional minecraft: prefix. */
        public static boolean valid(String name){return name!=null&&name.trim().matches("(?i)(minecraft:)?[a-z0-9_*]*[a-z0-9][a-z0-9_*]*");}
    }

    private final Names guardBlocks,openBlocks,guardEntities,openEntities;
    private final Map<String,Use> uses=new ConcurrentHashMap<>();
    private final Map<String,Integer> entities=new ConcurrentHashMap<>();
    public TypeRules(Collection<String> guardBlocks,Collection<String> openBlocks,Collection<String> guardEntities,Collection<String> openEntities){
        this.guardBlocks=new Names(guardBlocks);this.openBlocks=new Names(openBlocks);this.guardEntities=new Names(guardEntities);this.openEntities=new Names(openEntities);
    }
    public Use use(String type){Use use=uses.get(type);return use!=null?use:uses.computeIfAbsent(type,this::resolve);}
    private Use resolve(String type){
        String right=right(type);
        boolean guarded=!openBlocks.contains(type)&&(guarded(type)||guardBlocks.contains(type));
        return new Use(right,guarded,isStorage(type));
    }
    private static String right(String type){
        if(type.contains("TRAPDOOR"))return "trapdoors";
        if(type.contains("DOOR")||type.contains("GATE"))return "doors";
        if(type.contains("BUTTON")||type.contains("LEVER")||type.contains("REPEATER")||type.contains("COMPARATOR")||type.contains("PRESSURE")||type.equals("DAYLIGHT_DETECTOR"))return "redstone";
        return changed(type)?"build":"containers";
    }
    private static boolean changed(String type){
        return CHANGED.contains(type)||type.startsWith("POTTED_")||type.endsWith("_CAULDRON")||type.equals("CANDLE")||type.endsWith("_CANDLE")||type.endsWith("CANDLE_CAKE")
                ||type.endsWith("COPPER_GOLEM_STATUE");
    }
    private static boolean guarded(String type){
        // BED would also match bedrock, which has nothing to use.
        if(type.equals("BEDROCK"))return false;
        for(String keyword:GUARDED)if(type.contains(keyword))return true;
        return SMOKERS.contains(type)||type.equals("DAYLIGHT_DETECTOR")||type.endsWith("_SHELF")||changed(type);
    }
    /** Storage blocks a claim can open for visitors with visitor-containers. */
    public static boolean isStorage(String type){
        return switch(type){
            case "CHEST","TRAPPED_CHEST","BARREL","FURNACE","BLAST_FURNACE","SMOKER","HOPPER","DISPENSER","DROPPER","BREWING_STAND","CRAFTER"->true;
            default->type.endsWith("SHULKER_BOX")||type.endsWith("COPPER_CHEST");
        };
    }
    /** True when using this item on this block changes the block, so it needs the build right. */
    public static boolean modifies(String item,String block){
        boolean sign=block.contains("SIGN"),copper=block.contains("COPPER")||block.endsWith("LIGHTNING_ROD");
        if(item.endsWith("_AXE"))return copper||block.endsWith("_LOG")||block.endsWith("_WOOD")||block.endsWith("_STEM")||block.endsWith("_HYPHAE")||block.endsWith("BAMBOO_BLOCK");
        if(item.endsWith("_HOE")||item.endsWith("_SHOVEL"))return TILLABLE.contains(block);
        if(item.endsWith("INK_SAC")||item.endsWith("_DYE"))return sign;
        if(item.endsWith("_SPAWN_EGG"))return true;
        return switch(item){
            case "SHEARS"->block.contains("PUMPKIN")||block.equals("BEEHIVE")||block.equals("BEE_NEST")||block.contains("VINES")||block.equals("KELP");
            case "GLASS_BOTTLE"->block.equals("BEEHIVE")||block.equals("BEE_NEST");
            case "HONEYCOMB"->copper||sign;
            case "FLINT_AND_STEEL","FIRE_CHARGE"->block.equals("TNT")||block.contains("CANDLE")||block.contains("CAMPFIRE");
            case "BRUSH"->block.startsWith("SUSPICIOUS_");
            case "ENDER_EYE"->block.equals("END_PORTAL_FRAME");
            case "BONE_MEAL"->!guarded(block);
            default->false;
        };
    }
    /** Visitors trample these by walking on them. */
    public static boolean trampled(String type){return type.equals("FARMLAND")||type.equals("TURTLE_EGG")||type.equals("BRITTLE_ICE");}
    /** 1: always protected, 0: decided by the entity's Bukkit interface, -1: opened by the server. */
    public int entity(String type){
        if(type==null)return 0;
        Integer known=entities.get(type);
        return known!=null?known:entities.computeIfAbsent(type,name->openEntities.contains(name)?-1:ENTITIES.contains(name)||guardEntities.contains(name)?1:0);
    }
    /** Blocks nobody may be teleported onto or into. */
    public static boolean hazard(String type){return HAZARDS.contains(type);}
}
