package com.example.simplebank;

import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 개인 설정(/설정), 사람별 점수판(머리 위 돈 / 사이드바), 야간 투시, 채팅·귓속말 차단. */
public class SettingsManager implements Listener {

    public record Def(String key, String label, boolean def, Material icon, String desc) { }

    public static final List<Def> DEFS = List.of(
            new Def("headmoney", "머리 위 돈 표시", true, Material.NAME_TAG, "다른 사람 머리 위의 $ 잔고 표시"),
            new Def("hidemoney", "내 돈 비공개", false, Material.ENDER_EYE, "켜면 다른 사람 머리 위에 내 잔고가 보이지 않음"),
            new Def("sbalance", "사이드바: 잔고", false, Material.GOLD_INGOT, "오른쪽 사이드바에 내 잔고 표시"),
            new Def("scoin", "사이드바: 코인 수익", false, Material.EMERALD, "오른쪽 사이드바에 보유 코인, 수익률, 수익 표시"),
            new Def("nightvision", "야간 투시", false, Material.GOLDEN_CARROT, "항상 밝게 보기"),
            new Def("chat", "전체 채팅 보기", true, Material.WRITABLE_BOOK, "끄면 다른 사람의 채팅이 보이지 않음"),
            new Def("whisper", "귓속말 받기", true, Material.PAPER, "끄면 다른 사람의 귓속말을 차단"),
            new Def("alerts", "코인 급등락 알림", true, Material.BELL, "코인이 크게 오르내릴 때 알림"),
            new Def("shopnotice", "상점 판매 알림", true, Material.CHEST, "내 상점에서 팔릴 때 알림"),
            new Def("landnotice", "영토 출입 알림", true, Material.GRASS_BLOCK, "영토 경계를 넘을 때 표시"),
            new Def("joinmsg", "접속/퇴장 메시지", true, Material.OAK_DOOR, "다른 사람의 접속/퇴장 메시지"),
            new Def("sound", "구매 효과음", true, Material.NOTE_BLOCK, "구매할 때 나는 소리"),
            new Def("auctionnotice", "경매 알림", true, Material.GOLD_NUGGET, "경매 판매/만료 알림")
    );

    private static final int[] SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
    private static final int MAX_LINES = 12;
    private static final Set<String> WHISPER_CMDS = Set.of(
            "msg", "tell", "w", "whisper", "m", "t",
            "minecraft:msg", "minecraft:tell", "minecraft:w", "귓", "귓속말");

    public static boolean defOf(String key) {
        for (Def d : DEFS) if (d.key().equals(key)) return d.def();
        return false;
    }

    private static class Holder implements InventoryHolder {
        Inventory inv;
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    private final BankPlugin plugin;
    private final Map<UUID, Scoreboard> boards = new HashMap<>();
    private final Set<UUID> chatOff = ConcurrentHashMap.newKeySet();
    private BukkitTask task;
    private BukkitTask discordTask;

