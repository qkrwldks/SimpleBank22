package com.example.simplebank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Pattern;

/** 프리미엄 등급 (골드/플래티넘/블랙): 기간제 또는 영구. 등급은 UUID 기준으로 저장한다. */
public class PremiumManager implements Listener {

    public static final String[] KEYS = {"free", "gold", "platinum", "black"};
    public static final String[] NAMES = {"일반", "골드", "플래티넘", "블랙"};
    public static final TextColor[] COLORS = {NamedTextColor.GRAY, NamedTextColor.GOLD, NamedTextColor.AQUA, NamedTextColor.LIGHT_PURPLE};
    private static final long PERMANENT = -1L;
    private static final Pattern NICK = Pattern.compile("^[가-힣]{2,8}$");

    private final BankPlugin plugin;
    private final File file;
    private final Map<UUID, long[]> tiers = new HashMap<>(); // {tier, expiresAt|-1}
    private final Map<UUID, String> nicks = new HashMap<>();
    private final Map<UUID, Long> nickAt = new HashMap<>();
    private BukkitTask task;

    public PremiumManager(BankPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "premium.yml");
    }

    // ---------- 기본 조회 ----------
    public int tier(UUID id) {
        long[] e = tiers.get(id);
        if (e == null) return 0;
        if (e[1] != PERMANENT && System.currentTimeMillis() >= e[1]) return 0;
        return (int) e[0];
    }

    public int tier(Player p) { return tier(p.getUniqueId()); }

    public boolean isPermanent(UUID id) {
        long[] e = tiers.get(id);
        return e != null && e[1] == PERMANENT && tier(id) > 0;
    }

    public long expiresAt(UUID id) {
        long[] e = tiers.get(id);
        return e == null ? 0 : e[1];
    }

    public static String tierName(int t) { return NAMES[Math.max(0, Math.min(3, t))]; }
    public static TextColor tierColor(int t) { return COLORS[Math.max(0, Math.min(3, t))]; }

    /** "골드", "gold", "1" 등을 등급 번호로. 없으면 -1. */
    public static int parseTier(String s) {
        String x = s.toLowerCase(Locale.ROOT);
        return switch (x) {
            case "일반", "free", "0" -> 0;
            case "골드", "gold", "1" -> 1;
            case "플래티넘", "플레티넘", "platinum", "2" -> 2;
            case "블랙", "black", "3" -> 3;
            default -> -1;
        };
    }

    // ---------- 등급별 설정값 ----------
    public double val(String path, int tier, double def) {
        return plugin.getConfig().getDouble("premium." + path + "." + KEYS[Math.max(0, Math.min(3, tier))], def);
    }

    public double coinFeePercent(int tier) { return Math.max(0, val("coin-fee-percent", tier, new double[]{5, 3, 1, 0}[tier])); }
    public int leverageMax(int tier) { return (int) val("leverage-max", tier, new double[]{0, 10, 20, 30}[tier]); }
    public int leveragePositions(int tier) { return (int) val("leverage-positions", tier, new double[]{0, 3, 5, 10}[tier]); }
    /** 0 이하면 제한 없음. */
    public int shopLimit(int tier) { return (int) val("shop-limit", tier, new double[]{20, 40, 100, 300}[tier]); }
    public int auctionFeePercent(int tier) { return (int) val("auction-fee-percent", tier, new double[]{20, 15, 10, 5}[tier]); }
    public int auctionSlots(int tier) { return Math.max(1, (int) val("auction-slots", tier, new double[]{10, 15, 25, 50}[tier])); }
    public int landMarketFeePercent(int tier) { return (int) val("land-market-fee-percent", tier, new double[]{20, 10, 5, 0}[tier]); }
    public int taxDiscountPercent(int tier) { return (int) val("tax-discount-percent", tier, new double[]{0, 10, 25, 50}[tier]); }

    // ---------- 지급 / 회수 ----------
    /** days <= 0 이면 영구. 같은 등급이 남아 있으면 기간을 이어서 늘린다. */
    public void grant(UUID id, int tier, int days) {
        long now = System.currentTimeMillis();
        long[] cur = tiers.get(id);
        long exp;
        if (days <= 0) {
            exp = PERMANENT;
        } else {
            long base = now;
            if (cur != null && cur[0] == tier && tier(id) == tier) {
                if (cur[1] == PERMANENT) { save(); return; } // 이미 영구
                base = Math.max(now, cur[1]);
            }
            exp = base + days * 86_400_000L;
        }
        tiers.put(id, new long[]{tier, exp});
        save();
        Player p = Bukkit.getPlayer(id);
        if (p != null) apply(p);
    }

    public void revoke(UUID id) {
        tiers.remove(id);
        save();
        Player p = Bukkit.getPlayer(id);
        if (p != null) apply(p);
    }

    // ---------- 한글 닉네임 ----------
    public String nick(UUID id) { return nicks.get(id); }

    public long nickCooldownMs() {
        return Math.max(0, plugin.getConfig().getLong("premium.nick-cooldown-days", 7)) * 86_400_000L;
    }

    /** 오류 메시지, 성공이면 null. */
    public String setNick(Player p, String name) {
        UUID id = p.getUniqueId();
        if (tier(id) < 1) return "한글 닉네임은 골드 등급부터 사용할 수 있습니다.";
        name = name.trim();
        if (!NICK.matcher(name).matches()) return "닉네임은 한글 2~8자만 가능합니다. (공백, 숫자, 영문 불가)";
        List<String> blocked = new ArrayList<>(plugin.getConfig().getStringList("land.blocked-words"));
        blocked.addAll(List.of("운영자", "관리자", "어드민", "오피", "서버"));
        for (String w : blocked) {
            if (!w.isBlank() && name.contains(w.trim())) return "사용할 수 없는 단어가 들어 있습니다.";
        }
        for (Map.Entry<UUID, String> e : nicks.entrySet()) {
            if (!e.getKey().equals(id) && e.getValue().equals(name)) return "이미 다른 사람이 쓰고 있는 닉네임입니다.";
        }
        Long last = nickAt.get(id);
        if (last != null && nicks.containsKey(id)) {
            long left = last + nickCooldownMs() - System.currentTimeMillis();
            if (left > 0) return "닉네임은 " + (left / 86_400_000L + 1) + "일 뒤에 다시 바꿀 수 있습니다.";
        }
        nicks.put(id, name);
        nickAt.put(id, System.currentTimeMillis());
        save();
        plugin.log("NICK_SET " + p.getName() + " (" + id + ") -> " + name);
        apply(p);
        return null;
    }

    public void clearNick(Player p) {
        nicks.remove(p.getUniqueId());
        save();
        apply(p);
    }

    /** 등급/닉네임 상태를 채팅·탭 목록 이름에 반영. */
    public void apply(Player p) {
        String n = nicks.get(p.getUniqueId());
        if (n != null && tier(p) >= 1) {
            p.displayName(Component.text(n));
            p.playerListName(Component.text(n));
        } else {
            p.displayName(null);
            p.playerListName(null);
        }
    }

    // ---------- 이벤트 / 만료 ----------
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        checkExpired(p.getUniqueId());
        apply(p);
    }

    private void checkExpired(UUID id) {
        long[] e = tiers.get(id);
        if (e == null || e[1] == PERMANENT || System.currentTimeMillis() < e[1]) return;
        tiers.remove(id);
        save();
        plugin.log("PREMIUM_EXPIRED " + LandManager.nameOf(id) + " (" + id + ") tier=" + tierName((int) e[0]));
        Player p = Bukkit.getPlayer(id);
        if (p != null) {
            apply(p);
            p.sendMessage(Component.text("프리미엄 " + tierName((int) e[0]) + " 등급이 만료되었습니다. 기존 상점과 포지션은 유지되지만 새로 만드는 것은 제한됩니다.", NamedTextColor.RED));
        }
    }

    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (UUID id : new ArrayList<>(tiers.keySet())) checkExpired(id);
        }, 20L * 30, 20L * 60);
    }

    public void stop() {
        if (task != null) task.cancel();
        save();
    }

    // ---------- 저장 ----------
    public void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection s = y.getConfigurationSection("p");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            try {
                UUID id = UUID.fromString(k);
                int t = s.getInt(k + ".tier", 0);
                long exp = s.getLong(k + ".expires", 0);
                if (t > 0) tiers.put(id, new long[]{t, exp});
                String n = s.getString(k + ".nick");
                if (n != null && !n.isBlank()) nicks.put(id, n);
                long at = s.getLong(k + ".nickAt", 0);
                if (at > 0) nickAt.put(id, at);
            } catch (IllegalArgumentException ignored) { }
        }
    }

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        Set<UUID> ids = new HashSet<>(tiers.keySet());
        ids.addAll(nicks.keySet());
        for (UUID id : ids) {
            String b = "p." + id;
            long[] e = tiers.get(id);
            if (e != null) { y.set(b + ".tier", (int) e[0]); y.set(b + ".expires", e[1]); }
            if (nicks.containsKey(id)) y.set(b + ".nick", nicks.get(id));
            if (nickAt.containsKey(id)) y.set(b + ".nickAt", nickAt.get(id));
        }
        try {
            plugin.getDataFolder().mkdirs();
            File tmp = new File(plugin.getDataFolder(), "premium.yml.tmp");
            y.save(tmp);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            plugin.getLogger().severe("premium.yml 저장 실패: " + ex.getMessage());
        }
    }
}
