package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.util.StringUtil;

import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.*;

public class PremiumCommand implements CommandExecutor, TabCompleter {

    private final BankPlugin plugin;
    private final PremiumManager pm;

    public PremiumCommand(BankPlugin plugin, PremiumManager pm) {
        this.plugin = plugin;
        this.pm = pm;
    }

    private void say(CommandSender s, String t, NamedTextColor c) {
        s.sendMessage(Component.text("[프리미엄] ", NamedTextColor.LIGHT_PURPLE).append(Component.text(t, c)));
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        String sub = a.length == 0 ? "정보" : a[0];
        switch (sub) {
            case "정보", "info", "등급" -> info(s);
            case "혜택", "perks" -> perks(s);
            case "닉네임", "닉", "nick" -> nick(s, a);
            case "지급", "give" -> give(s, a);
            case "회수", "take" -> take(s, a);
            case "조회", "check" -> check(s, a);
            default -> {
                say(s, "/프리미엄 [정보|혜택|닉네임 <한글이름>|닉네임 해제]", NamedTextColor.YELLOW);
                if (s.hasPermission("simplebank.admin")) say(s, "관리자: /프리미엄 지급 <닉> <골드|플래티넘|블랙> <일수|영구> / 회수 <닉> / 조회 <닉>", NamedTextColor.YELLOW);
            }
        }
        return true;
    }

