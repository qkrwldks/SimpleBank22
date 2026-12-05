package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/** /상점 검색 (정렬 버튼) 과 /상점 홍보 (홍보금 순위) GUI. */
public class ShopGui implements Listener {

    private static final int PAGE = 45;
    private static final String[] SORTS = {"수량 많은 순", "가까운 순", "가격 순"};

    private final BankPlugin plugin;
    private final ShopManager shops;
    private final LandManager lands;

    private static class SearchHolder implements InventoryHolder {
        Inventory inv;
        int page, sort;
        boolean buyMode;
        String query = "";
        final List<ShopManager.Shop> list = new ArrayList<>();
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    private static class PromoHolder implements InventoryHolder {
        Inventory inv;
        int page;
        final List<Territory> list = new ArrayList<>();
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    public ShopGui(BankPlugin plugin, ShopManager shops, LandManager lands) {
        this.plugin = plugin;
        this.shops = shops;
        this.lands = lands;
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

    private static double distance(Player p, ShopManager.Shop s) {
        if (!p.getWorld().getName().equals(s.world)) return Double.MAX_VALUE;
        int[] b = s.blocks.get(0);
        double dx = b[0] + 0.5 - p.getLocation().getX();
        double dz = b[2] + 0.5 - p.getLocation().getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    private long adOf(ShopManager.Shop s) {
        int[] b = s.blocks.get(0);
        Territory t = lands.at(s.world, b[0] >> 4, b[2] >> 4);
        return t == null ? 0 : t.adTotal;
    }

    private Territory terrOf(ShopManager.Shop s) {
        int[] b = s.blocks.get(0);
        return lands.at(s.world, b[0] >> 4, b[2] >> 4);
    }

    // ================= 검색 =================
    public void openSearch(Player p, String query, boolean buyMode, int sort, int page) {
        List<ShopManager.Shop> list = new ArrayList<>();
        Map<ShopManager.Shop, Integer> avail = new HashMap<>();
        for (ShopManager.Shop s : shops.all()) {
            if (s.buyType != buyMode) continue;
            if (!ItemSearch.matches(s.item, query)) continue;
            int av = shops.available(s);
            if (av >= 0 && av < s.qty) continue; // 품절 / 매입 불가는 숨김
            avail.put(s, av);
            list.add(s);
        }
        Comparator<ShopManager.Shop> byAd = (a, b) -> Long.compare(adOf(b), adOf(a));
        Comparator<ShopManager.Shop> main = switch (sort) {
            case 1 -> Comparator.comparingDouble(s -> distance(p, s));
            case 2 -> buyMode
                    ? (a, b) -> Double.compare((double) b.priceCents / b.qty, (double) a.priceCents / a.qty)
                    : Comparator.comparingDouble(s -> (double) s.priceCents / s.qty);
            default -> (a, b) -> Integer.compare(avail.get(b), avail.get(a));
        };
        list.sort(byAd.thenComparing(main));

        int pages = Math.max(1, (list.size() + PAGE - 1) / PAGE);
        page = Math.max(0, Math.min(page, pages - 1));

        SearchHolder h = new SearchHolder();
        h.page = page;
        h.sort = sort;
        h.buyMode = buyMode;
        h.query = query == null ? "" : query;
        Inventory inv = Bukkit.createInventory(h, 54, Component.text((buyMode ? "상점 검색 [매입]" : "상점 검색 [판매]")
                + " (" + (page + 1) + "/" + pages + ")"));
        h.inv = inv;

        int from = page * PAGE;
        for (int i = 0; i < PAGE && from + i < list.size(); i++) {
            ShopManager.Shop s = list.get(from + i);
            h.list.add(s);
            inv.setItem(i, searchIcon(p, s, avail.get(s)));
        }
        String sortName = SORTS[sort];
        if (sort == 0) sortName = buyMode ? "매입 수량 많은 순" : "재고 많은 순";
        if (sort == 2) sortName = buyMode ? "비싸게 사 주는 순" : "싼 순";
        inv.setItem(45, nav(Material.ARROW, "이전 페이지", NamedTextColor.WHITE));
        inv.setItem(47, nav(Material.COMPARATOR, "정렬: " + sortName + " (클릭하여 변경)", NamedTextColor.WHITE));
        inv.setItem(48, nav(Material.OAK_SIGN, h.query.isEmpty() ? "검색어: 전체 (/상점 검색 <아이템>)" : "검색어: " + h.query + " (클릭하여 해제)", NamedTextColor.WHITE));
        inv.setItem(49, nav(buyMode ? Material.EMERALD : Material.CHEST,
                buyMode ? "매입 상점 보는 중 (클릭: 판매 상점 보기)" : "판매 상점 보는 중 (클릭: 매입 상점 보기)", NamedTextColor.YELLOW));
        inv.setItem(53, nav(Material.ARROW, "다음 페이지", NamedTextColor.WHITE));
        p.openInventory(inv);
    }

    private ItemStack searchIcon(Player p, ShopManager.Shop s, int avail) {
        ItemStack it = s.item.clone();
        it.setAmount(Math.max(1, Math.min(s.qty, it.getMaxStackSize())));
        ItemMeta meta = it.getItemMeta();
        List<Component> lore = meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
        lore.add(Component.empty());
        Territory t = terrOf(s);
        if (t != null && t.adTotal > 0) {
            lore.add(plain("★ 홍보 중" + (t.adDesc.isEmpty() ? "" : ": " + t.adDesc), NamedTextColor.GOLD));
        }
        lore.add(plain((s.buyType ? "매입가: " : "가격: ") + s.qty + "개 / " + BankPlugin.money(s.priceCents), NamedTextColor.GREEN)
                .decorate(TextDecoration.BOLD));
        if (s.buyType) {
            lore.add(plain("지금 매입 가능: " + (avail < 0 ? "확인 안 됨" : avail + "개"), NamedTextColor.GRAY));
        } else {
            lore.add(plain("재고: " + (avail < 0 ? "확인 안 됨" : avail + "개"), NamedTextColor.GRAY));
        }
        lore.add(plain("주인: " + LandManager.nameOf(s.owner), NamedTextColor.GRAY));
        int[] b = s.blocks.get(0);
        lore.add(plain("위치: " + s.world + " (" + b[0] + ", " + b[1] + ", " + b[2] + ")", NamedTextColor.GRAY));
        double d = distance(p, s);
        lore.add(plain("거리: " + (d == Double.MAX_VALUE ? "다른 월드" : Math.round(d) + "m"), NamedTextColor.GRAY));
        lore.add(plain("클릭: 나침반이 이 상점을 가리킵니다", NamedTextColor.YELLOW));
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    // ================= 홍보 순위 =================
    public void openPromo(Player p, int page) {
        List<Territory> list = new ArrayList<>();
        for (Territory t : lands.promoted()) {
            if (shops.countIn(t) > 0) list.add(t);
        }
        int pages = Math.max(1, (list.size() + PAGE - 1) / PAGE);
        page = Math.max(0, Math.min(page, pages - 1));

        PromoHolder h = new PromoHolder();
        h.page = page;
        Inventory inv = Bukkit.createInventory(h, 54, Component.text("상점 홍보 순위 (" + (page + 1) + "/" + pages + ")"));
        h.inv = inv;

        int from = page * PAGE;
        for (int i = 0; i < PAGE && from + i < list.size(); i++) {
            Territory t = list.get(from + i);
            h.list.add(t);
            inv.setItem(i, promoIcon(p, t, from + i + 1));
        }
        inv.setItem(45, nav(Material.ARROW, "이전 페이지", NamedTextColor.WHITE));
        inv.setItem(49, nav(Material.OAK_SIGN, "내 영토에서 /상점 홍보 <금액> [설명] 으로 홍보하세요", NamedTextColor.YELLOW));
        inv.setItem(53, nav(Material.ARROW, "다음 페이지", NamedTextColor.WHITE));
        p.openInventory(inv);
    }

    private ItemStack promoIcon(Player p, Territory t, int rank) {
        List<ShopManager.Shop> in = shops.shopsIn(t);
        ItemStack it = new ItemStack(in.isEmpty() ? Material.CHEST : in.get(0).item.getType());
        ItemMeta meta = it.getItemMeta();
        meta.displayName(plain("#" + rank + "  " + t.name, rank == 1 ? NamedTextColor.GOLD : NamedTextColor.YELLOW)
                .decorate(TextDecoration.BOLD));
        List<Component> lore = new ArrayList<>();
        lore.add(plain("주인: " + LandManager.nameOf(t.owner), NamedTextColor.WHITE));
        if (!t.adDesc.isEmpty()) lore.add(plain(t.adDesc, NamedTextColor.AQUA));
        lore.add(plain("누적 홍보금: " + BankPlugin.money(t.adTotal), NamedTextColor.GREEN));
        int cx = t.cx * 16 + 8;
        int cz = t.cz * 16 + 8;
        lore.add(plain("대략 위치: " + t.world + " (" + cx + ", " + cz + ")", NamedTextColor.GRAY));
        if (p.getWorld().getName().equals(t.world)) {
            double dx = cx - p.getLocation().getX();
            double dz = cz - p.getLocation().getZ();
            lore.add(plain("거리: 약 " + Math.round(Math.sqrt(dx * dx + dz * dz)) + "m", NamedTextColor.GRAY));
        }
        int sell = 0, buy = 0;
        for (ShopManager.Shop s : in) { if (s.buyType) buy++; else sell++; }
        lore.add(plain("상점: 판매 " + sell + "개, 매입 " + buy + "개", NamedTextColor.GRAY));
        StringBuilder names = new StringBuilder();
        Set<Material> seen = new LinkedHashSet<>();
        for (ShopManager.Shop s : in) seen.add(s.item.getType());
        int n = 0;
        for (Material m : seen) {
            if (n++ >= 5) { names.append("..."); break; }
            names.append(m.name().toLowerCase(Locale.ROOT).replace('_', ' ')).append(n < seen.size() ? ", " : "");
        }
        if (names.length() > 0) lore.add(plain("품목: " + names, NamedTextColor.GRAY));
        lore.add(Component.empty());
        lore.add(plain("클릭: 나침반이 이 영토를 가리킵니다", NamedTextColor.YELLOW));
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    // ================= 이벤트 =================
    private void point(Player p, World w, double x, double y, double z, String label) {
        if (w == null) return;
        p.setCompassTarget(new Location(w, x, y, z));
        p.sendMessage(Component.text("[상점] 나침반이 '" + label + "' 방향을 가리킵니다. (나침반을 손에 들고 확인하세요)"
                + (p.getWorld().equals(w) ? "" : " 다른 월드라서 이 월드에서는 방향이 맞지 않을 수 있습니다."), NamedTextColor.GREEN));
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        InventoryHolder hd = top.getHolder();
        if (hd instanceof SearchHolder h) {
            e.setCancelled(true);
            if (!(e.getWhoClicked() instanceof Player p)) return;
            if (e.getClickedInventory() != top) return;
            int slot = e.getRawSlot();
            if (slot == 45) { openSearch(p, h.query, h.buyMode, h.sort, h.page - 1); return; }
            if (slot == 53) { openSearch(p, h.query, h.buyMode, h.sort, h.page + 1); return; }
            if (slot == 47) { openSearch(p, h.query, h.buyMode, (h.sort + 1) % SORTS.length, 0); return; }
            if (slot == 48) { openSearch(p, "", h.buyMode, h.sort, 0); return; }
            if (slot == 49) { openSearch(p, h.query, !h.buyMode, 0, 0); return; }
            if (slot < 0 || slot >= h.list.size()) return;
            ShopManager.Shop s = h.list.get(slot);
            int[] b = s.blocks.get(0);
            point(p, Bukkit.getWorld(s.world), b[0] + 0.5, b[1], b[2] + 0.5, LandManager.nameOf(s.owner) + "의 상점");
        } else if (hd instanceof PromoHolder h) {
            e.setCancelled(true);
            if (!(e.getWhoClicked() instanceof Player p)) return;
            if (e.getClickedInventory() != top) return;
            int slot = e.getRawSlot();
            if (slot == 45) { openPromo(p, h.page - 1); return; }
            if (slot == 53) { openPromo(p, h.page + 1); return; }
            if (slot < 0 || slot >= h.list.size()) return;
            Territory t = h.list.get(slot);
            point(p, Bukkit.getWorld(t.world), t.cx * 16 + 8, p.getLocation().getY(), t.cz * 16 + 8, t.name);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        InventoryHolder hd = e.getView().getTopInventory().getHolder();
        if (hd instanceof SearchHolder || hd instanceof PromoHolder) e.setCancelled(true);
    }
}
