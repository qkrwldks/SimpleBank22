package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class ShopListener implements Listener {

    private static final String BYPASS = "simplebank.land.bypass";

    private final BankPlugin plugin;
    private final ShopManager shops;
    private final Map<UUID, Long> pendingTime = new HashMap<>();
    private final Map<UUID, ShopManager.Shop> pendingShop = new HashMap<>();

    public ShopListener(BankPlugin plugin, ShopManager shops) {
        this.plugin = plugin;
        this.shops = shops;
    }

    private boolean isManager(Player p, ShopManager.Shop s) {
        return s.owner.equals(p.getUniqueId()) || p.hasPermission(BYPASS);
    }

    /** 상점 상자 우클릭 = 구매. 주인(또는 우회 권한자)은 평소처럼 상자를 연다. */
    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() != EquipmentSlot.HAND) return;
        Block b = e.getClickedBlock();
        if (b == null) return;
        ShopManager.Shop s = shops.at(b);
        if (s == null) return;
        Player p = e.getPlayer();
        if (isManager(p, s)) return;

        e.setCancelled(true);

        long now = System.currentTimeMillis();
        Long last = pendingTime.get(p.getUniqueId());
        if (last != null && now - last < 10_000 && pendingShop.get(p.getUniqueId()) == s) {
            String err = s.buyType ? shops.sellTo(p, s) : shops.buy(p, s);
            pendingTime.put(p.getUniqueId(), now);
            if (err != null) {
                p.sendMessage(Component.text("[상점] " + err, NamedTextColor.RED));
            } else if (s.buyType) {
                p.sendMessage(Component.text("[상점] ", NamedTextColor.GOLD)
                        .append(Component.translatable(s.item.getType().translationKey(), NamedTextColor.GREEN))
                        .append(Component.text(" " + s.qty + "개를 팔았습니다. (+" + BankPlugin.money(s.priceCents) + ")", NamedTextColor.GREEN)));
            } else {
                p.sendMessage(Component.text("[상점] ", NamedTextColor.GOLD)
                        .append(Component.translatable(s.item.getType().translationKey(), NamedTextColor.GREEN))
                        .append(Component.text(" " + s.qty + "개를 구매했습니다. (-" + BankPlugin.money(s.priceCents) + ")", NamedTextColor.GREEN)));
            }
            return;
        }
        pendingShop.put(p.getUniqueId(), s);
        pendingTime.put(p.getUniqueId(), now);
        int stock = shops.stock(s);
        p.sendMessage(Component.text(s.buyType ? "[매입] " : "[상점] ", NamedTextColor.GOLD)
                .append(Component.translatable(s.item.getType().translationKey(), NamedTextColor.WHITE))
                .append(Component.text(" " + s.qty + "개 / " + BankPlugin.money(s.priceCents)
                        + (s.buyType ? " (이 가격에 사들입니다, 주인 " + LandManager.nameOf(s.owner) + ")"
                                     : " (재고 " + stock + "개, 판매자 " + LandManager.nameOf(s.owner) + ")"), NamedTextColor.WHITE)));
        p.sendMessage(Component.text(s.buyType ? "10초 안에 다시 우클릭하면 손에 든 인벤토리의 아이템을 팝니다."
                                               : "10초 안에 다시 우클릭하면 구매합니다.", NamedTextColor.YELLOW));
    }

    /** 상점 상자는 주인만 부술 수 있고, 부수면 상점도 삭제된다. */
    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        Player p = e.getPlayer();
        ShopManager.Shop s = shops.at(b);
        if (s != null) {
            if (isManager(p, s)) {
                shops.remove(s);
                p.sendMessage(Component.text("[상점] 상점이 삭제되었습니다.", NamedTextColor.YELLOW));
            } else {
                e.setCancelled(true);
                p.sendActionBar(Component.text("상점 상자는 주인만 부술 수 있습니다.", NamedTextColor.RED));
            }
            return;
        }
        if (shops.isShopSign(b)) {
            e.setCancelled(true);
            p.sendActionBar(Component.text("상점 표지판은 부술 수 없습니다.", NamedTextColor.RED));
        }
    }

    /** 주인이 상자를 닫으면 근처 상점의 재고 캐시를 갱신한다. */
    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (e.getPlayer() instanceof Player p) shops.refreshNear(p);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        pendingTime.remove(e.getPlayer().getUniqueId());
        pendingShop.remove(e.getPlayer().getUniqueId());
    }
}
