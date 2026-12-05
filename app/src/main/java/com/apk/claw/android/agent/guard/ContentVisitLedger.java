package com.apk.claw.android.agent.guard;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/** Local, deterministic memory. Completed content is never converted into an unfinished task. */
public final class ContentVisitLedger {
    private static final long DAY = 24 * 60 * 60 * 1000L;
    private final File file;
    private final Properties entries = new Properties();
    private final File interactionFile;
    private final Properties interactions = new Properties();
    private final List<String> sessionAuthors = new ArrayList<>();
    private final String taskSession;
    private final File sessionFile;
    private final Properties sessionRecords = new Properties();

    public ContentVisitLedger(File directory) throws IOException {
        this(directory, java.util.UUID.randomUUID().toString());
    }
    public ContentVisitLedger(File directory, String taskSession) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create visit ledger");
        file = new File(directory, "content-visits.properties");
        interactionFile = new File(directory, "interaction-attempts.properties");
        this.taskSession = taskSession;
        sessionFile = new File(directory, "task-content-sessions.properties");
        if (sessionFile.exists()) try (FileInputStream in = new FileInputStream(sessionFile)) { sessionRecords.load(in); }
        if (file.exists()) try (FileInputStream in = new FileInputStream(file)) { entries.load(in); }
        if (interactionFile.exists()) try (FileInputStream in = new FileInputStream(interactionFile)) { interactions.load(in); }
    }

    public synchronized boolean reserveInteraction(String contentKey, String action, long now) throws IOException {
        String key = hash(contentKey + "\n" + action);
        String previous = interactions.getProperty(key);
        if (previous != null && now - Long.parseLong(previous) < DAY) return false;
        interactions.setProperty(key, String.valueOf(now));
        File temporary = new File(interactionFile.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            interactions.store(out, "Unknown outcomes must not be repeated"); out.getFD().sync();
        }
        Files.move(temporary.toPath(), interactionFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    public synchronized String enter(ContentIdentity identity, long now) throws IOException {
        String key = hash(identity.key());
        if (key.equals(sessionRecords.getProperty(hash(taskSession + "/active")))) return null;
        String previous = entries.getProperty(key);
        if (previous != null) {
            String[] fields = previous.split("\\|", -1);
            if (fields.length != 3) throw new IOException("Visit ledger is corrupt");
            long seen;
            try { seen = Long.parseLong(fields[2]); } catch (NumberFormatException e) { throw new IOException("Invalid visit timestamp", e); }
            if (now - seen < DAY) return "这篇笔记在24小时内已经看过；退出并选择其他内容，禁止重复互动。";
        }
        String authorKey = hash(taskSession + "/author/" + identity.author);
        int sameAuthor = Integer.parseInt(sessionRecords.getProperty(authorKey, "0"));
        if (sameAuthor >= 2) return "本次会话已看过这位作者的两篇内容；换其他作者。";
        entries.setProperty(key, encode(identity.author) + "|" + encode(identity.title) + "|" + now);
        File temporary = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            entries.store(out, "Observed content only; never pending goals");
            out.getFD().sync();
        }
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        sessionAuthors.add(identity.author);
        sessionRecords.setProperty(authorKey, String.valueOf(sameAuthor + 1));
        sessionRecords.setProperty(hash(taskSession + "/active"), key);
        sessionRecords.setProperty(hash(taskSession + "/since"), String.valueOf(now));
        saveSession();
        return null;
    }

    public synchronized void leaveContent() throws IOException {
        if (sessionRecords.remove(hash(taskSession + "/active")) != null) {
            sessionRecords.remove(hash(taskSession + "/since")); saveSession();
        }
    }
    public synchronized long contentSince(String identityKey, long now) {
        if (!hash(identityKey).equals(sessionRecords.getProperty(hash(taskSession + "/active")))) return now;
        return Long.parseLong(sessionRecords.getProperty(hash(taskSession + "/since"), String.valueOf(now)));
    }
    private void saveSession() throws IOException {
        File temporary = new File(sessionFile.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            sessionRecords.store(out, "Logical task author counts and current post"); out.getFD().sync();
        }
        Files.move(temporary.toPath(), sessionFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    public synchronized String context() {
        List<String[]> records = new ArrayList<>();
        for (Object value : entries.values()) {
            String[] fields = value.toString().split("\\|", -1);
            if (fields.length == 3) records.add(fields);
        }
        records.sort(Comparator.comparingLong((String[] fields) -> Long.parseLong(fields[2])).reversed());
        StringBuilder result = new StringBuilder("\n## 浏览记录（仅供去重，不是待办任务）\n");
        for (int i = 0; i < Math.min(20, records.size()); i++) {
            String[] fields = records.get(i);
            result.append("- 已看：").append(decode(fields[0])).append(" / ").append(decode(fields[1])).append('\n');
        }
        return result.toString();
    }

    private static String encode(String value) { return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }
    private static String decode(String value) { return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8); }
    private static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte b : bytes) result.append(String.format("%02x", b & 0xff));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
