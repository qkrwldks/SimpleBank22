package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class ShopCommand implements CommandExecutor, TabCompleter {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final BankPlugin plugin;
    private final ShopManager shops;
    private final ShopGui gui;

    public ShopCommand(BankPlugin plugin, ShopManager shops, ShopGui gui) {
        this.plugin = plugin;
        this.shops = shops;
        this.gui = gui;
    }

    private void say(CommandSender s, String text, NamedTextColor c) {
        s.sendMessage(Component.text("[상점] ", NamedTextColor.GOLD).append(Component.text(text, c)));
    }
    private void ok(CommandSender s, String t) { say(s, t, NamedTextColor.GREEN); }
    private void err(CommandSender s, String t) { say(s, t, NamedTextColor.RED); }

    private void help(CommandSender s) {
        String[] lines = {
                "/상점 매도생성 <가격> [수량] (= /상점 생성) - 바라보는 상자에 손에 든 아이템을 판매 등록",
                "/상점 매입생성 <가격> [수량] - 바라보는 상자에서 손에 든 아이템을 사들임 (돈은 내 계좌에서 지급)",
                "/상점 매입 <아이템> - 그 아이템을 사 주는 상점 찾기 (수량/거리/가격 정렬)",
                "/상점 매도 <아이템> - 그 아이템을 파는 상점 찾기 (수량/거리/가격 정렬)",
                "/상점 홍보 - 홍보 순위 / 내 영토에서 /상점 홍보 <금액> [설명] 으로 홍보금 추가",
                "/상점 가격 <가격> - 바라보는 내 상점의 가격 변경",
                "/상점 삭제 - 바라보는 내 상점 삭제",
                "/상점 목록 - 내 상점 목록",
                "/상점 내역 - 최근 판매 내역",
                "구매: 상점 상자를 우클릭 (정보 확인 후 한 번 더 우클릭)"
        };
        for (String l : lines) s.sendMessage(Component.text(l, NamedTextColor.YELLOW));
    }

    private static Double parsePrice(String s) {
        try {
            double v = Double.parseDouble(s.replace(",", "").replace("$", ""));
            if (Double.isNaN(v) || Double.isInfinite(v) || v <= 0) return null;
            return v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private ShopManager.Shop lookedShop(Player p) {
        Block b = p.getTargetBlockExact(6);
        if (b == null) return null;
        return shops.at(b);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("플레이어만 사용할 수 있습니다.");
            return true;
        }
        if (a.length == 0) { help(p); return true; }
        switch (a[0]) {
            case "생성", "매도생성" -> create(p, a, false, a[0]);
            case "매입생성" -> create(p, a, true, a[0]);
            case "매입" -> gui.openSearch(p, a.length >= 2 ? String.join(" ", Arrays.copyOfRange(a, 1, a.length)).trim() : "", true, 0, 0);
            case "매도", "검색" -> gui.openSearch(p, a.length >= 2 ? String.join(" ", Arrays.copyOfRange(a, 1, a.length)).trim() : "", false, 0, 0);
            case "홍보" -> promo(p, a);
            case "가격" -> price(p, a);
            case "삭제" -> delete(p);
            case "목록" -> list(p);
            case "내역" -> history(p);
            case "관리" -> admin(p, a);
            default -> help(p);
        }
        return true;
    }

    private void create(Player p, String[] a, boolean buyType, String word) {
        if (a.length < 2) { err(p, "사용법: /상점 " + word + " <가격> [수량]"); return; }
        Double price = parsePrice(a[1]);
        if (price == null) { err(p, "가격이 올바르지 않습니다."); return; }
        int qty = 1;
        if (a.length >= 3) {
            try { qty = Integer.parseInt(a[2]); } catch (NumberFormatException e) { err(p, "수량이 올바르지 않습니다."); return; }
        }
        Block b = p.getTargetBlockExact(6);
        if (b == null) { err(p, "상자나 통을 바라보고 사용하세요."); return; }
        ItemStack hand = p.getInventory().getItemInMainHand();
        String e = shops.create(p, b, hand, Math.round(price * 100), qty, buyType);
        if (e != null) { err(p, e); return; }
        p.sendMessage(Component.text("[상점] ", NamedTextColor.GOLD)
                .append(Component.translatable(hand.getType().translationKey(), NamedTextColor.GREEN))
                .append(Component.text(" " + qty + "개 / " + BankPlugin.money(Math.round(price * 100))
                        + (buyType ? " 매입 상점을 만들었습니다. 상자에 빈 공간을 남겨 두고 계좌에 돈을 두세요."
                                   : " 상점을 만들었습니다. 상자에 물건을 채워 두세요."), NamedTextColor.GREEN)));
    }

    private void price(Player p, String[] a) {
        ShopManager.Shop s = lookedShop(p);
        if (s == null || (!s.owner.equals(p.getUniqueId()) && !p.hasPermission("simplebank.admin"))) {
            err(p, "내 상점 상자를 바라보고 사용하세요.");
            return;
        }
        if (a.length < 2) { err(p, "사용법: /상점 가격 <가격>"); return; }
        Double price = parsePrice(a[1]);
        long cents = price == null ? 0 : Math.round(price * 100);
        if (price == null || cents < shops.minPriceCents() || cents > shops.maxPriceCents()) {
            err(p, "가격은 " + BankPlugin.money(shops.minPriceCents()) + " ~ " + BankPlugin.money(shops.maxPriceCents()) + " 사이여야 합니다.");
            return;
        }
        shops.setPrice(s, cents);
        ok(p, "가격을 " + BankPlugin.money(cents) + " (으)로 바꿨습니다.");
    }

    private void delete(Player p) {
        ShopManager.Shop s = lookedShop(p);
        if (s == null || (!s.owner.equals(p.getUniqueId()) && !p.hasPermission("simplebank.admin"))) {
            err(p, "내 상점 상자를 바라보고 사용하세요.");
            return;
        }
        shops.remove(s);
        ok(p, "상점을 삭제했습니다. (상자 속 물건은 그대로 남아 있습니다)");
    }

    private void list(Player p) {
        List<ShopManager.Shop> mine = shops.ownedBy(p.getUniqueId());
        if (mine.isEmpty()) { say(p, "만든 상점이 없습니다.", NamedTextColor.WHITE); return; }
        say(p, "내 상점 " + mine.size() + "개", NamedTextColor.WHITE);
        for (ShopManager.Shop s : mine) {
            int[] b = s.blocks.get(0);
            int stock = shops.available(s);
            p.sendMessage(Component.text(" - " + (s.buyType ? "[매입] " : "[판매] "), NamedTextColor.GRAY)
                    .append(Component.translatable(s.item.getType().translationKey(), NamedTextColor.WHITE))
                    .append(Component.text(" " + s.qty + "개 " + BankPlugin.money(s.priceCents)
                            + " | " + (s.buyType ? "매입 가능 " : "재고 ") + (stock < 0 ? "?" : stock + "개")
                            + " | 거래 " + s.sold + "회 | (" + b[0] + ", " + b[1] + ", " + b[2] + ")",
                            stock >= 0 && stock < s.qty ? NamedTextColor.RED : NamedTextColor.GRAY)));
        }
    }

    private void history(Player p) {
        List<String> h = shops.historyOf(p.getUniqueId());
        if (h.isEmpty()) { say(p, "판매 내역이 없습니다.", NamedTextColor.WHITE); return; }
        say(p, "최근 판매 내역 (최대 30건)", NamedTextColor.WHITE);
        int n = 0;
        for (String line : h) {
            if (n++ >= 15) break;
            try {
                String[] x = line.split("\\|");
                String when = TIME.format(Instant.ofEpochMilli(Long.parseLong(x[0])).atZone(ZoneId.systemDefault()));
                Material m = Material.matchMaterial(x[2]);
                Component name = m == null ? Component.text(x[2]) : Component.translatable(m.translationKey());
                p.sendMessage(Component.text(" " + when + "  " + x[1] + "  ", NamedTextColor.GRAY)
                        .append(name.color(NamedTextColor.WHITE))
                        .append(Component.text(" x" + x[3] + "  " + BankPlugin.signedMoney(Long.parseLong(x[4])),
                                Long.parseLong(x[4]) >= 0 ? NamedTextColor.GREEN : NamedTextColor.RED)));
            } catch (Exception ignored) { }
        }
    }

    // ---------- 홍보 ----------
    private void promo(Player p, String[] a) {
        if (a.length == 1) { gui.openPromo(p, 0); return; }
        LandManager lands = plugin.lands();
        Territory t = lands.at(p.getLocation());
        if (t == null || !t.owner.equals(p.getUniqueId())) { err(p, "내 영토 위에서 사용하세요."); return; }

        if (a[1].equals("설명")) {
            String d = a.length >= 3 ? String.join(" ", Arrays.copyOfRange(a, 2, a.length)).trim() : "";
            String e = shops.validateAdDesc(d);
            if (e != null) { err(p, e); return; }
            t.adDesc = d;
            lands.save();
            ok(p, d.isEmpty() ? "홍보 설명을 지웠습니다." : "홍보 설명을 바꿨습니다.");
            return;
        }

        Double amount = parsePrice(a[1]);
        long cents = amount == null ? 0 : Math.round(amount * 100);
        long min = Math.round(plugin.getConfig().getDouble("shop.ad.min-usd", 10) * 100);
        if (amount == null || cents < min) { err(p, "홍보금은 최소 " + BankPlugin.money(min) + " 이상이어야 합니다. 사용법: /상점 홍보 <금액> [설명]"); return; }
        if (shops.countIn(t) == 0) { err(p, "이 영토 안에 상점이 있어야 홍보할 수 있습니다."); return; }
        String desc = a.length >= 3 ? String.join(" ", Arrays.copyOfRange(a, 2, a.length)).trim() : "";
        String de = shops.validateAdDesc(desc);
        if (de != null) { err(p, de); return; }
        if (!plugin.withdrawCents(p.getUniqueId(), cents)) { err(p, "잔고가 부족합니다. (필요: " + BankPlugin.money(cents) + ")"); return; }

        t.adTotal += cents;
        if (!desc.isEmpty()) t.adDesc = desc;
        lands.save();
        int rank = 1;
        for (Territory o : lands.all()) if (o != t && o.adTotal > t.adTotal) rank++;
        plugin.log("SHOP_AD " + p.getName() + " (" + p.getUniqueId() + ") '" + t.name + "' +" + BankPlugin.money(cents)
                + " total=" + BankPlugin.money(t.adTotal));
        ok(p, "홍보금 " + BankPlugin.money(cents) + " 을(를) 냈습니다. 누적 " + BankPlugin.money(t.adTotal) + " (현재 " + rank + "위)");
    }

    private void admin(Player p, String[] a) {
        if (!p.hasPermission("simplebank.admin")) { err(p, "권한이 없습니다."); return; }
        if (a.length < 2) { err(p, "사용법: /상점 관리 <통계|삭제>"); return; }
        switch (a[1]) {
            case "통계" -> {
                say(p, "전체 상점: " + shops.count() + "개, 누적 거래액: " + BankPlugin.money(shops.totalVolumeCents()), NamedTextColor.WHITE);
            }
            case "삭제" -> {
                ShopManager.Shop s = lookedShop(p);
                if (s == null) { err(p, "상점 상자를 바라보고 사용하세요."); return; }
                shops.remove(s);
                ok(p, "상점을 삭제했습니다.");
            }
            default -> err(p, "사용법: /상점 관리 <통계|삭제>");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            out.addAll(List.of("생성", "매도생성", "매입생성", "매입", "매도", "가격", "삭제", "목록", "내역", "홍보"));
            if (s.hasPermission("simplebank.admin")) out.add("관리");
        } else if (a.length == 2 && a[0].equals("홍보")) {
            out.add("설명");
        } else if (a.length == 2 && a[0].equals("관리")) {
            out.addAll(List.of("통계", "삭제"));
        }
        String prefix = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(prefix));
        return out;
    }
}
