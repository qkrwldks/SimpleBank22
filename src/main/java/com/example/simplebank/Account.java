package com.example.simplebank;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class Account {
    public long cents;          // 현금 (센트 단위)
    public long deposited;      // 누적 입금 (센트)
    public long withdrawn;      // 누적 출금 (센트)
    public long wdDay;          // 출금 한도 계산용 날짜
    public long wdToday;        // 오늘 출금액 (센트)
    public boolean alerts = true;
    public final Map<String, Boolean> settings = new java.util.HashMap<>(); // 개인 설정 (alerts 는 위 필드 사용)

    public boolean on(String key, boolean def) {
        if (key.equals("alerts")) return alerts;
        Boolean b = settings.get(key);
        return b == null ? def : b;
    }

    public void set(String key, boolean v) {
        if (key.equals("alerts")) alerts = v;
        else settings.put(key, v);
    }
    public final Map<String, Position> holdings = new LinkedHashMap<>();
    public final List<Trade> history = new ArrayList<>(); // 오래된 것 → 최신 순
    public final List<LevPos> leverage = new ArrayList<>(); // 레버리지 롱 포지션

    public static class LevPos {
        public String coin;
        public int lev;
        public double entry;     // 진입가
        public double qty;       // 포지션 수량 (증거금 × 배율 ÷ 진입가)
        public long margin;      // 증거금 (센트)
        public long openedAt;
        public boolean shortPos; // true = 숏

        public String serialize() {
            return coin + "," + lev + "," + entry + "," + qty + "," + margin + "," + openedAt + "," + (shortPos ? "S" : "L");
        }

        public static LevPos parse(String s) {
            String[] p = s.split(",");
            LevPos l = new LevPos();
            l.coin = p[0];
            l.lev = Integer.parseInt(p[1]);
            l.entry = Double.parseDouble(p[2]);
            l.qty = Double.parseDouble(p[3]);
            l.margin = Long.parseLong(p[4]);
            l.openedAt = Long.parseLong(p[5]);
            l.shortPos = p.length > 6 && p[6].equals("S");
            return l;
        }
    }

    public static class Position {
        public double qty;   // 보유 수량
        public long cost;    // 매수 원가 합계 (센트, 수수료 제외)
    }

    public record Trade(long time, String type, String symbol, double qty, double price,
                        long usdCents, long feeCents) {
        public String serialize() {
            return time + "," + type + "," + symbol + "," + qty + "," + price + "," + usdCents + "," + feeCents;
        }

        public static Trade parse(String s) {
            String[] p = s.split(",");
            return new Trade(Long.parseLong(p[0]), p[1], p[2], Double.parseDouble(p[3]),
                    Double.parseDouble(p[4]), Long.parseLong(p[5]), Long.parseLong(p[6]));
        }
    }

    public void addTrade(Trade t) {
        history.add(t);
        while (history.size() > 50) history.remove(0);
    }
}
