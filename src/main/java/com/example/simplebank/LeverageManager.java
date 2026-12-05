package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** 레버리지(롱/숏) 포지션: 증거금 × 배율만큼 코인을 사고, 청산가 이하로 떨어지면 자동 청산된다. */
public class LeverageManager {

    private static final String STALE = "시세를 불러오지 못했거나 지연되어 지금은 거래할 수 없습니다. 잠시 후 다시 시도해 주세요.";

    private final BankPlugin plugin;
    private BukkitTask task;

    public LeverageManager(BankPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- 설정 ----------
    public boolean enabled() { return plugin.getConfig().getBoolean("leverage.enabled", true); }
    public int maxLeverage(Player p) { return plugin.premium().leverageMax(plugin.premium().tier(p)); }
    public int maxPositions(Player p) { return plugin.premium().leveragePositions(plugin.premium().tier(p)); }

    /** 수수료율: 증거금(내가 거는 돈) 기준. 현물 거래와 같은 등급별 비율. */
    public double feeRate(Player p) {
        return plugin.feeRate(p);
    }

    /** 유지 증거금률 (포지션 크기 대비). 이 아래로 평가금이 떨어지면 청산. */
    public double mmr() {
        double v = plugin.getConfig().getDouble("leverage.maintenance-percent", 0.5) / 100.0;
        return Math.min(0.5, Math.max(0.0, v));
    }

    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::checkLiquidations, 100L, 100L);
    }

    public void stop() {
        if (task != null) task.cancel();
    }

    // ---------- 계산 ----------
    public double liqPrice(Account.LevPos p) {
        if (p.shortPos) return p.entry * (1.0 + 1.0 / p.lev - mmr());
        return p.entry * (1.0 - 1.0 / p.lev + mmr());
    }

    public boolean liquidated(Account.LevPos p, double price) {
        return p.shortPos ? price >= liqPrice(p) : price <= liqPrice(p);
    }

    public static String side(Account.LevPos p) { return p.shortPos ? "숏" : "롱"; }

    /** 평가금(센트). 음수가 될 수 있음. */
    public long equity(Account.LevPos p, double price) {
        double dir = p.shortPos ? -1.0 : 1.0;
        return Math.round(p.margin + dir * p.qty * (price - p.entry) * 100.0);
    }

    /** 표시용: 마지막 시세 기준 평가금 (0 이상). 시세가 없으면 증거금. */
    public long equityNow(Account.LevPos p) {
        PriceService.Quote q = plugin.prices() == null ? null : plugin.prices().last(p.coin);
        return q == null ? p.margin : Math.max(0, equity(p, q.price()));
    }

    public long equityTotal(Account a) {
        long sum = 0;
        for (Account.LevPos p : a.leverage) sum += equityNow(p);
        return sum;
    }

    public boolean hasCoin(Account a, String coin) {
        for (Account.LevPos p : a.leverage) if (p.coin.equals(coin)) return true;
        return false;
    }

    private static String pct(double v) {
        return String.format(Locale.US, "%+.2f%%", v);
    }

    private void err(Player p, String t) { p.sendMessage(Component.text(t, NamedTextColor.RED)); }

    // ---------- 명령 ----------
    public void command(Player p, String[] args) {
        if (!enabled()) { err(p, "레버리지 거래는 현재 사용할 수 없습니다."); return; }
        String act = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        switch (act) {
            case "구매", "buy", "long", "롱" -> open(p, args, false);
            case "숏", "short" -> open(p, args, true);
            case "목록", "list" -> show(p, plugin.account(p.getUniqueId()));
            case "판매", "종료", "청산", "close", "sell" -> close(p, args);
            default -> help(p);
        }
    }

    private void help(Player p) {
        p.sendMessage(Component.text("===== 레버리지 (롱/숏) =====", NamedTextColor.GOLD));
        String[] lines = {
                "/코인 레버리지 구매 <코인> <배율> <금액|전부>  - 롱: 오르면 이득 (금액은 내가 거는 증거금)",
                "/코인 레버리지 숏 <코인> <배율> <금액|전부>  - 숏: 내리면 이득 (예: /코인 레버리지 숏 btc 10 100)",
                "/코인 레버리지 목록  - 내 포지션, 평가, 청산가",
                "/코인 레버리지 판매 <번호|전부>  - 포지션 종료 (정산)",
                "같은 코인에 롱과 숏을 동시에 가질 수 없습니다.",
                "청산가에 닿으면 자동 청산되고 증거금을 모두 잃습니다. (롱은 아래, 숏은 위)"
        };
        for (String l : lines) p.sendMessage(Component.text(l, NamedTextColor.YELLOW));
        int mx = maxLeverage(p);
        if (mx <= 0) p.sendMessage(Component.text("롱/숏은 프리미엄 골드 등급부터 이용할 수 있습니다. (/프리미엄)", NamedTextColor.RED));
        else p.sendMessage(Component.text("내 등급 한도: 배율 2~" + mx + "배, 포지션 " + maxPositions(p) + "개", NamedTextColor.GRAY));
        p.sendMessage(Component.text("수수료: 증거금의 " + String.format(Locale.US, "%.2f", feeRate(p) * 100) + "% (진입, 종료 각각)", NamedTextColor.GRAY));
    }

    private void open(Player p, String[] args, boolean isShort) {
        if (args.length < 5) {
            err(p, "사용법: /코인 레버리지 " + (isShort ? "숏" : "구매") + " <코인> <배율> <금액|전부>   예) /코인 레버리지 " + (isShort ? "숏" : "구매") + " btc 10 100");
            return;
        }
        int maxLev = maxLeverage(p);
        if (maxLev <= 0) {
            err(p, "롱/숏은 프리미엄 골드 등급부터 이용할 수 있습니다. (/프리미엄)");
            return;
        }
        String coin = args[2].toUpperCase(Locale.ROOT);
        if (!plugin.listed().contains(coin)) {
            err(p, "상장되지 않은 코인입니다. (/코인 상장목록)");
            return;
        }
        int lev;
        try {
            lev = Integer.parseInt(args[3].replace("x", "").replace("X", "").replace("배", ""));
        } catch (NumberFormatException e) {
            err(p, "배율은 숫자로 입력해 주세요. 예) 10");
            return;
        }
        if (lev < 2 || lev > maxLev) {
            err(p, "내 등급에서 배율은 2 ~ " + maxLev + " 사이여야 합니다. (/프리미엄)");
            return;
        }
        Account a = plugin.account(p.getUniqueId());
        if (a.leverage.size() >= maxPositions(p)) {
            err(p, "레버리지 포지션은 최대 " + maxPositions(p) + "개까지 가질 수 있습니다. (/프리미엄)");
            return;
        }
        for (Account.LevPos o : a.leverage) {
            if (o.coin.equals(coin) && o.shortPos != isShort) {
                err(p, coin + " 에 이미 " + side(o) + " 포지션이 있어 " + (isShort ? "숏" : "롱") + "을 동시에 열 수 없습니다. 먼저 종료해 주세요.");
                return;
            }
        }
        PriceService.Quote q = plugin.prices().fresh(coin);
        if (q == null) { err(p, STALE); return; }

        double feeRate = feeRate(p);
        long margin;
        if (args[4].equals("전부") || args[4].equalsIgnoreCase("all")) {
            margin = (long) Math.floor(a.cents / (1.0 + feeRate));
        } else {
            try {
                BigDecimal v = new BigDecimal(args[4].replace(",", "").replace("$", ""));
                if (v.signum() <= 0 || v.compareTo(new BigDecimal("1000000000000")) > 0) throw new NumberFormatException();
                margin = v.setScale(2, RoundingMode.DOWN).movePointRight(2).longValueExact();
            } catch (ArithmeticException | NumberFormatException e) {
                err(p, "금액을 올바르게 입력해 주세요. (달러) 예) 100, 12.5, 전부");
                return;
            }
        }
        if (margin < plugin.minOrderCents()) {
            err(p, "최소 주문 금액은 " + BankPlugin.money(plugin.minOrderCents()) + "입니다.");
            return;
        }
        long notional = margin * lev;
        long fee = Math.round(margin * feeRate);
        if (a.cents < margin + fee) {
            err(p, "잔고가 부족합니다. (필요: 증거금 " + BankPlugin.money(margin) + " + 수수료 " + BankPlugin.money(fee)
                    + " = " + BankPlugin.money(margin + fee) + ", 현금 " + BankPlugin.money(a.cents) + ")");
            return;
        }

        Account.LevPos pos = new Account.LevPos();
        pos.coin = coin;
        pos.lev = lev;
        pos.entry = q.price();
        pos.qty = (notional / 100.0) / q.price();
        pos.margin = margin;
        pos.shortPos = isShort;
        pos.openedAt = System.currentTimeMillis();

        a.cents -= margin + fee;
        plugin.addFees(fee);
        a.leverage.add(pos);
        a.addTrade(new Account.Trade(pos.openedAt, "LEV_OPEN", coin, pos.qty, q.price(), margin, fee));
        plugin.log("LEV_OPEN " + p.getName() + " (" + p.getUniqueId() + ") " + coin + " " + side(pos) + " x" + lev + " margin=" + BankPlugin.money(margin)
                + " notional=" + BankPlugin.money(notional) + " entry=" + q.price() + " fee=" + BankPlugin.money(fee));
        plugin.save();
        plugin.updateDisplay(p);

        double liq = liqPrice(pos);
        p.sendMessage(Component.text("레버리지 진입! " + coin + " " + side(pos) + " x" + lev + " @ $" + BankPlugin.priceFmt(q.price()), NamedTextColor.GREEN));
        p.sendMessage(Component.text("증거금 " + BankPlugin.money(margin) + "  |  포지션 크기 " + BankPlugin.money(notional)
                + "  |  수수료 " + BankPlugin.money(fee), NamedTextColor.GRAY));
        p.sendMessage(Component.text("청산가 $" + BankPlugin.priceFmt(liq) + " (현재가 대비 " + pct((liq / q.price() - 1) * 100)
                + ") — 이 가격 " + (isShort ? "이상" : "이하") + "이 되면 증거금을 모두 잃습니다.", NamedTextColor.RED));
    }

    private void close(Player p, String[] args) {
        Account a = plugin.account(p.getUniqueId());
        if (args.length < 3) {
            err(p, "사용법: /코인 레버리지 판매 <번호|전부>   (번호는 /코인 레버리지 목록 기준)");
            return;
        }
        List<Account.LevPos> targets = new ArrayList<>();
        if (args[2].equals("전부") || args[2].equalsIgnoreCase("all")) {
            targets.addAll(a.leverage);
        } else {
            try {
                int idx = Integer.parseInt(args[2]);
                if (idx < 1 || idx > a.leverage.size()) throw new NumberFormatException();
                targets.add(a.leverage.get(idx - 1));
            } catch (NumberFormatException e) {
                err(p, "번호가 올바르지 않습니다. (/코인 레버리지 목록)");
                return;
            }
        }
        if (targets.isEmpty()) { err(p, "레버리지 포지션이 없습니다."); return; }

        int closed = 0;
        for (Account.LevPos pos : targets) {
            PriceService.Quote q = plugin.prices().fresh(pos.coin);
            if (q == null) { err(p, pos.coin + ": " + STALE); continue; }

            long gross = Math.max(0, equity(pos, q.price()));
            long fee = Math.min(gross, Math.round(pos.margin * feeRate(p)));
            long payout = gross - fee;
            a.leverage.remove(pos);
            a.cents += payout;
            plugin.addFees(fee);
            a.addTrade(new Account.Trade(System.currentTimeMillis(), "LEV_CLOSE", pos.coin, pos.qty, q.price(), payout, fee));
            long pnl = payout - pos.margin;
            plugin.log("LEV_CLOSE " + p.getName() + " (" + p.getUniqueId() + ") " + pos.coin + " " + side(pos) + " x" + pos.lev
                    + " payout=" + BankPlugin.money(payout) + " pnl=" + BankPlugin.signedMoney(pnl) + " fee=" + BankPlugin.money(fee));
            closed++;
            p.sendMessage(Component.text("종료! " + pos.coin + " " + side(pos) + " x" + pos.lev + " @ $" + BankPlugin.priceFmt(q.price())
                    + "  정산 " + BankPlugin.money(payout) + " (수수료 " + BankPlugin.money(fee) + ")  손익 ", NamedTextColor.GREEN)
                    .append(Component.text(BankPlugin.signedMoney(pnl), plugin.signColor(pnl))));
        }
        if (closed > 0) {
            plugin.save();
            plugin.updateDisplay(p);
        }
    }

    /** 내 포지션 목록 (청산가 포함). */
    public void show(Player p, Account a) {
        p.sendMessage(Component.text("===== 내 레버리지 포지션 =====", NamedTextColor.GOLD));
        if (a.leverage.isEmpty()) {
            p.sendMessage(Component.text("레버리지 포지션이 없습니다. /코인 레버리지 구매 <코인> <배율> <금액>", NamedTextColor.GRAY));
            return;
        }
        int i = 1;
        for (Account.LevPos pos : a.leverage) {
            PriceService.Quote q = plugin.prices().last(pos.coin);
            double liq = liqPrice(pos);
            long eq = q == null ? pos.margin : Math.max(0, equity(pos, q.price()));
            long pnl = eq - pos.margin;
            double rate = pos.margin > 0 ? pnl * 100.0 / pos.margin : 0;

            p.sendMessage(Component.text("[" + i + "] " + pos.coin + " " + side(pos) + " x" + pos.lev, NamedTextColor.WHITE)
                    .append(Component.text("   진입 $" + BankPlugin.priceFmt(pos.entry), NamedTextColor.GRAY))
                    .append(Component.text("   현재 " + (q != null ? "$" + BankPlugin.priceFmt(q.price()) : "-"), NamedTextColor.GRAY)));
            p.sendMessage(Component.text("    증거금 " + BankPlugin.money(pos.margin) + "   평가 " + BankPlugin.money(eq) + "   손익 ", NamedTextColor.GRAY)
                    .append(Component.text(BankPlugin.signedMoney(pnl) + " (" + pct(rate) + ")", plugin.signColor(pnl))));
            String dist = q == null ? "" : " (현재가 대비 " + pct((liq / q.price() - 1) * 100) + ")";
            p.sendMessage(Component.text("    청산가 $" + BankPlugin.priceFmt(liq) + dist, NamedTextColor.RED));
            i++;
        }
        p.sendMessage(Component.text("종료: /코인 레버리지 판매 <번호|전부>", NamedTextColor.DARK_GRAY));
    }

    // ---------- 자동 청산 ----------
    public void checkLiquidations() {
        if (plugin.prices() == null) return;
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (Map.Entry<UUID, Account> e : plugin.accounts().entrySet()) {
            Account a = e.getValue();
            if (a.leverage.isEmpty()) continue;
            Iterator<Account.LevPos> it = a.leverage.iterator();
            while (it.hasNext()) {
                Account.LevPos pos = it.next();
                PriceService.Quote q = plugin.prices().fresh(pos.coin);
                if (q == null) continue;
                if (!liquidated(pos, q.price())) continue;

                it.remove();
                changed = true;
                a.addTrade(new Account.Trade(now, "LEV_LIQ", pos.coin, pos.qty, q.price(), pos.margin, 0));
                plugin.log("LEV_LIQUIDATED " + LandManager.nameOf(e.getKey()) + " (" + e.getKey() + ") " + pos.coin + " " + side(pos) + " x" + pos.lev
                        + " lost=" + BankPlugin.money(pos.margin) + " price=" + q.price() + " liq=" + liqPrice(pos));
                Player pl = Bukkit.getPlayer(e.getKey());
                if (pl != null) {
                    pl.sendMessage(Component.text("⚠ 청산됨! " + pos.coin + " " + side(pos) + " x" + pos.lev + " 가 $" + BankPlugin.priceFmt(q.price())
                            + " 에서 청산되어 증거금 " + BankPlugin.money(pos.margin) + " 를 잃었습니다.", NamedTextColor.RED));
                    plugin.updateDisplay(pl);
                }
            }
        }
        if (changed) plugin.save();
    }
}
