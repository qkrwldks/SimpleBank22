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
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** /영토 시장 : 판매 중인 영토 목록 GUI. */
public class LandMarket implements Listener {

    private static final int PAGE = 45;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final String[] SORTS = {"가격 낮은순", "가격 높은순", "최신 등록순"};

    private final BankPlugin plugin;
    private final LandManager lands;

    private static class Pending {
        LandManager.Key key;
        long price;
        long time;
    }

    private final Map<UUID, Pending> pending = new HashMap<>();

    private static class Holder implements InventoryHolder {
        Inventory inv;
        int page;
        int sort;
        final List<LandManager.Key> keys = new ArrayList<>();
        final List<Long> prices = new ArrayList<>();
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    public LandMarket(BankPlugin plugin, LandManager lands) {
        this.plugin = plugin;
        this.lands = lands;
    }

    public void open(Player p, int page, int sort) {
        List<Territory> list = lands.listings();
        switch (sort) {
            case 1 -> list.sort((a, b) -> Long.compare(b.listPrice, a.listPrice));
            case 2 -> list.sort((a, b) -> Long.compare(b.listedAt, a.listedAt));
            default -> list.sort(Comparator.comparingLong(a -> a.listPrice));
        }
        int pages = Math.max(1, (list.size() + PAGE - 1) / PAGE);
        page = Math.max(0, Math.min(page, pages - 1));

        Holder h = new Holder();
        h.page = page;
        h.sort = sort;
        Inventory inv = Bukkit.createInventory(h, 54, Component.text("영토 시장 (" + (page + 1) + "/" + pages + ")"));
        h.inv = inv;

        int from = page * PAGE;
        for (int i = 0; i < PAGE && from + i < list.size(); i++) {
            Territory t = list.get(from + i);
            inv.setItem(i, icon(t, p));
            h.keys.add(new LandManager.Key(t.world, t.cx, t.cz));
            h.prices.add(t.listPrice);
        }
        inv.setItem(45, nav(Material.ARROW, "이전 페이지"));
        inv.setItem(49, nav(Material.HOPPER, "정렬: " + SORTS[sort] + " (클릭하여 변경)"));
        inv.setItem(53, nav(Material.ARROW, "다음 페이지"));
        p.openInventory(inv);
    }

    private ItemStack nav(Material m, String name) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(plain(name, NamedTextColor.WHITE));
        it.setItemMeta(meta);
        return it;
    }

    private static Component plain(String s, NamedTextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack icon(Territory t, Player viewer) {
        ItemStack it = new ItemStack(LandManager.biomeIcon(t.biome));
        ItemMeta meta = it.getItemMeta();
        meta.displayName(plain(t.name, NamedTextColor.YELLOW).decorate(TextDecoration.BOLD));
        List<Component> lore = new ArrayList<>();
        lore.add(plain("주인: " + LandManager.nameOf(t.owner), NamedTextColor.WHITE));
        lore.add(plain("위치: " + t.world + " (" + (t.cx * 16 + 8) + ", " + (t.cz * 16 + 8) + ")", NamedTextColor.GRAY));
        lore.add(plain("청크: " + t.cx + ", " + t.cz, NamedTextColor.GRAY));
        lore.add(plain("바이옴: " + LandManager.biomeKo(t.biome), NamedTextColor.GRAY));
        lore.add(plain("점령일: " + DATE.format(Instant.ofEpochMilli(t.createdAt).atZone(ZoneId.systemDefault())), NamedTextColor.GRAY));
        lore.add(plain("현 주인 소유 시작: " + DATE.format(Instant.ofEpochMilli(t.acquiredAt).atZone(ZoneId.systemDefault())), NamedTextColor.GRAY));
        lore.add(plain("하루 유지세: " + BankPlugin.money(lands.taxCents()), NamedTextColor.GRAY));
        if (!t.listDesc.isEmpty()) {
            lore.add(Component.empty());
            for (String line : wrap(t.listDesc, 20)) lore.add(plain(line, NamedTextColor.AQUA));
        }
        lore.add(Component.empty());
        lore.add(plain("가격: " + BankPlugin.money(t.listPrice), NamedTextColor.GREEN).decorate(TextDecoration.BOLD));
        if (t.owner.equals(viewer.getUniqueId())) {
            lore.add(plain("내 영토 - 클릭: 판매 취소", NamedTextColor.RED));
        } else {
            lore.add(plain("클릭: 구매 (같은 칸을 한 번 더 클릭하면 확정)", NamedTextColor.YELLOW));
        }
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    private static List<String> wrap(String s, int width) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < s.length(); i += width) out.add(s.substring(i, Math.min(s.length(), i + width)));
        return out;
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != top) return;

        int slot = e.getRawSlot();
        if (slot == 45) { open(p, h.page - 1, h.sort); return; }
        if (slot == 53) { open(p, h.page + 1, h.sort); return; }
        if (slot == 49) { open(p, 0, (h.sort + 1) % SORTS.length); return; }
        if (slot < 0 || slot >= h.keys.size()) return;

        LandManager.Key key = h.keys.get(slot);
        long shownPrice = h.prices.get(slot);
        Territory t = lands.at(key.world(), key.x(), key.z());
        if (t == null || !t.listed) {
            p.sendMessage(Component.text("[영토] 이미 팔렸거나 판매가 취소된 영토입니다.", NamedTextColor.RED));
            open(p, h.page, h.sort);
            return;
        }
        if (t.listPrice != shownPrice) {
            p.sendMessage(Component.text("[영토] 가격이 바뀌었습니다. 목록을 새로 불러옵니다.", NamedTextColor.RED));
            open(p, h.page, h.sort);
            return;
        }
        if (t.owner.equals(p.getUniqueId())) {
            lands.unlist(t);
            p.sendMessage(Component.text("[영토] '" + t.name + "' 판매를 취소했습니다.", NamedTextColor.GREEN));
            open(p, h.page, h.sort);
            return;
        }

        long now = System.currentTimeMillis();
        Pending pe = pending.get(p.getUniqueId());
        if (pe != null && key.equals(pe.key) && pe.price == shownPrice && now - pe.time < 10_000) {
            pending.remove(p.getUniqueId());
            String err = lands.buyListed(p, t, null);
            if (err != null) {
                p.sendMessage(Component.text("[영토] " + err, NamedTextColor.RED));
            } else {
                p.sendMessage(Component.text("[영토] '" + t.name + "' 영토를 구매했습니다! (-" + BankPlugin.money(shownPrice)
                        + ") 이름은 /영토 이름 으로 바꿀 수 있습니다.", NamedTextColor.GREEN));
            }
            p.closeInventory();
            return;
        }
        Pending np = new Pending();
        np.key = key;
        np.price = shownPrice;
        np.time = now;
        pending.put(p.getUniqueId(), np);
        p.sendMessage(Component.text("[영토] '" + t.name + "' " + BankPlugin.money(shownPrice)
                + " - 10초 안에 같은 칸을 한 번 더 클릭하면 구매합니다.", NamedTextColor.YELLOW));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { pending.remove(e.getPlayer().getUniqueId()); }
}
