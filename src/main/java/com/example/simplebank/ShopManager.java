package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/** 상자 상점: 주인이 없어도 상자를 우클릭하면 구매할 수 있다. */
public class ShopManager {

    public static class Shop {
        public UUID owner;
        public String world;
        public final List<int[]> blocks = new ArrayList<>(); // 상자 칸 (1개 또는 2개)
        public int[] sign;                                   // 표지판 위치 (없을 수 있음)
        public boolean buyType;                              // true 면 매입 상점 (주인이 사들임)
        public int stockCache = -1;                          // 마지막으로 확인한 재고 (판매 상점)
        public int capCache = -1;                            // 마지막으로 확인한 빈 공간 (매입 상점)
        public ItemStack item;                               // 수량 1짜리 견본
        public int qty = 1;
        public long priceCents;
        public long createdAt;
        public long sold;                                    // 누적 판매 횟수
        public long revenue;                                 // 누적 수익 (센트)
    }

    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
    private static final int HISTORY_MAX = 30;

    private final BankPlugin plugin;
    private final LandManager lands;
    private final File file;
    private final List<Shop> shops = new ArrayList<>();
    private final Map<String, Shop> byBlock = new HashMap<>();
    private final Map<UUID, LinkedList<String>> history = new HashMap<>();
    private long totalVolume = 0;

    public ShopManager(BankPlugin plugin, LandManager lands) {
        this.plugin = plugin;
        this.lands = lands;
        this.file = new File(plugin.getDataFolder(), "shops.yml");
        load();
    }

    // ---------- 설정 ----------
    public long minPriceCents() { return Math.round(plugin.getConfig().getDouble("shop.min-price-usd", 0.01) * 100); }
    public long maxPriceCents() { return Math.round(plugin.getConfig().getDouble("shop.max-price-usd", 1000000) * 100); }
    /** 등급별 상점 개수 제한 (0 이하 = 무제한). */
    public int maxPerPlayer(java.util.UUID id) { return plugin.premium().shopLimit(plugin.premium().tier(id)); }
    public long totalVolumeCents() { return totalVolume; }
    public int count() { return shops.size(); }

    // ---------- 조회 ----------
    private static String key(String world, int x, int y, int z) { return world + ":" + x + ":" + y + ":" + z; }
    private static String key(Block b) { return key(b.getWorld().getName(), b.getX(), b.getY(), b.getZ()); }

    public Shop at(Block b) { return byBlock.get(key(b)); }
    public boolean isShopBlock(Block b) { return byBlock.containsKey(key(b)); }

    public boolean isShopSign(Block b) {
        for (Shop s : shops) {
            if (s.sign != null && s.world.equals(b.getWorld().getName())
                    && s.sign[0] == b.getX() && s.sign[1] == b.getY() && s.sign[2] == b.getZ()) return true;
        }
        return false;
    }

    public List<Shop> ownedBy(UUID id) {
        List<Shop> out = new ArrayList<>();
        for (Shop s : shops) if (s.owner.equals(id)) out.add(s);
        return out;
    }

    public int countIn(Territory t) {
        int n = 0;
        for (Shop s : shops) if (inTerritory(s, t)) n++;
        return n;
    }

    private boolean inTerritory(Shop s, Territory t) {
        if (!s.world.equals(t.world)) return false;
        int[] b = s.blocks.get(0);
        return (b[0] >> 4) == t.cx && (b[2] >> 4) == t.cz;
    }

    public List<Shop> all() { return shops; }

    // ---------- 재고 ----------
    public Inventory inventoryOf(Shop s) {
        World w = Bukkit.getWorld(s.world);
        if (w == null) return null;
        int[] b = s.blocks.get(0);
        Block block = w.getBlockAt(b[0], b[1], b[2]);
        if (block.getState() instanceof Container c) return c.getInventory();
        return null;
    }

