package com.example.simplebank;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 아이템 검색어 매칭 (영어 + 한글 별칭). */
public final class ItemSearch {
    private static final Map<String, String> KO = new LinkedHashMap<>();
    static {
        KO.put("다이아", "diamond"); KO.put("네더라이트", "netherite"); KO.put("에메랄드", "emerald");
        KO.put("철", "iron"); KO.put("금", "gold"); KO.put("구리", "copper"); KO.put("석탄", "coal");
        KO.put("레드스톤", "redstone"); KO.put("청금석", "lapis"); KO.put("석영", "quartz");
        KO.put("검", "sword"); KO.put("곡괭이", "pickaxe"); KO.put("도끼", "_axe"); KO.put("삽", "shovel");
        KO.put("괭이", "hoe"); KO.put("활", "bow"); KO.put("석궁", "crossbow"); KO.put("방패", "shield");
        KO.put("투구", "helmet"); KO.put("흉갑", "chestplate"); KO.put("갑옷", "chestplate");
        KO.put("바지", "leggings"); KO.put("신발", "boots"); KO.put("겉날개", "elytra");
        KO.put("황금사과", "golden_apple"); KO.put("사과", "apple"); KO.put("나무", "log");
        KO.put("돌", "stone"); KO.put("흙", "dirt"); KO.put("유리", "glass"); KO.put("양털", "wool");
        KO.put("책", "book"); KO.put("물약", "potion"); KO.put("화살", "arrow");
        KO.put("밀", "wheat"); KO.put("당근", "carrot"); KO.put("감자", "potato"); KO.put("빵", "bread");
        KO.put("고기", "beef"); KO.put("소고기", "beef"); KO.put("돼지고기", "porkchop"); KO.put("닭고기", "chicken");
        KO.put("생선", "cod"); KO.put("달걀", "egg"); KO.put("우유", "milk");
    }

    private ItemSearch() { }

    public static boolean matches(ItemStack item, String q) {
        if (q == null || q.isBlank()) return true;
        String query = q.toLowerCase(Locale.ROOT).trim();
        String name = item.getType().name().toLowerCase(Locale.ROOT);
        String hay = name + " " + name.replace('_', ' ');
        ItemMeta meta = item.getItemMeta();
        if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            hay += " " + PlainTextComponentSerializer.plainText().serialize(meta.displayName()).toLowerCase(Locale.ROOT);
        }
        if (hay.contains(query)) return true;
        for (Map.Entry<String, String> e : KO.entrySet()) {
            if (query.contains(e.getKey()) && hay.contains(e.getValue())) return true;
        }
        return false;
    }
}