    private String when(UUID id) {
        if (pm.tier(id) == 0) return "-";
        if (pm.isPermanent(id)) return "영구";
        long left = pm.expiresAt(id) - System.currentTimeMillis();
        String date = new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(pm.expiresAt(id)));
        return date + " 까지 (" + (left / 86_400_000L) + "일 " + (left / 3_600_000L % 24) + "시간 남음)";
    }

    private void info(CommandSender s) {
        s.sendMessage(Component.text("===== 프리미엄 =====", NamedTextColor.GOLD));
        if (s instanceof Player p) {
            int t = pm.tier(p);
            s.sendMessage(Component.text("내 등급: ", NamedTextColor.GRAY).append(Component.text(PremiumManager.tierName(t), PremiumManager.tierColor(t)))
                    .append(Component.text("   기간: " + when(p.getUniqueId()), NamedTextColor.GRAY)));
            String n = pm.nick(p.getUniqueId());
            if (n != null) s.sendMessage(Component.text("한글 닉네임: " + n, NamedTextColor.GRAY));
        }
        perks(s);
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.KOREA);
        for (int t = 1; t <= 3; t++) {
            double m = plugin.getConfig().getDouble("premium.price-krw.monthly." + PremiumManager.KEYS[t], new double[]{0, 3000, 7000, 15000}[t]);
            double perm = plugin.getConfig().getDouble("premium.price-krw.permanent." + PremiumManager.KEYS[t], m * 12);
            s.sendMessage(Component.text(PremiumManager.tierName(t) + "  월 " + nf.format(m) + "원  /  영구 " + nf.format(perm) + "원", PremiumManager.tierColor(t)));
        }
        String link = plugin.getConfig().getString("discord.link", "");
        if (link != null && !link.isBlank()) s.sendMessage(Component.text("구매 문의: " + link, NamedTextColor.AQUA));
    }

    private void perks(CommandSender s) {
        s.sendMessage(Component.text("            일반 / 골드 / 플래티넘 / 블랙", NamedTextColor.DARK_GRAY));
        s.sendMessage(row("코인 수수료", t -> trim(pm.coinFeePercent(t)) + "%"));
        s.sendMessage(row("롱/숏 배율", t -> pm.leverageMax(t) <= 0 ? "✕" : pm.leverageMax(t) + "배"));
        s.sendMessage(row("롱/숏 포지션", t -> pm.leveragePositions(t) <= 0 ? "✕" : pm.leveragePositions(t) + "개"));
        s.sendMessage(row("상점 수", t -> pm.shopLimit(t) <= 0 ? "무제한" : String.valueOf(pm.shopLimit(t))));
        s.sendMessage(row("경매 수수료", t -> pm.auctionFeePercent(t) + "%"));
        s.sendMessage(row("경매 등록 수", t -> String.valueOf(pm.auctionSlots(t))));
        s.sendMessage(row("땅 시장 수수료", t -> pm.landMarketFeePercent(t) + "%"));
        s.sendMessage(row("영토 유지세 할인", t -> pm.taxDiscountPercent(t) + "%"));
        s.sendMessage(row("한글 닉네임", t -> t >= 1 ? "○" : "✕"));
    }

    private Component row(String label, java.util.function.IntFunction<String> f) {
        Component c = Component.text(label + "  ", NamedTextColor.WHITE);
        for (int t = 0; t <= 3; t++) {
            c = c.append(Component.text(f.apply(t) + (t < 3 ? " / " : ""), PremiumManager.tierColor(t) == NamedTextColor.DARK_GRAY ? NamedTextColor.GRAY : PremiumManager.tierColor(t)));
        }
        return c;
    }

    private static String trim(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.2f", v);
    }

    private void nick(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { say(s, "게임 안에서만 사용할 수 있습니다.", NamedTextColor.RED); return; }
        if (a.length < 2) { say(s, "사용법: /프리미엄 닉네임 <한글이름> | 해제", NamedTextColor.RED); return; }
        if (a[1].equals("해제")) {
            pm.clearNick(p);
            say(s, "한글 닉네임을 해제했습니다.", NamedTextColor.GREEN);
            return;
        }
        String err = pm.setNick(p, a[1]);
        if (err != null) say(s, err, NamedTextColor.RED);
        else say(s, "닉네임이 '" + a[1] + "' 로 설정되었습니다. 채팅과 탭 목록에 표시됩니다. (머리 위 이름표는 원래 ID일 수 있습니다)", NamedTextColor.GREEN);
    }

    private OfflinePlayer target(CommandSender s, String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        OfflinePlayer off = Bukkit.getOfflinePlayerIfCached(name);
        if (off == null) say(s, "접속 기록이 없는 닉네임입니다: " + name, NamedTextColor.RED);
        return off;
    }

    private void give(CommandSender s, String[] a) {
        if (!s.hasPermission("simplebank.admin")) { say(s, "권한이 없습니다.", NamedTextColor.RED); return; }
        if (a.length < 4) { say(s, "사용법: /프리미엄 지급 <닉> <골드|플래티넘|블랙> <일수|영구>", NamedTextColor.RED); return; }
        OfflinePlayer t = target(s, a[1]);
        if (t == null) return;
        int tier = PremiumManager.parseTier(a[2]);
        if (tier < 1) { say(s, "등급은 골드, 플래티넘, 블랙 중 하나입니다.", NamedTextColor.RED); return; }
        int days;
        if (a[3].equals("영구") || a[3].equalsIgnoreCase("permanent")) days = 0;
        else {
            try { days = Integer.parseInt(a[3]); } catch (NumberFormatException e) { days = -1; }
            if (days < 1 || days > 36500) { say(s, "일수는 1 이상의 숫자이거나 '영구'여야 합니다.", NamedTextColor.RED); return; }
        }
        pm.grant(t.getUniqueId(), tier, days);
        String dur = days == 0 ? "영구" : days + "일";
        plugin.log("PREMIUM_GRANT by=" + s.getName() + " target=" + t.getName() + " (" + t.getUniqueId() + ") tier=" + PremiumManager.tierName(tier) + " " + dur);
        say(s, t.getName() + " 님에게 " + PremiumManager.tierName(tier) + " " + dur + " 지급 완료. (" + when(t.getUniqueId()) + ")", NamedTextColor.GREEN);
        Player on = t.getPlayer();
        if (on != null) on.sendMessage(Component.text("프리미엄 " + PremiumManager.tierName(tier) + " (" + dur + ") 등급이 지급되었습니다! /프리미엄 으로 혜택을 확인하세요.", PremiumManager.tierColor(tier)));
    }

    private void take(CommandSender s, String[] a) {
        if (!s.hasPermission("simplebank.admin")) { say(s, "권한이 없습니다.", NamedTextColor.RED); return; }
        if (a.length < 2) { say(s, "사용법: /프리미엄 회수 <닉>", NamedTextColor.RED); return; }
        OfflinePlayer t = target(s, a[1]);
        if (t == null) return;
        pm.revoke(t.getUniqueId());
        plugin.log("PREMIUM_REVOKE by=" + s.getName() + " target=" + t.getName() + " (" + t.getUniqueId() + ")");
        say(s, t.getName() + " 님의 프리미엄을 회수했습니다.", NamedTextColor.GREEN);
    }

    private void check(CommandSender s, String[] a) {
        if (!s.hasPermission("simplebank.admin")) { say(s, "권한이 없습니다.", NamedTextColor.RED); return; }
        if (a.length < 2) { say(s, "사용법: /프리미엄 조회 <닉>", NamedTextColor.RED); return; }
        OfflinePlayer t = target(s, a[1]);
        if (t == null) return;
        int tier = pm.tier(t.getUniqueId());
        String n = pm.nick(t.getUniqueId());
        say(s, t.getName() + " : " + PremiumManager.tierName(tier) + " / " + when(t.getUniqueId()) + (n != null ? " / 닉네임 " + n : ""), NamedTextColor.YELLOW);
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        List<String> out = new ArrayList<>();
        boolean admin = s.hasPermission("simplebank.admin");
        if (a.length == 1) {
            List<String> l = new ArrayList<>(List.of("정보", "혜택", "닉네임"));
            if (admin) l.addAll(List.of("지급", "회수", "조회"));
            StringUtil.copyPartialMatches(a[0], l, out);
        } else if (a.length == 2 && admin && List.of("지급", "회수", "조회").contains(a[0])) {
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
            StringUtil.copyPartialMatches(a[1], names, out);
        } else if (a.length == 2 && a[0].equals("닉네임")) {
            StringUtil.copyPartialMatches(a[1], List.of("해제"), out);
        } else if (a.length == 3 && admin && a[0].equals("지급")) {
            StringUtil.copyPartialMatches(a[2], List.of("골드", "플래티넘", "블랙"), out);
        } else if (a.length == 4 && admin && a[0].equals("지급")) {
            StringUtil.copyPartialMatches(a[3], List.of("30", "90", "365", "영구"), out);
        }
        return out;
    }
}