    public int stock(Shop s) {
        Inventory inv = inventoryOf(s);
        if (inv == null) return 0;
        int n = 0;
        for (ItemStack it : inv.getContents()) {
            if (it != null && it.isSimilar(s.item)) n += it.getAmount();
        }
        return n;
    }

    // ---------- 생성 / 삭제 ----------
    /** 상자 반쪽의 짝(큰 상자)을 찾는다. */
    private Block partnerOf(Block b) {
        if (b.getType() != Material.CHEST && b.getType() != Material.TRAPPED_CHEST) return null;
        if (!(b.getState() instanceof Container c)) return null;
        InventoryHolder h = c.getInventory().getHolder();
        if (!(h instanceof org.bukkit.block.DoubleChest dc)) return null;
        Location center = dc.getLocation();
        Block best = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockFace f : SIDES) {
            Block n = b.getRelative(f);
            if (n.getType() != b.getType()) continue;
            double ax = (b.getX() + n.getX()) / 2.0;
            double az = (b.getZ() + n.getZ()) / 2.0;
            double d0 = Math.abs(ax - center.getX()) + Math.abs(az - center.getZ());
            double d1 = Math.abs(ax + 0.5 - center.getX()) + Math.abs(az + 0.5 - center.getZ());
            double score = Math.min(d0, d1);
            if (score < bestScore) { bestScore = score; best = n; }
        }
        return best;
    }

    public static boolean isShopContainer(Block b) {
        Material m = b.getType();
        return m == Material.CHEST || m == Material.TRAPPED_CHEST || m == Material.BARREL;
    }

    /** 성공하면 null, 실패하면 사유. */
    public String create(Player p, Block chest, ItemStack hand, long priceCents, int qty, boolean buyType) {
        if (!isShopContainer(chest)) return "상자나 통만 상점으로 쓸 수 있습니다.";
        if (hand == null || hand.getType().isAir()) return "팔 물건을 손에 들고 사용하세요.";
        Territory t = lands.at(chest);
        if (t == null) return "점령한 영토 안에서만 상점을 만들 수 있습니다.";
        if (!t.owner.equals(p.getUniqueId())) return "내 영토 안에서만 상점을 만들 수 있습니다.";
        if (t.listed) return "판매 중인 영토에서는 상점을 만들 수 없습니다.";
        if (isShopBlock(chest)) return "이미 상점입니다.";
        Block partner = partnerOf(chest);
        if (partner != null && isShopBlock(partner)) return "이미 상점입니다.";
        if (partner != null && lands.at(partner) != t) return "큰 상자의 반쪽이 영토 밖에 있습니다.";
        if (priceCents < minPriceCents() || priceCents > maxPriceCents()) {
            return "가격은 " + BankPlugin.money(minPriceCents()) + " ~ " + BankPlugin.money(maxPriceCents()) + " 사이여야 합니다.";
        }
        int max = maxPerPlayer(p.getUniqueId());
        if (max > 0 && ownedBy(p.getUniqueId()).size() >= max) return "상점은 최대 " + max + "개까지 만들 수 있습니다. (프리미엄 등급이 높으면 더 만들 수 있습니다: /프리미엄)";

        int stack = Math.max(1, hand.getMaxStackSize());
        if (qty < 1 || qty > stack) return "수량은 1 ~ " + stack + " 사이여야 합니다.";

        Shop s = new Shop();
        s.owner = p.getUniqueId();
        s.world = chest.getWorld().getName();
        s.blocks.add(new int[]{chest.getX(), chest.getY(), chest.getZ()});
        if (partner != null) s.blocks.add(new int[]{partner.getX(), partner.getY(), partner.getZ()});
        s.item = hand.clone();
        s.item.setAmount(1);
        s.qty = qty;
        s.buyType = buyType;
        s.priceCents = priceCents;
        s.createdAt = System.currentTimeMillis();

        // 표지판 (빈 옆면이 있을 때만)
        outer:
        for (Block base : partner == null ? List.of(chest) : List.of(chest, partner)) {
            for (BlockFace f : SIDES) {
                Block target = base.getRelative(f);
                if (partner != null && target.equals(base.equals(chest) ? partner : chest)) continue;
                if (!target.getType().isAir()) continue;
                if (lands.at(target) != t) continue;
                target.setType(Material.OAK_WALL_SIGN, false);
                WallSign data = (WallSign) target.getBlockData();
                data.setFacing(f);
                target.setBlockData(data, false);
                s.sign = new int[]{target.getX(), target.getY(), target.getZ()};
                break outer;
            }
        }

        shops.add(s);
        for (int[] b : s.blocks) byBlock.put(key(s.world, b[0], b[1], b[2]), s);
        updateSign(s);
        save();
        return null;
    }

    public void updateSign(Shop s) {
        if (s.sign == null) return;
        World w = Bukkit.getWorld(s.world);
        if (w == null) return;
        Block b = w.getBlockAt(s.sign[0], s.sign[1], s.sign[2]);
        if (!(b.getState() instanceof Sign sign)) return;
        SignSide side = sign.getSide(Side.FRONT);
        side.line(0, s.buyType ? Component.text("[매입]", NamedTextColor.DARK_BLUE) : Component.text("[상점]", NamedTextColor.DARK_GREEN));
        side.line(1, Component.translatable(s.item.getType().translationKey()));
        side.line(2, Component.text(s.qty + "개 " + BankPlugin.money(s.priceCents)));
        side.line(3, Component.text(LandManager.nameOf(s.owner)));
        sign.setWaxed(true);
        sign.update();
    }

    public void setPrice(Shop s, long cents) {
        s.priceCents = cents;
        updateSign(s);
        save();
    }

    public void remove(Shop s) {
        shops.remove(s);
        for (int[] b : s.blocks) byBlock.remove(key(s.world, b[0], b[1], b[2]));
        if (s.sign != null) {
            World w = Bukkit.getWorld(s.world);
            if (w != null) {
                Block sb = w.getBlockAt(s.sign[0], s.sign[1], s.sign[2]);
                if (sb.getState() instanceof Sign) sb.setType(Material.AIR, false);
            }
        }
        save();
    }

    public void removeIn(Territory t) {
        for (Shop s : new ArrayList<>(shops)) if (inTerritory(s, t)) remove(s);
    }

    // ---------- 재고 캐시 / 매입 ----------
    public boolean loaded(Shop s) {
        World w = Bukkit.getWorld(s.world);
        if (w == null) return false;
        int[] b = s.blocks.get(0);
        return w.isChunkLoaded(b[0] >> 4, b[2] >> 4);
    }

    private static int capacityOf(Inventory inv, ItemStack item) {
        int cap = 0;
        int max = item.getMaxStackSize();
        for (ItemStack it : inv.getStorageContents()) {
            if (it == null || it.getType().isAir()) cap += max;
            else if (it.isSimilar(item)) cap += Math.max(0, max - it.getAmount());
        }
        return cap;
    }

    /** 청크가 로드돼 있을 때만 상자를 실제로 읽어 캐시를 갱신한다. (청크를 강제로 로드하지 않는다) */
    public void refreshCache(Shop s) {
        if (!loaded(s)) return;
        Inventory inv = inventoryOf(s);
        if (inv == null) return;
        if (s.buyType) s.capCache = capacityOf(inv, s.item);
        else s.stockCache = stock(s);
    }

    /** 판매 상점: 재고. 매입 상점: 지금 사들일 수 있는 개수 (빈 공간, 주인 잔고 중 작은 쪽). 모르면 -1. */
    public int available(Shop s) {
        refreshCache(s);
        if (s.buyType) {
            if (s.capCache < 0) return -1;
            long lots = s.priceCents <= 0 ? 0 : plugin.account(s.owner).cents / s.priceCents;
            long byMoney = lots * s.qty;
            return (int) Math.min(s.capCache, Math.min(byMoney, Integer.MAX_VALUE));
        }
        return s.stockCache;
    }

    public void refreshNear(Player p) {
        for (Shop s : shops) {
            if (!s.world.equals(p.getWorld().getName())) continue;
            int[] b = s.blocks.get(0);
            if (Math.abs(b[0] - p.getLocation().getBlockX()) <= 8 && Math.abs(b[2] - p.getLocation().getBlockZ()) <= 8) {
                refreshCache(s);
            }
        }
    }

    public List<Shop> shopsIn(Territory t) {
        List<Shop> out = new ArrayList<>();
        for (Shop s : shops) if (inTerritory(s, t)) out.add(s);
        return out;
    }

    public String validateAdDesc(String d) {
        int max = Math.max(0, plugin.getConfig().getInt("shop.ad.desc-max", 30));
        if (d.length() > max) return "홍보 설명은 최대 " + max + "자까지 쓸 수 있습니다.";
        String lower = d.toLowerCase(java.util.Locale.ROOT);
        for (String w : plugin.getConfig().getStringList("land.blocked-words")) {
            if (!w.isBlank() && lower.contains(w.toLowerCase(java.util.Locale.ROOT))) return "사용할 수 없는 단어가 포함되어 있습니다.";
        }
        return null;
    }

    /** 매입 상점에 손님이 아이템을 판다. 성공하면 null. */
    public String sellTo(Player p, Shop s) {
        if (!s.buyType) return "매입 상점이 아닙니다.";
        if (s.owner.equals(p.getUniqueId())) return "내 상점입니다.";
        Inventory inv = inventoryOf(s);
        if (inv == null) return "상점 상자를 찾을 수 없습니다.";

        int have = 0;
        for (ItemStack it : p.getInventory().getStorageContents()) {
            if (it != null && it.isSimilar(s.item)) have += it.getAmount();
        }
        if (have < s.qty) return "팔 아이템이 부족합니다. (필요: " + s.qty + "개)";
        if (capacityOf(inv, s.item) < s.qty) return "상점 상자에 자리가 없어 매입할 수 없습니다.";
        if (!plugin.hasCents(s.owner, s.priceCents)) return "상점 주인의 잔고가 부족합니다.";

        ItemStack take = s.item.clone();
        take.setAmount(s.qty);
        Map<Integer, ItemStack> left = p.getInventory().removeItem(take);
        if (!left.isEmpty()) {
            int notRemoved = 0;
            for (ItemStack l : left.values()) notRemoved += l.getAmount();
            int removed = s.qty - notRemoved;
            if (removed > 0) {
                ItemStack back = s.item.clone();
                back.setAmount(removed);
                p.getInventory().addItem(back);
            }
            return "팔 아이템이 부족합니다.";
        }
        Map<Integer, ItemStack> over = inv.addItem(take.clone());
        if (!over.isEmpty()) {
            int notAdded = 0;
            for (ItemStack o : over.values()) notAdded += o.getAmount();
            int added = s.qty - notAdded;
            if (added > 0) {
                ItemStack a = s.item.clone();
                a.setAmount(added);
                inv.removeItem(a);
            }
            p.getInventory().addItem(take.clone());
            return "상점 상자에 자리가 없어 매입할 수 없습니다.";
        }
        if (!plugin.withdrawCents(s.owner, s.priceCents)) {
            inv.removeItem(take.clone());
            p.getInventory().addItem(take.clone());
            return "상점 주인의 잔고가 부족합니다.";
        }
        plugin.depositCents(p.getUniqueId(), s.priceCents);

        s.sold++;
        s.revenue += s.priceCents;
        totalVolume += s.priceCents;
        refreshCache(s);
        addHistory(s.owner, System.currentTimeMillis() + "|" + p.getName() + "|" + s.item.getType().name()
                + "|" + s.qty + "|" + (-s.priceCents));
        save();
        plugin.log("SHOP_BUYBACK seller=" + p.getName() + " (" + p.getUniqueId() + ") owner=" + LandManager.nameOf(s.owner)
                + " (" + s.owner + ") " + s.item.getType() + " x" + s.qty + " price=" + BankPlugin.money(s.priceCents));
        plugin.ding(p);

        Player owner = Bukkit.getPlayer(s.owner);
        if (owner != null && plugin.setting(s.owner, "shopnotice")) {
            owner.sendMessage(Component.text("[상점] " + p.getName() + " 님에게서 ").color(NamedTextColor.GREEN)
                    .append(Component.translatable(s.item.getType().translationKey()))
                    .append(Component.text(" " + s.qty + "개를 매입했습니다. -" + BankPlugin.money(s.priceCents))));
        }
        return null;
    }

    // ---------- 구매 ----------
    private int capacityFor(Player p, ItemStack item) {
        PlayerInventory pi = p.getInventory();
        int cap = 0;
        int max = item.getMaxStackSize();
        for (ItemStack it : pi.getStorageContents()) {
            if (it == null || it.getType().isAir()) cap += max;
            else if (it.isSimilar(item)) cap += Math.max(0, max - it.getAmount());
        }
        return cap;
    }

    /** 성공하면 null, 실패하면 사유. */
    public String buy(Player p, Shop s) {
        if (s.owner.equals(p.getUniqueId())) return "내 상점입니다.";
        Inventory inv = inventoryOf(s);
        if (inv == null) return "상점 상자를 찾을 수 없습니다.";
        if (stock(s) < s.qty) return "재고가 부족합니다.";
        if (capacityFor(p, s.item) < s.qty) return "인벤토리에 자리가 부족합니다.";
        if (!plugin.hasCents(p.getUniqueId(), s.priceCents)) return "잔고가 부족합니다. (필요: " + BankPlugin.money(s.priceCents) + ")";

        ItemStack take = s.item.clone();
        take.setAmount(s.qty);
        Map<Integer, ItemStack> left = inv.removeItem(take);
        if (!left.isEmpty()) {
            // 일부만 빠졌다면 되돌린다
            int removed = s.qty;
            for (ItemStack l : left.values()) removed -= l.getAmount();
            if (removed > 0) {
                ItemStack back = s.item.clone();
                back.setAmount(removed);
                inv.addItem(back);
            }
            return "재고가 부족합니다.";
        }
        if (!plugin.withdrawCents(p.getUniqueId(), s.priceCents)) {
            inv.addItem(take);
            return "잔고가 부족합니다.";
        }
        plugin.depositCents(s.owner, s.priceCents);
        Map<Integer, ItemStack> over = p.getInventory().addItem(take.clone());
        for (ItemStack o : over.values()) p.getWorld().dropItemNaturally(p.getLocation(), o);

        s.sold++;
        s.revenue += s.priceCents;
        totalVolume += s.priceCents;
        refreshCache(s);
        addHistory(s.owner, System.currentTimeMillis() + "|" + p.getName() + "|" + s.item.getType().name()
                + "|" + s.qty + "|" + s.priceCents);
        save();

        plugin.log("SHOP_SALE buyer=" + p.getName() + " (" + p.getUniqueId() + ") owner=" + LandManager.nameOf(s.owner)
                + " (" + s.owner + ") " + s.item.getType() + " x" + s.qty + " price=" + BankPlugin.money(s.priceCents));
        plugin.ding(p);
        Player owner = Bukkit.getPlayer(s.owner);
        if (owner != null && plugin.setting(s.owner, "shopnotice")) {
            owner.sendMessage(Component.text("[상점] " + p.getName() + " 님이 ").color(NamedTextColor.GREEN)
                    .append(Component.translatable(s.item.getType().translationKey()))
                    .append(Component.text(" " + s.qty + "개를 구매했습니다. +" + BankPlugin.money(s.priceCents))));
        }
        return null;
    }

    private void addHistory(UUID owner, String line) {
        LinkedList<String> l = history.computeIfAbsent(owner, k -> new LinkedList<>());
        l.addFirst(line);
        while (l.size() > HISTORY_MAX) l.removeLast();
    }

    public List<String> historyOf(UUID owner) {
        return history.getOrDefault(owner, new LinkedList<>());
    }

    // ---------- 저장 / 불러오기 ----------
    private void load() {
        if (!file.exists()) return;
        YamlConfiguration c = YamlConfiguration.loadConfiguration(file);
        totalVolume = c.getLong("stats.volume");
        ConfigurationSection sec = c.getConfigurationSection("shops");
        if (sec != null) {
            for (String idx : sec.getKeys(false)) {
                try {
                    ConfigurationSection x = sec.getConfigurationSection(idx);
                    if (x == null) continue;
                    Shop s = new Shop();
                    s.owner = UUID.fromString(x.getString("owner", ""));
                    s.world = x.getString("world");
                    for (String b : x.getStringList("blocks")) {
                        String[] p = b.split(",");
                        s.blocks.add(new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])});
                    }
                    String sg = x.getString("sign");
                    if (sg != null && !sg.isEmpty()) {
                        String[] p = sg.split(",");
                        s.sign = new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])};
                    }
                    s.item = ItemStack.deserializeBytes(Base64.getDecoder().decode(x.getString("item", "")));
                    s.qty = x.getInt("qty", 1);
                    s.buyType = x.getBoolean("buy");
                    s.stockCache = x.getInt("stock", -1);
                    s.capCache = x.getInt("cap", -1);
                    s.priceCents = x.getLong("price");
                    s.createdAt = x.getLong("created");
                    s.sold = x.getLong("sold");
                    s.revenue = x.getLong("revenue");
                    if (s.world == null || s.blocks.isEmpty() || s.item == null) continue;
                    shops.add(s);
                    for (int[] b : s.blocks) byBlock.put(key(s.world, b[0], b[1], b[2]), s);
                } catch (Exception ex) {
                    plugin.getLogger().warning("shops.yml 항목을 건너뜁니다: " + idx);
                }
            }
        }
        ConfigurationSection h = c.getConfigurationSection("history");
        if (h != null) {
            for (String u : h.getKeys(false)) {
                try {
                    history.put(UUID.fromString(u), new LinkedList<>(h.getStringList(u)));
                } catch (IllegalArgumentException ignored) { }
            }
        }
    }

    public void save() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("stats.volume", totalVolume);
        int i = 0;
        for (Shop s : shops) {
            String b = "shops." + (i++) + ".";
            c.set(b + "owner", s.owner.toString());
            c.set(b + "world", s.world);
            List<String> bl = new ArrayList<>();
            for (int[] x : s.blocks) bl.add(x[0] + "," + x[1] + "," + x[2]);
            c.set(b + "blocks", bl);
            c.set(b + "sign", s.sign == null ? "" : s.sign[0] + "," + s.sign[1] + "," + s.sign[2]);
            c.set(b + "item", Base64.getEncoder().encodeToString(s.item.serializeAsBytes()));
            c.set(b + "qty", s.qty);
            c.set(b + "buy", s.buyType);
            c.set(b + "stock", s.stockCache);
            c.set(b + "cap", s.capCache);
            c.set(b + "price", s.priceCents);
            c.set(b + "created", s.createdAt);
            c.set(b + "sold", s.sold);
            c.set(b + "revenue", s.revenue);
        }
        for (Map.Entry<UUID, LinkedList<String>> e : history.entrySet()) {
            c.set("history." + e.getKey(), new ArrayList<>(e.getValue()));
        }
        try {
            plugin.getDataFolder().mkdirs();
            File tmp = new File(plugin.getDataFolder(), "shops.yml.tmp");
            c.save(tmp);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            plugin.getLogger().severe("shops.yml 저장 실패: " + ex.getMessage());
        }
    }
}
