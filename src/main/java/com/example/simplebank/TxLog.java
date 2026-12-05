package com.example.simplebank;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** 돈/땅/상점/경매 거래를 plugins/SimpleBank/logs/날짜.log 에 한 줄씩 기록한다. */
public class TxLog {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final File dir;

    public TxLog(File dataFolder) {
        this.dir = new File(dataFolder, "logs");
    }

    public synchronized void log(String line) {
        try {
            dir.mkdirs();
            File f = new File(dir, LocalDate.now() + ".log");
            String out = "[" + LocalTime.now().format(TIME) + "] " + line + System.lineSeparator();
            Files.writeString(f.toPath(), out, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 로그 실패가 게임 진행을 막으면 안 된다
        }
    }
}
