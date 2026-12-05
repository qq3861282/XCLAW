package com.apk.claw.android.agent.guard;

import java.io.*;
import java.nio.file.*;
import java.util.Properties;
import java.util.regex.*;

/** Persist only explicit instance choices. Never infer a social account from its package. */
public final class AppInstancePolicy {
    public static final String XHS = "com.xingin.xhs";
    private static final Object LOCK = new Object();
    public static String explicitChoice(String goal, String packageName) {
        if (!XHS.equals(packageName)) return null;
        String result = null;
        for (String clause : goal.split("[\n。；;]")) {
            if (!clause.matches("(?s).*(小红书|双开|分身|主应用|主号|应用选择|启动应用).*")) continue;
            clause = clause.replaceAll("(?:不选|不要选|别选)[^，,。；;\n]*", "");
            Matcher m = Pattern.compile("第一个|左边|左侧|主应用|主号|原版|第二个|右边|右侧|双开小红书|小红书分身|分身小红书|双开账号|分身账号").matcher(clause);
            while (m.find()) {
                String value = m.group();
                result = value.matches("第一个|左边|左侧|主应用|主号|原版") ? "main" : "clone";
            }
        }
        return result;
    }
    public static void record(File directory, String goal) throws IOException {
        String value = explicitChoice(goal, XHS);
        if (value == null) return;
        synchronized (LOCK) {
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create app preferences");
            File file = new File(directory, "app-instances.properties");
            Properties p = load(file); p.setProperty(XHS, value);
            File tmp = new File(file + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { p.store(out, "Explicit app instance choices"); out.getFD().sync(); }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
    public static String preferred(File directory, String packageName) throws IOException {
        synchronized (LOCK) { return load(new File(directory, "app-instances.properties")).getProperty(packageName); }
    }
    private static Properties load(File f) throws IOException {
        Properties p = new Properties(); if (f.isFile()) try (FileInputStream in = new FileInputStream(f)) { p.load(in); } return p;
    }
    private AppInstancePolicy() {}
}
