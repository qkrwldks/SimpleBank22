package com.example.simplebank;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.*;

public class LandManager {

    public record Key(String world, int x, int z) { }

    private final BankPlugin plugin;
    private final Map<Key, Territory> map = new HashMap<>();
    private final File file;
    private BukkitTask taxTask;
    private long taxCollectedCents = 0;

    public LandManager(BankPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "territories.yml");
        load();
    }

    // ---------- 설정값 ----------
    public long priceCents() { return Math.round(plugin.getConfig().getDouble("land.price-usd", 32) * 100); }
    public long taxCents() { return Math.round(plugin.getConfig().getDouble("land.tax-per-day-usd", 1) * 100); }
    public int graceDays() { return Math.max(1, plugin.getConfig().getInt("land.tax-grace-days", 7)); }
    public int refundPercent() { return Math.min(100, Math.max(0, plugin.getConfig().getInt("land.refund-percent", 50))); }
    public int maxPerPlayer() { return plugin.getConfig().getInt("land.max-per-player", 0); }
    public long marketMinCents() { return Math.round(plugin.getConfig().getDouble("land.market.min-price-usd", 1) * 100); }
    public long marketMaxCents() { return Math.round(plugin.getConfig().getDouble("land.market.max-price-usd", 1000000) * 100); }
    public int marketFeePercent(UUID seller) {
        return Math.min(100, Math.max(0, plugin.premium().landMarketFeePercent(plugin.premium().tier(seller))));
    }
    /** 등급 할인이 적용된 하루 유지세. */
    public long taxFor(UUID owner) {
        int d = Math.min(100, Math.max(0, plugin.premium().taxDiscountPercent(plugin.premium().tier(owner))));
        return taxCents() * (100 - d) / 100;
    }
    public int descMax() { return Math.max(0, plugin.getConfig().getInt("land.market.desc-max", 40)); }
    public java.util.function.Consumer<Territory> onRemoved = t -> { };
    public long taxCollectedCents() { return taxCollectedCents; }

    // ---------- 조회 ----------
    public Key keyOf(Location l) {
        return new Key(l.getWorld().getName(), l.getBlockX() >> 4, l.getBlockZ() >> 4);
    }

    public Territory at(Location l) {
        if (l == null || l.getWorld() == null) return null;
        return map.get(keyOf(l));
    }

    public Territory at(Block b) {
        return map.get(new Key(b.getWorld().getName(), b.getX() >> 4, b.getZ() >> 4));
    }

    public Territory at(String world, int cx, int cz) { return map.get(new Key(world, cx, cz)); }

    public Collection<Territory> all() { return map.values(); }

    public List<Territory> ownedBy(UUID id) {
        List<Territory> out = new ArrayList<>();
        for (Territory t : map.values()) if (t.owner.equals(id)) out.add(t);
        out.sort(Comparator.comparingLong(t -> t.createdAt));
        return out;
    }

    public Territory byName(UUID owner, String name) {
        for (Territory t : map.values()) {
            if (t.owner.equals(owner) && t.name.equalsIgnoreCase(name)) return t;
        }
        return null;
    }

    public static String nameOf(UUID id) {
        OfflinePlayer op = Bukkit.getOfflinePlayer(id);
        String n = op.getName();
        return n == null ? id.toString().substring(0, 8) : n;
    }

    // ---------- 점령 가격 (다른 사람 영토와 가까울수록 비싸짐) ----------
    public record ClaimQuote(long price, int multiplier, int distance, boolean adjacentOwn, String adjacentName) { }

    public ClaimQuote quote(Player p, Location loc) {
        String w = loc.getWorld().getName();
        int cx = loc.getBlockX() >> 4;
        int cz = loc.getBlockZ() >> 4;
        int range = Math.min(10, Math.max(0, plugin.getConfig().getInt("land.proximity.range", 5)));
        int nearest = Integer.MAX_VALUE;
        boolean adj = false;
        String adjName = "";
        for (Territory t : map.values()) {
            if (!t.world.equals(w)) continue;
            int d = Math.max(Math.abs(t.cx - cx), Math.abs(t.cz - cz));
            if (t.owner.equals(p.getUniqueId())) {
                if (d == 1 && !adj) { adj = true; adjName = t.name; }
                continue;
            }
            if (t.trusted.contains(p.getUniqueId())) continue; // 나를 신뢰한 사람의 땅 옆은 할증 없음
            if (d < nearest) nearest = d;
        }
        int mult = 1;
        if (nearest >= 1 && nearest <= range) mult = 1 << (range + 1 - nearest);
        return new ClaimQuote(priceCents() * mult, mult, nearest == Integer.MAX_VALUE ? -1 : nearest, adj, adjName);
    }

    // ---------- 이름 검증 ----------
    public String validateName(String name) {
        if (name == null) return "이름을 입력하세요.";
        name = name.trim();
        if (name.length() < 2 || name.length() > 16) return "이름은 2~16자여야 합니다.";
        if (!name.matches("[가-힣A-Za-z0-9_ ]+")) return "이름에는 한글, 영문, 숫자, 밑줄(_), 공백만 쓸 수 있습니다.";
        if (name.equals("확인")) return "'확인'은 이름으로 쓸 수 없습니다.";
        String lower = name.toLowerCase(Locale.ROOT);
        for (String w : plugin.getConfig().getStringList("land.blocked-words")) {
            if (!w.isBlank() && lower.contains(w.toLowerCase(Locale.ROOT))) return "사용할 수 없는 단어가 포함되어 있습니다.";
        }
        return null;
    }

    // ---------- 점령 ----------
    /** 성공하면 null, 실패하면 사유 문자열. */
    public String claim(Player p, String name) {
        name = name == null ? "" : name.trim();
        String err = validateName(name);
        if (err != null) return err;

        Location loc = p.getLocation();
        if (plugin.getConfig().getStringList("land.blocked-worlds").contains(loc.getWorld().getName())) {
            return "이 월드에서는 영토를 점령할 수 없습니다.";
        }
        Key k = keyOf(loc);
        Territory ex = map.get(k);
        if (ex != null) {
            return ex.owner.equals(p.getUniqueId()) ? "이미 내 영토입니다." : "이미 " + nameOf(ex.owner) + " 님의 영토입니다.";
        }
        if (byName(p.getUniqueId(), name) != null) return "같은 이름의 영토가 이미 있습니다.";
        int max = maxPerPlayer();
        if (max > 0 && ownedBy(p.getUniqueId()).size() >= max) return "영토는 최대 " + max + "개까지 가질 수 있습니다.";

        long price = quote(p, loc).price();
        if (!plugin.withdrawCents(p.getUniqueId(), price)) {
            return "잔고가 부족합니다. (필요: " + BankPlugin.money(price) + ")";
        }
        Territory t = new Territory();
        t.world = k.world();
        t.cx = k.x();
        t.cz = k.z();
        t.owner = p.getUniqueId();
        t.name = name;
        t.createdAt = System.currentTimeMillis();
        t.acquiredAt = t.createdAt;
        t.lastTaxDay = LocalDate.now().toEpochDay();
        map.put(k, t);
        save();
        plugin.log("LAND_CLAIM " + p.getName() + " (" + p.getUniqueId() + ") '" + name + "' " + k.world() + " " + k.x() + "," + k.z()
                + " price=" + BankPlugin.money(price));
        plugin.ding(p);
        return null;
    }

    /** 영토 해제. refund 가 true 면 환급. 이 영토의 주인에게 환급된 센트를 반환. */
    public long release(Territory t, boolean refund) {
        map.remove(new Key(t.world, t.cx, t.cz));
        onRemoved.accept(t);
        long back = 0;
        if (refund) {
            back = priceCents() * refundPercent() / 100;
            if (back > 0) plugin.depositCents(t.owner, back);
        }
        save();
        return back;
    }

    // ---------- 땅 시장 ----------
    public static String biomeKo(String key) {
        String k = key == null ? "" : key.toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return "알 수 없음";
        if (k.contains("desert")) return "사막";
        if (k.contains("badlands") || k.contains("mesa")) return "악지";
        if (k.contains("ocean") || k.contains("sea")) return "바다";
        if (k.contains("river")) return "강";
        if (k.contains("beach") || k.contains("shore")) return "해변";
        if (k.contains("jungle")) return "정글";
        if (k.contains("cherry")) return "벚나무 숲";
        if (k.contains("taiga")) return "타이가";
        if (k.contains("forest") || k.contains("woods")) return "숲";
        if (k.contains("swamp") || k.contains("mangrove")) return "늪";
        if (k.contains("savanna")) return "사바나";
        if (k.contains("snow") || k.contains("frozen") || k.contains("ice")) return "설원";
        if (k.contains("peak") || k.contains("mountain") || k.contains("windswept") || k.contains("hills") || k.contains("stony")) return "산악";
        if (k.contains("mushroom")) return "버섯";
        if (k.contains("cave") || k.contains("dripstone") || k.contains("lush")) return "동굴";
        if (k.contains("plains") || k.contains("meadow")) return "평원";
        if (k.contains("nether") || k.contains("basalt") || k.contains("crimson") || k.contains("warped")) return "네더";
        if (k.contains("end")) return "디엔드";
        return key;
    }

    public static org.bukkit.Material biomeIcon(String key) {
        String k = key == null ? "" : key.toLowerCase(Locale.ROOT);
        if (k.contains("desert")) return org.bukkit.Material.SAND;
        if (k.contains("badlands") || k.contains("mesa")) return org.bukkit.Material.TERRACOTTA;
        if (k.contains("ocean") || k.contains("sea") || k.contains("river")) return org.bukkit.Material.PRISMARINE;
        if (k.contains("beach") || k.contains("shore")) return org.bukkit.Material.SANDSTONE;
        if (k.contains("jungle")) return org.bukkit.Material.JUNGLE_LOG;
        if (k.contains("cherry")) return org.bukkit.Material.CHERRY_LOG;
        if (k.contains("taiga")) return org.bukkit.Material.SPRUCE_LOG;
        if (k.contains("forest") || k.contains("woods")) return org.bukkit.Material.OAK_LOG;
        if (k.contains("swamp") || k.contains("mangrove")) return org.bukkit.Material.MUD;
        if (k.contains("savanna")) return org.bukkit.Material.ACACIA_LOG;
        if (k.contains("snow") || k.contains("frozen") || k.contains("ice")) return org.bukkit.Material.SNOW_BLOCK;
        if (k.contains("peak") || k.contains("mountain") || k.contains("windswept") || k.contains("hills") || k.contains("stony")) return org.bukkit.Material.STONE;
        if (k.contains("mushroom")) return org.bukkit.Material.RED_MUSHROOM_BLOCK;
        if (k.contains("nether")) return org.bukkit.Material.NETHERRACK;
        return org.bukkit.Material.GRASS_BLOCK;
    }

    public String validateDesc(String d) {
        if (d.length() > descMax()) return "설명은 최대 " + descMax() + "자까지 쓸 수 있습니다.";
        String lower = d.toLowerCase(Locale.ROOT);
        for (String w : plugin.getConfig().getStringList("land.blocked-words")) {
            if (!w.isBlank() && lower.contains(w.toLowerCase(Locale.ROOT))) return "사용할 수 없는 단어가 포함되어 있습니다.";
        }
        return null;
    }

    /** 판매 등록. 성공하면 null. shopCount 는 이 영토 안의 상점 수. */
    public String list(Territory t, long priceCents, String desc, String biome, int shopCount) {
        if (t.listed) return "이미 판매 중입니다. 가격을 바꾸려면 /영토 판매취소 후 다시 등록하세요.";
        if (t.unpaidDays > 0) return "밀린 세금을 먼저 내야 판매할 수 있습니다.";
        if (shopCount > 0) return "이 영토 안의 상점을 먼저 모두 삭제해야 합니다. (/상점 삭제)";
        if (priceCents < marketMinCents() || priceCents > marketMaxCents()) {
            return "가격은 " + BankPlugin.money(marketMinCents()) + " ~ " + BankPlugin.money(marketMaxCents()) + " 사이여야 합니다.";
        }
        String e = validateDesc(desc);
        if (e != null) return e;
        t.listed = true;
        t.listPrice = priceCents;
        t.listDesc = desc;
        t.biome = biome == null ? "" : biome;
        t.listedAt = System.currentTimeMillis();
        save();
        return null;
    }

    public void unlist(Territory t) {
        t.listed = false;
        t.listPrice = 0;
        t.listDesc = "";
        t.listedAt = 0;
        save();
    }

    public List<Territory> listings() {
        List<Territory> out = new ArrayList<>();
        for (Territory t : map.values()) if (t.listed) out.add(t);
        return out;
    }

    public String uniqueName(UUID owner, String base) {
        if (byName(owner, base) == null) return base;
        for (int i = 2; i < 1000; i++) {
            String suffix = "_" + i;
            String cand = (base.length() + suffix.length() > 16 ? base.substring(0, 16 - suffix.length()) : base) + suffix;
            if (byName(owner, cand) == null) return cand;
        }
        return base;
    }

    /** 시장에서 구매. newName 이 null/빈 값이면 기존 이름 유지. 성공하면 null. */
    public String buyListed(Player buyer, Territory t, String newName) {
        if (!t.listed) return "판매 중인 영토가 아닙니다.";
        if (t.owner.equals(buyer.getUniqueId())) return "내 영토는 살 수 없습니다.";
        int max = maxPerPlayer();
        if (max > 0 && ownedBy(buyer.getUniqueId()).size() >= max) return "영토는 최대 " + max + "개까지 가질 수 있습니다.";

        String name;
        if (newName == null || newName.isBlank()) {
            name = uniqueName(buyer.getUniqueId(), t.name);
        } else {
            name = newName.trim();
            String e = validateName(name);
            if (e != null) return e;
            if (byName(buyer.getUniqueId(), name) != null) return "같은 이름의 영토가 이미 있습니다.";
        }

        long price = t.listPrice;
        if (!plugin.withdrawCents(buyer.getUniqueId(), price)) {
            return "잔고가 부족합니다. (필요: " + BankPlugin.money(price) + ")";
        }
        long fee = price * marketFeePercent(t.owner) / 100;
        long proceeds = price - fee;
        UUID seller = t.owner;
        plugin.depositCents(seller, proceeds);

        plugin.log("LAND_MARKET_SALE buyer=" + buyer.getName() + " (" + buyer.getUniqueId() + ") seller=" + nameOf(seller)
                + " (" + seller + ") '" + name + "' " + t.world + " " + t.cx + "," + t.cz
                + " price=" + BankPlugin.money(price) + " fee=" + BankPlugin.money(fee));
        plugin.ding(buyer);
        t.owner = buyer.getUniqueId();
        t.name = name;
        t.acquiredAt = System.currentTimeMillis();
        t.lastTaxDay = LocalDate.now().toEpochDay();
        t.unpaidDays = 0;
        t.trusted.clear();
        t.flags.clear();
        t.listed = false;
        t.listPrice = 0;
        t.listDesc = "";
        t.listedAt = 0;
        t.adTotal = 0;
        t.adDesc = "";
        save();

        Player sp = Bukkit.getPlayer(seller);
        if (sp != null) {
            sp.sendMessage(net.kyori.adventure.text.Component.text(
                    "[영토] " + buyer.getName() + " 님이 '" + name + "' 영토를 구매했습니다. +" + BankPlugin.money(proceeds),
                    net.kyori.adventure.text.format.NamedTextColor.GREEN));
        }
        return null;
    }

    /** 홍보금이 있는 영토 (많은 순). */
    public List<Territory> promoted() {
        List<Territory> out = new ArrayList<>();
        for (Territory t : map.values()) if (t.adTotal > 0) out.add(t);
        out.sort((a, b) -> Long.compare(b.adTotal, a.adTotal));
        return out;
    }

    // ---------- 세금 ----------
    public void start() {
        // 10분마다 검사 (자정이 지나면 하루치 세금 징수)
        taxTask = Bukkit.getScheduler().runTaskTimer(plugin, this::collectTax, 20L * 30, 20L * 60 * 10);
    }

    public void stop() {
        if (taxTask != null) taxTask.cancel();
    }

    public void collectTax() {
        long today = LocalDate.now().toEpochDay();
        boolean changed = false;
        List<Territory> release = new ArrayList<>();

        for (Territory t : new ArrayList<>(map.values())) {
            long missed = today - t.lastTaxDay;
            if (missed <= 0) continue;
            long tax = taxFor(t.owner);
            changed = true;
            if (tax <= 0) { t.lastTaxDay = today; continue; }
            for (long i = 0; i < missed; i++) {
                if (plugin.withdrawCents(t.owner, tax)) {
                    taxCollectedCents += tax;
                    t.unpaidDays = 0;
                    t.lastTaxDay++;
                } else {
                    t.unpaidDays++;
                    t.lastTaxDay++;
                    if (t.unpaidDays >= graceDays()) { release.add(t); break; }
                }
            }
            t.lastTaxDay = today;
        }
        for (Territory t : release) {
            map.remove(new Key(t.world, t.cx, t.cz));
            onRemoved.accept(t);
            Bukkit.getLogger().info("[SimpleBank] 세금 미납으로 영토 해제: " + t.name + " (" + nameOf(t.owner) + ")");
            Player p = Bukkit.getPlayer(t.owner);
            if (p != null) p.sendMessage(net.kyori.adventure.text.Component.text(
                    "[영토] 세금을 " + graceDays() + "일 이상 내지 못해 '" + t.name + "' 영토가 해제되었습니다.",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
        }
        if (changed) save();
    }

    // ---------- 저장 / 불러오기 ----------
    private void load() {
        if (!file.exists()) return;
        YamlConfiguration c = YamlConfiguration.loadConfiguration(file);
        taxCollectedCents = c.getLong("stats.tax");
        ConfigurationSection sec = c.getConfigurationSection("t");
        if (sec == null) return;
        for (String idx : sec.getKeys(false)) {
            try {
                ConfigurationSection s = sec.getConfigurationSection(idx);
                if (s == null) continue;
                Territory t = new Territory();
                t.world = s.getString("world");
                t.cx = s.getInt("cx");
                t.cz = s.getInt("cz");
                t.owner = UUID.fromString(s.getString("owner", ""));
                t.name = s.getString("name", "");
                t.createdAt = s.getLong("created");
                t.acquiredAt = s.getLong("acquired", t.createdAt);
                t.lastTaxDay = s.getLong("last-tax-day", LocalDate.now().toEpochDay());
                t.unpaidDays = s.getInt("unpaid");
                for (String u : s.getStringList("trusted")) {
                    try { t.trusted.add(UUID.fromString(u)); } catch (IllegalArgumentException ignored) { }
                }
                ConfigurationSection f = s.getConfigurationSection("flags");
                if (f != null) for (String key : f.getKeys(false)) t.flags.put(key, f.getBoolean(key));
                t.adTotal = s.getLong("ad.total");
                t.adDesc = s.getString("ad.desc", "");
                t.listed = s.getBoolean("sale.listed");
                t.listPrice = s.getLong("sale.price");
                t.listDesc = s.getString("sale.desc", "");
                t.biome = s.getString("sale.biome", "");
                t.listedAt = s.getLong("sale.at");
                if (t.world != null) map.put(new Key(t.world, t.cx, t.cz), t);
            } catch (Exception ex) {
                plugin.getLogger().warning("territories.yml 항목을 건너뜁니다: " + idx);
            }
        }
    }

    public void save() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("stats.tax", taxCollectedCents);
        int i = 0;
        for (Territory t : map.values()) {
            String b = "t." + (i++) + ".";
            c.set(b + "world", t.world);
            c.set(b + "cx", t.cx);
            c.set(b + "cz", t.cz);
            c.set(b + "owner", t.owner.toString());
            c.set(b + "name", t.name);
            c.set(b + "created", t.createdAt);
            c.set(b + "acquired", t.acquiredAt);
            c.set(b + "last-tax-day", t.lastTaxDay);
            c.set(b + "unpaid", t.unpaidDays);
            List<String> tr = new ArrayList<>();
            for (UUID u : t.trusted) tr.add(u.toString());
            c.set(b + "trusted", tr);
            for (Map.Entry<String, Boolean> e : t.flags.entrySet()) c.set(b + "flags." + e.getKey(), e.getValue());
            c.set(b + "ad.total", t.adTotal);
            c.set(b + "ad.desc", t.adDesc);
            c.set(b + "sale.listed", t.listed);
            c.set(b + "sale.price", t.listPrice);
            c.set(b + "sale.desc", t.listDesc);
            c.set(b + "sale.biome", t.biome);
            c.set(b + "sale.at", t.listedAt);
        }
        try {
            plugin.getDataFolder().mkdirs();
            File tmp = new File(plugin.getDataFolder(), "territories.yml.tmp");
            c.save(tmp);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            plugin.getLogger().severe("territories.yml 저장 실패: " + ex.getMessage());
        }
    }
}