    public SettingsManager(BankPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- 시작 / 종료 ----------
    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                refreshSidebar(p);
                applyNight(p);
            }
        }, 100L, 100L);

        int mins = plugin.getConfig().getInt("discord.remind-minutes", 30);
        String link = plugin.getConfig().getString("discord.link", "");
        if (mins > 0 && link != null && !link.isBlank()) {
            long ticks = 20L * 60 * mins;
            discordTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                for (Player p : Bukkit.getOnlinePlayers()) p.sendMessage(discordMsg(link));
            }, ticks, ticks);
        }
    }

    public void stop() {
        if (task != null) task.cancel();
        if (discordTask != null) discordTask.cancel();
    }

    private Component discordMsg(String link) {
        return Component.text("[디스코드] ", NamedTextColor.BLUE)
                .append(Component.text("서버 디스코드에 참여하세요! (클릭) ", NamedTextColor.WHITE))
                .append(Component.text(link, NamedTextColor.AQUA).decorate(TextDecoration.UNDERLINED))
                .clickEvent(ClickEvent.openUrl(link));
    }

    // ---------- 점수판 ----------
    public void setup(Player p) {
        Scoreboard sb = Bukkit.getScoreboardManager().getNewScoreboard();
        sb.registerNewObjective("bank", Criteria.DUMMY, Component.empty());
        sb.registerNewObjective("sb", Criteria.DUMMY, Component.text("mcbit.online", NamedTextColor.GOLD));
        boards.put(p.getUniqueId(), sb);
        p.setScoreboard(sb);
        applyHead(p);

        for (Player t : Bukkit.getOnlinePlayers()) setScoreOn(sb, p.getUniqueId(), t);
        for (Player v : Bukkit.getOnlinePlayers()) {
            Scoreboard other = boards.get(v.getUniqueId());
            if (other != null && v != p) setScoreOn(other, v.getUniqueId(), p);
        }
        refreshSidebar(p);
        applyNight(p);
        applyChat(p);
    }

    public void remove(Player p) {
        boards.remove(p.getUniqueId());
        chatOff.remove(p.getUniqueId());
        for (Scoreboard sb : boards.values()) sb.resetScores(p.getName());
    }

    private void setScoreOn(Scoreboard sb, UUID viewer, Player target) {
        Objective o = sb.getObjective("bank");
        if (o == null) return;
        if (!viewer.equals(target.getUniqueId()) && plugin.setting(target.getUniqueId(), "hidemoney")) {
            sb.resetScores(target.getName());
            return;
        }
        Account acc = plugin.accounts().get(target.getUniqueId());
        long dollars = acc == null ? 0 : acc.cents / 100;
        Component text = Component.text("$ ", NamedTextColor.GREEN)
                .append(Component.text(plugin.format(dollars), NamedTextColor.WHITE));
        Score score = o.getScore(target.getName());
        score.setScore(0);
        score.numberFormat(NumberFormat.fixed(text));
    }

    /** target 의 잔고가 바뀌었을 때 모든 사람의 점수판에 반영. */
    public void updateTarget(Player target) {
        for (Map.Entry<UUID, Scoreboard> e : boards.entrySet()) setScoreOn(e.getValue(), e.getKey(), target);
    }

    public void applyHead(Player p) {
        Scoreboard sb = boards.get(p.getUniqueId());
        if (sb == null) return;
        Objective o = sb.getObjective("bank");
        if (o == null) return;
        o.setDisplaySlot(plugin.setting(p.getUniqueId(), "headmoney") ? DisplaySlot.BELOW_NAME : null);
    }

    public void refreshSidebar(Player p) {
        Scoreboard sb = boards.get(p.getUniqueId());
        if (sb == null) return;
        Objective o = sb.getObjective("sb");
        if (o == null) return;
        boolean bal = plugin.setting(p.getUniqueId(), "sbalance");
        boolean coin = plugin.setting(p.getUniqueId(), "scoin");
        if (!bal && !coin) {
            o.setDisplaySlot(null);
            return;
        }
        List<Component> lines = buildLines(p, bal, coin);
        o.setDisplaySlot(DisplaySlot.SIDEBAR);
        for (int i = 0; i < MAX_LINES; i++) {
            String entry = " ".repeat(i + 1);
            if (i < lines.size()) {
                Score s = o.getScore(entry);
                s.setScore(lines.size() - i);
                s.customName(lines.get(i));
                s.numberFormat(NumberFormat.blank());
            } else {
                sb.resetScores(entry);
            }
        }
    }

    private record Row(String sym, long value, long pnl, double pct) { }

    private List<Component> buildLines(Player p, boolean bal, boolean coin) {
        Account a = plugin.account(p.getUniqueId());
        List<Component> lines = new ArrayList<>();
        if (bal) {
            lines.add(Component.text(BankPlugin.money(a.cents), NamedTextColor.GREEN));
        }
        if (coin) {
            if (bal) lines.add(Component.text(" ", NamedTextColor.GRAY));
            List<Row> rows = new ArrayList<>();
            long totalValue = 0, totalCost = 0;
            for (Map.Entry<String, Account.Position> e : a.holdings.entrySet()) {
                Account.Position pos = e.getValue();
                PriceService.Quote q = plugin.prices().last(e.getKey());
                long value = q != null ? Math.round(pos.qty * q.price() * 100.0) : pos.cost;
                long pnl = value - pos.cost;
                double pct = pos.cost > 0 ? pnl * 100.0 / pos.cost : 0;
                rows.add(new Row(e.getKey(), value, pnl, pct));
                totalValue += value;
                totalCost += pos.cost;
            }
            for (Account.LevPos lp : a.leverage) {
                long eq = plugin.leverage().equityNow(lp);
                long pnl = eq - lp.margin;
                double pct = lp.margin > 0 ? pnl * 100.0 / lp.margin : 0;
                rows.add(new Row(lp.coin + (lp.shortPos ? " 숏x" : " x") + lp.lev, eq, pnl, pct));
                totalValue += eq;
                totalCost += lp.margin;
            }
            rows.sort((x, y) -> Long.compare(y.value(), x.value()));
            if (rows.isEmpty()) {
                lines.add(Component.text("보유 코인 없음", NamedTextColor.GRAY));
            } else {
                int shown = 0;
                for (Row r : rows) {
                    if (shown++ >= 7) break;
                    lines.add(Component.text(r.sym() + " ", NamedTextColor.WHITE)
                            .append(Component.text(String.format(Locale.US, "%+.2f%%", r.pct()), plugin.signColor(r.pnl())))
                            .append(Component.text(" " + BankPlugin.signedMoney(r.pnl()), plugin.signColor(r.pnl()))));
                }
                long totalPnl = totalValue - totalCost;
                double totalPct = totalCost > 0 ? totalPnl * 100.0 / totalCost : 0;
                lines.add(Component.text("합계 ", NamedTextColor.GRAY)
                        .append(Component.text(String.format(Locale.US, "%+.2f%%", totalPct), plugin.signColor(totalPnl)))
                        .append(Component.text(" " + BankPlugin.signedMoney(totalPnl), plugin.signColor(totalPnl))));
            }
        }
        while (lines.size() > MAX_LINES) lines.remove(lines.size() - 1);
        return lines;
    }

    // ---------- 야간 투시 / 채팅 ----------
    public void applyNight(Player p) {
        boolean want = plugin.setting(p.getUniqueId(), "nightvision");
        PotionEffect cur = p.getPotionEffect(PotionEffectType.NIGHT_VISION);
        if (want) {
            if (cur == null || cur.getDuration() >= 0) {
                if (cur != null && cur.getDuration() > 20 * 30) return; // 진짜 물약이 길게 남아 있으면 그대로 둠
                p.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION,
                        PotionEffect.INFINITE_DURATION, 0, true, false, false));
            }
        } else if (cur != null && cur.getDuration() < 0) {
            p.removePotionEffect(PotionEffectType.NIGHT_VISION);
        }
    }

    public void applyChat(Player p) {
        if (plugin.setting(p.getUniqueId(), "chat")) chatOff.remove(p.getUniqueId());
        else chatOff.add(p.getUniqueId());
    }

    private void apply(Player p, String key) {
        switch (key) {
            case "headmoney" -> applyHead(p);
            case "hidemoney" -> updateTarget(p);
            case "sbalance", "scoin" -> refreshSidebar(p);
            case "nightvision" -> applyNight(p);
            case "chat" -> applyChat(p);
            default -> { }
        }
    }

    // ---------- 이벤트 ----------
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        setup(p);

        Component jm = e.joinMessage();
        e.joinMessage(null);
        broadcastLine(jm);

        String link = plugin.getConfig().getString("discord.link", "");
        if (link != null && !link.isBlank()) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (p.isOnline()) p.sendMessage(discordMsg(link));
            }, 100L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Component qm = e.quitMessage();
        e.quitMessage(null);
        remove(e.getPlayer());
        broadcastLine(qm);
    }

    private void broadcastLine(Component msg) {
        if (msg == null) return;
        Bukkit.getConsoleSender().sendMessage(msg);
        for (Player v : Bukkit.getOnlinePlayers()) {
            if (plugin.setting(v.getUniqueId(), "joinmsg")) v.sendMessage(msg);
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) applyNight(p);
        }, 2L);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onChat(AsyncChatEvent e) {
        Player sender = e.getPlayer();
        e.viewers().removeIf(a -> a instanceof Player v && !v.equals(sender) && chatOff.contains(v.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        String msg = e.getMessage();
        if (msg.length() < 2) return;
        String[] parts = msg.substring(1).split("\\s+");
        if (parts.length < 2) return;
        if (!WHISPER_CMDS.contains(parts[0].toLowerCase(Locale.ROOT))) return;
        Player target = Bukkit.getPlayerExact(parts[1]);
        if (target == null || target.equals(e.getPlayer())) return;
        if (e.getPlayer().hasPermission("simplebank.admin")) return;
        if (!plugin.setting(target.getUniqueId(), "whisper")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Component.text("상대방이 귓속말을 받지 않습니다.", NamedTextColor.RED));
        }
    }

    // ---------- 설정 GUI ----------
    public void open(Player p) {
        Holder h = new Holder();
        Inventory inv = Bukkit.createInventory(h, 45, Component.text("설정"));
        h.inv = inv;
        for (int i = 0; i < DEFS.size() && i < SLOTS.length; i++) inv.setItem(SLOTS[i], item(p, DEFS.get(i)));
        p.openInventory(inv);
    }

    private ItemStack item(Player p, Def d) {
        boolean on = plugin.setting(p.getUniqueId(), d.key());
        ItemStack it = new ItemStack(on ? Material.LIME_DYE : Material.GRAY_DYE);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text(d.label() + "  " + (on ? "[켬]" : "[끔]"),
                on ? NamedTextColor.GREEN : NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        m.lore(List.of(
                Component.text(d.desc(), NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                Component.empty(),
                Component.text("클릭: " + (on ? "끄기" : "켜기"), NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false)));
        it.setItemMeta(m);
        return it;
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != top) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;
        for (int i = 0; i < DEFS.size() && i < SLOTS.length; i++) {
            if (SLOTS[i] != e.getSlot()) continue;
            Def d = DEFS.get(i);
            boolean cur = plugin.setting(p.getUniqueId(), d.key());
            plugin.setSetting(p.getUniqueId(), d.key(), !cur);
            apply(p, d.key());
            top.setItem(SLOTS[i], item(p, d));
            return;
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
}
