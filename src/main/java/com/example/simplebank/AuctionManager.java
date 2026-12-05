package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/** 경매장: 정가(즉시 구매) 방식. 수수료는 판매자 수익에서 뗀다. */
public class AuctionManager {

    public static class Listing {
        public long id;
        public UUID seller;
        public String sellerName;
        public ItemStack item;
        public long price;      // 센트
        public long createdAt;
        public long expiresAt;
    }

    private final BankPlugin plugin;
    private final File file;
    private final Map<Long, Listing> map = new LinkedHashMap<>();
    private final Map<UUID, List<ItemStack>> box = new HashMap<>();
    private long nextId = 1;
    private long volume = 0;
    private long feesTotal = 0;
    private BukkitTask task;

    public AuctionManager(BankPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "auction.yml");
        load();
    }

    // ---------- 설정 ----------
    public int feePercent() { return feePercent(null); }
    public int feePercent(java.util.UUID id) {
        int t = id == null ? 0 : plugin.premium().tier(id);
        return Math.min(100, Math.max(0, plugin.premium().auctionFeePercent(t)));
    }
    public int maxPerPlayer(java.util.UUID id) { return plugin.premium().auctionSlots(plugin.premium().tier(id)); }
    public long durationMs() { return Math.max(1, plugin.getConfig().getLong("auction.duration-hours", 48)) * 3600_000L; }
    public long minCents() { return Math.round(plugin.getConfig().getDouble("auction.min-price-usd", 0.01) * 100); }
    public long maxCents() { return Math.round(plugin.getConfig().getDouble("auction.max-price-usd", 1000000) * 100); }
    public long volumeCents() { return volume; }
    public long feesCents() { return feesTotal; }
    public int count() { return map.size(); }

    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::expire, 20L * 60, 20L * 60);
    }

    public void stop() {
        if (task != null) task.cancel();
    }

    // ---------- 조회 ----------
    public List<Listing> all() { return new ArrayList<>(map.values()); }
    public Listing byId(long id) { return map.get(id); }

    public int countOf(UUID id) {
        int n = 0;
        for (Listing l : map.values()) if (l.seller.equals(id)) n++;
        return n;
    }

    public List<ItemStack> boxOf(UUID id) {
        return box.computeIfAbsent(id, k -> new ArrayList<>());
    }

    // ---------- 등록 / 취소 / 구매 ----------
    public String list(Player p, long priceCents) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir()) return "팔 물건을 손에 들고 사용하세요.";
        if (priceCents < minCents() || priceCents > maxCents()) {
            return "가격은 " + BankPlugin.money(minCents()) + " ~ " + BankPlugin.money(maxCents()) + " 사이여야 합니다.";
        }
        int slots = maxPerPlayer(p.getUniqueId());
        if (countOf(p.getUniqueId()) >= slots) return "경매는 최대 " + slots + "개까지 등록할 수 있습니다.";

        Listing l = new Listing();
        l.id = nextId++;
        l.seller = p.getUniqueId();
        l.sellerName = p.getName();
        l.item = hand.clone();
        l.price = priceCents;
        l.createdAt = System.currentTimeMillis();
        l.expiresAt = l.createdAt + durationMs();
        p.getInventory().setItemInMainHand(null);
        map.put(l.id, l);
        save();
        plugin.log("AUCTION_LIST " + p.getName() + " (" + p.getUniqueId() + ") #" + l.id + " "
                + l.item.getType() + " x" + l.item.getAmount() + " price=" + BankPlugin.money(priceCents));
        return null;
    }

    /** 아이템을 인벤토리에 넣고, 들어가지 않은 만큼은 보관함으로. 보관함으로 갔으면 true. */
    private boolean giveOrBox(Player p, ItemStack item) {
        Map<Integer, ItemStack> left = p.getInventory().addItem(item.clone());
        if (left.isEmpty()) return false;
        for (ItemStack it : left.values()) boxOf(p.getUniqueId()).add(it);
        return true;
    }

    public String cancel(Player p, Listing l) {
        if (!map.containsKey(l.id)) return "이미 팔렸거나 취소된 상품입니다.";
        if (!l.seller.equals(p.getUniqueId())) return "내 상품이 아닙니다.";
        map.remove(l.id);
        boolean boxed = giveOrBox(p, l.item);
        save();
        plugin.log("AUCTION_CANCEL " + p.getName() + " #" + l.id);
        if (boxed) p.sendMessage(Component.text("[경매] 인벤토리가 가득 차서 일부가 보관함으로 갔습니다. (/경매 보관함)", NamedTextColor.YELLOW));
        return null;
    }

    public String buy(Player p, Listing l) {
        if (!map.containsKey(l.id)) return "이미 팔렸거나 취소된 상품입니다.";
        if (l.seller.equals(p.getUniqueId())) return "내 상품은 살 수 없습니다.";
        if (System.currentTimeMillis() >= l.expiresAt) return "만료된 상품입니다.";
        if (!plugin.withdrawCents(p.getUniqueId(), l.price)) return "잔고가 부족합니다. (필요: " + BankPlugin.money(l.price) + ")";

        map.remove(l.id);
        long fee = l.price * feePercent(l.seller) / 100;
        long proceeds = l.price - fee;
        plugin.depositCents(l.seller, proceeds);
        volume += l.price;
        feesTotal += fee;

        boolean boxed = giveOrBox(p, l.item);
        save();
        plugin.log("AUCTION_SALE buyer=" + p.getName() + " (" + p.getUniqueId() + ") seller=" + l.sellerName
                + " (" + l.seller + ") #" + l.id + " " + l.item.getType() + " x" + l.item.getAmount()
                + " price=" + BankPlugin.money(l.price) + " fee=" + BankPlugin.money(fee));
        plugin.ding(p);
        if (boxed) p.sendMessage(Component.text("[경매] 인벤토리가 가득 차서 일부가 보관함으로 갔습니다. (/경매 보관함)", NamedTextColor.YELLOW));

        Player sp = Bukkit.getPlayer(l.seller);
        if (sp != null && plugin.setting(l.seller, "auctionnotice")) {
            sp.sendMessage(Component.text("[경매] ", NamedTextColor.GOLD)
                    .append(Component.translatable(l.item.getType().translationKey(), NamedTextColor.WHITE))
                    .append(Component.text(" x" + l.item.getAmount() + " 판매 완료! +" + BankPlugin.money(proceeds)
                            + " (수수료 " + BankPlugin.money(fee) + ")", NamedTextColor.GREEN)));
        }
        return null;
    }

    /** 만료된 경매는 판매자 보관함으로. */
    public void expire() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (Listing l : new ArrayList<>(map.values())) {
            if (now < l.expiresAt) continue;
            map.remove(l.id);
            boxOf(l.seller).add(l.item);
            changed = true;
            plugin.log("AUCTION_EXPIRE " + l.sellerName + " #" + l.id + " " + l.item.getType() + " x" + l.item.getAmount());
            Player sp = Bukkit.getPlayer(l.seller);
            if (sp != null && plugin.setting(l.seller, "auctionnotice")) {
                sp.sendMessage(Component.text("[경매] 기간이 지난 상품이 보관함으로 돌아왔습니다. (/경매 보관함)", NamedTextColor.YELLOW));
            }
        }
        if (changed) save();
    }

    /** 보관함에서 한 칸 꺼내기. 성공하면 true. */
    public boolean claim(Player p, int index) {
        List<ItemStack> list = boxOf(p.getUniqueId());
        if (index < 0 || index >= list.size()) return false;
        ItemStack it = list.get(index);
        Map<Integer, ItemStack> left = p.getInventory().addItem(it.clone());
        if (!left.isEmpty()) {
            int leftAmt = 0;
            for (ItemStack l : left.values()) leftAmt += l.getAmount();
            int added = it.getAmount() - leftAmt;
            if (added > 0) {
                ItemStack back = it.clone();
                back.setAmount(added);
                p.getInventory().removeItem(back);
            }
            return false;
        }
        list.remove(index);
        save();
        return true;
    }

    // ---------- 저장 / 불러오기 ----------
    private static String enc(ItemStack it) { return Base64.getEncoder().encodeToString(it.serializeAsBytes()); }
    private static ItemStack dec(String s) { return ItemStack.deserializeBytes(Base64.getDecoder().decode(s)); }

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration c = YamlConfiguration.loadConfiguration(file);
        nextId = Math.max(1, c.getLong("next", 1));
        volume = c.getLong("stats.volume");
        feesTotal = c.getLong("stats.fees");
        ConfigurationSection ls = c.getConfigurationSection("listings");
        if (ls != null) {
            for (String key : ls.getKeys(false)) {
                try {
                    ConfigurationSection x = ls.getConfigurationSection(key);
                    if (x == null) continue;
                    Listing l = new Listing();
                    l.id = Long.parseLong(key);
                    l.seller = UUID.fromString(x.getString("seller", ""));
                    l.sellerName = x.getString("name", "?");
                    l.item = dec(x.getString("item", ""));
                    l.price = x.getLong("price");
                    l.createdAt = x.getLong("created");
                    l.expiresAt = x.getLong("expires");
                    map.put(l.id, l);
                    if (l.id >= nextId) nextId = l.id + 1;
                } catch (Exception ex) {
                    plugin.getLogger().warning("auction.yml 항목을 건너뜁니다: " + key);
                }
            }
        }
        ConfigurationSection bs = c.getConfigurationSection("box");
        if (bs != null) {
            for (String u : bs.getKeys(false)) {
                try {
                    List<ItemStack> list = new ArrayList<>();
                    for (String s : bs.getStringList(u)) list.add(dec(s));
                    box.put(UUID.fromString(u), list);
                } catch (Exception ex) {
                    plugin.getLogger().warning("auction.yml 보관함을 건너뜁니다: " + u);
                }
            }
        }
    }

    public void save() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("next", nextId);
        c.set("stats.volume", volume);
        c.set("stats.fees", feesTotal);
        for (Listing l : map.values()) {
            String b = "listings." + l.id + ".";
            c.set(b + "seller", l.seller.toString());
            c.set(b + "name", l.sellerName);
            c.set(b + "item", enc(l.item));
            c.set(b + "price", l.price);
            c.set(b + "created", l.createdAt);
            c.set(b + "expires", l.expiresAt);
        }
        for (Map.Entry<UUID, List<ItemStack>> e : box.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            List<String> out = new ArrayList<>();
            for (ItemStack it : e.getValue()) out.add(enc(it));
            c.set("box." + e.getKey(), out);
        }
        try {
            plugin.getDataFolder().mkdirs();
            File tmp = new File(plugin.getDataFolder(), "auction.yml.tmp");
            c.save(tmp);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            plugin.getLogger().severe("auction.yml 저장 실패: " + ex.getMessage());
        }
    }
}
