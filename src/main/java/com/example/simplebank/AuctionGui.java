package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/** /경매 GUI: 목록(분류, 정렬, 검색, 페이지), 내 경매, 보관함. */
public class AuctionGui implements Listener {

    private static final int PAGE = 45;
    private static final String[] SORTS = {"최신 등록순", "가격 낮은순", "가격 높은순", "만료 임박순"};
    private static final String[] CATS = {"전체", "블록", "장비", "음식", "광물/재료", "기타"};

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
    }

    private final BankPlugin plugin;
    private final AuctionManager auction;

    private static class Pending {
        long id;
        long price;
        long time;
    }

    private final Map<UUID, Pending> pending = new HashMap<>();

    private static class Holder implements InventoryHolder {
        Inventory inv;
        boolean mine;
        int page, sort, cat;
        String query = "";
        final List<Long> ids = new ArrayList<>();
        final List<Long> prices = new ArrayList<>();
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    private static class BoxHolder implements InventoryHolder {
        Inventory inv;
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    public AuctionGui(BankPlugin plugin, AuctionManager auction) {
        this.plugin = plugin;
        this.auction = auction;
    }

    // ---------- 분류 / 검색 ----------
    private static int categoryOf(Material m) {
        String n = m.name();
        if (n.endsWith("_SWORD") || n.endsWith("_AXE") || n.endsWith("_PICKAXE") || n.endsWith("_SHOVEL")
                || n.endsWith("_HOE") || n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE")
                || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS") || n.equals("BOW") || n.equals("CROSSBOW")
                || n.equals("TRIDENT") || n.equals("SHIELD") || n.equals("ELYTRA") || n.equals("MACE")
                || n.equals("FISHING_ROD") || n.equals("SHEARS") || n.equals("FLINT_AND_STEEL")) return 2;
        if (m.isEdible()) return 3;
        if (n.endsWith("_INGOT") || n.endsWith("_NUGGET") || n.startsWith("RAW_") || n.equals("DIAMOND")
                || n.equals("EMERALD") || n.equals("COAL") || n.equals("CHARCOAL") || n.equals("LAPIS_LAZULI")
                || n.equals("REDSTONE") || n.equals("QUARTZ") || n.equals("AMETHYST_SHARD")
                || n.equals("NETHERITE_SCRAP") || n.equals("STICK") || n.equals("STRING") || n.equals("LEATHER")) return 4;
        if (m.isBlock()) return 1;
        return 5;
    }

    private static boolean matches(AuctionManager.Listing l, int cat, String q) {
        if (cat > 0 && categoryOf(l.item.getType()) != cat) return false;
        if (q == null || q.isEmpty()) return true;
        String query = q.toLowerCase(Locale.ROOT);
        String name = l.item.getType().name().toLowerCase(Locale.ROOT);
        String hay = name + " " + name.replace('_', ' ');
        ItemMeta meta = l.item.getItemMeta();
        if (meta != null && meta.hasDisplayName()) {
            hay += " " + net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(meta.displayName()).toLowerCase(Locale.ROOT);
        }
        if (hay.contains(query)) return true;
        for (Map.Entry<String, String> e : KO.entrySet()) {
            if (query.contains(e.getKey()) && hay.contains(e.getValue())) return true;
        }
        return false;
    }

    // ---------- 목록 ----------
    public void open(Player p, boolean mine, int page, int sort, int cat, String query) {
        List<AuctionManager.Listing> list = new ArrayList<>();
        for (AuctionManager.Listing l : auction.all()) {
            if (mine && !l.seller.equals(p.getUniqueId())) continue;
            if (!matches(l, cat, query)) continue;
            list.add(l);
        }
        switch (sort) {
            case 1 -> list.sort(Comparator.comparingLong(l -> l.price));
            case 2 -> list.sort((a, b) -> Long.compare(b.price, a.price));
            case 3 -> list.sort(Comparator.comparingLong(l -> l.expiresAt));
            default -> list.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        }
        int pages = Math.max(1, (list.size() + PAGE - 1) / PAGE);
        page = Math.max(0, Math.min(page, pages - 1));

        Holder h = new Holder();
        h.mine = mine;
        h.page = page;
        h.sort = sort;
        h.cat = cat;
        h.query = query == null ? "" : query;
        Inventory inv = Bukkit.createInventory(h, 54,
                Component.text((mine ? "내 경매" : "경매장") + " (" + (page + 1) + "/" + pages + ")"));
        h.inv = inv;

        int from = page * PAGE;
        for (int i = 0; i < PAGE && from + i < list.size(); i++) {
            AuctionManager.Listing l = list.get(from + i);
            inv.setItem(i, icon(l, p));
            h.ids.add(l.id);
            h.prices.add(l.price);
        }
        inv.setItem(45, nav(Material.ARROW, "이전 페이지", NamedTextColor.WHITE));
        inv.setItem(46, nav(Material.HOPPER, "분류: " + CATS[cat] + " (클릭하여 변경)", NamedTextColor.WHITE));
        inv.setItem(47, nav(Material.COMPARATOR, "정렬: " + SORTS[sort] + " (클릭하여 변경)", NamedTextColor.WHITE));
        inv.setItem(48, nav(Material.OAK_SIGN, h.query.isEmpty() ? "검색: 없음 (/경매 검색 <단어>)" : "검색: " + h.query + " (클릭하여 해제)", NamedTextColor.WHITE));
        inv.setItem(49, nav(Material.CHEST, mine ? "전체 경매 보기" : "내 경매 보기 (" + auction.countOf(p.getUniqueId()) + "/" + auction.maxPerPlayer(p.getUniqueId()) + ")", NamedTextColor.YELLOW));
        inv.setItem(50, nav(Material.ENDER_CHEST, "보관함 (" + auction.boxOf(p.getUniqueId()).size() + "개)", NamedTextColor.AQUA));
        inv.setItem(53, nav(Material.ARROW, "다음 페이지", NamedTextColor.WHITE));
        p.openInventory(inv);
    }

    private static Component plain(String s, NamedTextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack nav(Material m, String name, NamedTextColor c) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(plain(name, c));
        it.setItemMeta(meta);
        return it;
    }

    private static String remaining(long ms) {
        long mins = Math.max(0, ms / 60_000);
        return (mins / 60) + "시간 " + (mins % 60) + "분";
    }

    private ItemStack icon(AuctionManager.Listing l, Player viewer) {
        ItemStack it = l.item.clone();
        ItemMeta meta = it.getItemMeta();
        List<Component> lore = meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
        lore.add(Component.empty());
        lore.add(plain("가격: " + BankPlugin.money(l.price), NamedTextColor.GREEN).decorate(TextDecoration.BOLD));
        lore.add(plain("판매자: " + l.sellerName, NamedTextColor.GRAY));
        lore.add(plain("남은 시간: " + remaining(l.expiresAt - System.currentTimeMillis()), NamedTextColor.GRAY));
        if (l.seller.equals(viewer.getUniqueId())) {
            lore.add(plain("내 상품 - 클릭: 등록 취소", NamedTextColor.RED));
        } else {
            lore.add(plain("클릭: 구매 (같은 칸을 한 번 더 클릭하면 확정)", NamedTextColor.YELLOW));
        }
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    // ---------- 보관함 ----------
    public void openBox(Player p) {
        BoxHolder h = new BoxHolder();
        Inventory inv = Bukkit.createInventory(h, 54, Component.text("경매 보관함"));
        h.inv = inv;
        List<ItemStack> list = auction.boxOf(p.getUniqueId());
        for (int i = 0; i < Math.min(54, list.size()); i++) {
            ItemStack it = list.get(i).clone();
            ItemMeta meta = it.getItemMeta();
            List<Component> lore = meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
            lore.add(Component.empty());
            lore.add(plain("클릭: 인벤토리로 받기", NamedTextColor.YELLOW));
            meta.lore(lore);
            it.setItemMeta(meta);
            inv.setItem(i, it);
        }
        p.openInventory(inv);
    }

    // ---------- 이벤트 ----------
    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (top.getHolder() instanceof Holder h) {
            e.setCancelled(true);
            if (!(e.getWhoClicked() instanceof Player p)) return;
            if (e.getClickedInventory() != top) return;
            clickList(p, h, e.getRawSlot());
        } else if (top.getHolder() instanceof BoxHolder) {
            e.setCancelled(true);
            if (!(e.getWhoClicked() instanceof Player p)) return;
            if (e.getClickedInventory() != top) return;
            if (e.getRawSlot() < 0 || e.getRawSlot() >= 54) return;
            if (auction.claim(p, e.getRawSlot())) {
                openBox(p);
            } else if (e.getRawSlot() < auction.boxOf(p.getUniqueId()).size()) {
                p.sendMessage(Component.text("[경매] 인벤토리에 자리가 부족합니다.", NamedTextColor.RED));
            }
        }
    }

    private void clickList(Player p, Holder h, int slot) {
        if (slot == 45) { open(p, h.mine, h.page - 1, h.sort, h.cat, h.query); return; }
        if (slot == 53) { open(p, h.mine, h.page + 1, h.sort, h.cat, h.query); return; }
        if (slot == 46) { open(p, h.mine, 0, h.sort, (h.cat + 1) % CATS.length, h.query); return; }
        if (slot == 47) { open(p, h.mine, 0, (h.sort + 1) % SORTS.length, h.cat, h.query); return; }
        if (slot == 48) { open(p, h.mine, 0, h.sort, h.cat, ""); return; }
        if (slot == 49) { open(p, !h.mine, 0, h.sort, h.cat, h.query); return; }
        if (slot == 50) { openBox(p); return; }
        if (slot < 0 || slot >= h.ids.size()) return;

        long id = h.ids.get(slot);
        long shownPrice = h.prices.get(slot);
        AuctionManager.Listing l = auction.byId(id);
        if (l == null) {
            p.sendMessage(Component.text("[경매] 이미 팔렸거나 취소된 상품입니다.", NamedTextColor.RED));
            open(p, h.mine, h.page, h.sort, h.cat, h.query);
            return;
        }
        if (l.price != shownPrice) {
            p.sendMessage(Component.text("[경매] 가격이 바뀌었습니다. 목록을 새로 불러옵니다.", NamedTextColor.RED));
            open(p, h.mine, h.page, h.sort, h.cat, h.query);
            return;
        }
        if (l.seller.equals(p.getUniqueId())) {
            String err = auction.cancel(p, l);
            p.sendMessage(Component.text(err == null ? "[경매] 등록을 취소했습니다." : "[경매] " + err,
                    err == null ? NamedTextColor.GREEN : NamedTextColor.RED));
            open(p, h.mine, h.page, h.sort, h.cat, h.query);
            return;
        }

        long now = System.currentTimeMillis();
        Pending pe = pending.get(p.getUniqueId());
        if (pe != null && pe.id == id && pe.price == shownPrice && now - pe.time < 10_000) {
            pending.remove(p.getUniqueId());
            String err = auction.buy(p, l);
            if (err != null) {
                p.sendMessage(Component.text("[경매] " + err, NamedTextColor.RED));
            } else {
                p.sendMessage(Component.text("[경매] 구매했습니다! (-" + BankPlugin.money(shownPrice) + ")", NamedTextColor.GREEN));
            }
            open(p, h.mine, h.page, h.sort, h.cat, h.query);
            return;
        }
        Pending np = new Pending();
        np.id = id;
        np.price = shownPrice;
        np.time = now;
        pending.put(p.getUniqueId(), np);
        p.sendMessage(Component.text("[경매] " + BankPlugin.money(shownPrice)
                + " - 10초 안에 같은 칸을 한 번 더 클릭하면 구매합니다.", NamedTextColor.YELLOW));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        InventoryHolder hd = e.getView().getTopInventory().getHolder();
        if (hd instanceof Holder || hd instanceof BoxHolder) e.setCancelled(true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline()) return;
            int n = auction.boxOf(p.getUniqueId()).size();
            if (n > 0 && plugin.setting(p.getUniqueId(), "auctionnotice")) {
                p.sendMessage(Component.text("[경매] 보관함에 아이템이 " + n + "개 있습니다. (/경매 보관함)", NamedTextColor.YELLOW));
            }
        }, 60L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { pending.remove(e.getPlayer().getUniqueId()); }
}
