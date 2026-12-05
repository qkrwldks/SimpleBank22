package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.*;

public class AuctionCommand implements CommandExecutor, TabCompleter {

    private final BankPlugin plugin;
    private final AuctionManager auction;
    private final AuctionGui gui;

    public AuctionCommand(BankPlugin plugin, AuctionManager auction, AuctionGui gui) {
        this.plugin = plugin;
        this.auction = auction;
        this.gui = gui;
    }

    private void say(CommandSender s, String t, NamedTextColor c) {
        s.sendMessage(Component.text("[경매] ", NamedTextColor.GOLD).append(Component.text(t, c)));
    }

    private void help(CommandSender s) {
        String[] lines = {
                "/경매 - 경매장 열기",
                "/경매 등록 <가격> - 손에 든 아이템(스택 전체)을 등록 (수수료 " + (s instanceof Player pl0 ? auction.feePercent(pl0.getUniqueId()) : auction.feePercent()) + "%는 판매 시 수익에서 차감)",
                "/경매 검색 <단어> - 아이템 검색 (예: 다이아, 곡괭이, diamond)",
                "/경매 내목록 - 내가 등록한 경매",
                "/경매 보관함 - 만료/취소로 돌아온 아이템 받기"
        };
        for (String l : lines) s.sendMessage(Component.text(l, NamedTextColor.YELLOW));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("플레이어만 사용할 수 있습니다.");
            return true;
        }
        if (a.length == 0) { gui.open(p, false, 0, 0, 0, ""); return true; }
        switch (a[0]) {
            case "등록" -> register(p, a);
            case "검색" -> {
                if (a.length < 2) { say(p, "사용법: /경매 검색 <단어>", NamedTextColor.RED); return true; }
                gui.open(p, false, 0, 0, 0, String.join(" ", Arrays.copyOfRange(a, 1, a.length)).trim());
            }
            case "내목록" -> gui.open(p, true, 0, 0, 0, "");
            case "보관함" -> gui.openBox(p);
            case "관리" -> admin(p, a);
            default -> help(p);
        }
        return true;
    }

    private void register(Player p, String[] a) {
        if (a.length < 2) { say(p, "사용법: /경매 등록 <가격>", NamedTextColor.RED); return; }
        double price;
        try {
            price = Double.parseDouble(a[1].replace(",", "").replace("$", ""));
        } catch (NumberFormatException ex) { say(p, "가격이 올바르지 않습니다.", NamedTextColor.RED); return; }
        if (Double.isNaN(price) || Double.isInfinite(price) || price <= 0) { say(p, "가격이 올바르지 않습니다.", NamedTextColor.RED); return; }
        long cents = Math.round(price * 100);
        var hand = p.getInventory().getItemInMainHand();
        var type = hand.getType();
        int amount = hand.getAmount();
        String err = auction.list(p, cents);
        if (err != null) { say(p, err, NamedTextColor.RED); return; }
        p.sendMessage(Component.text("[경매] ", NamedTextColor.GOLD)
                .append(Component.translatable(type.translationKey(), NamedTextColor.GREEN))
                .append(Component.text(" x" + amount + " 를 " + BankPlugin.money(cents) + "에 등록했습니다. ("
                        + auction.feePercent(p.getUniqueId()) + "% 수수료는 판매 시 수익에서 차감)", NamedTextColor.GREEN)));
    }

    private void admin(Player p, String[] a) {
        if (!p.hasPermission("simplebank.admin")) { say(p, "권한이 없습니다.", NamedTextColor.RED); return; }
        say(p, "등록 중: " + auction.count() + "개, 누적 거래액: " + BankPlugin.money(auction.volumeCents())
                + ", 누적 수수료: " + BankPlugin.money(auction.feesCents()), NamedTextColor.WHITE);
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            out.addAll(List.of("등록", "검색", "내목록", "보관함"));
            if (s.hasPermission("simplebank.admin")) out.add("관리");
        }
        String prefix = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(prefix));
        return out;
    }
}
