package com.apk.claw.android.agent.guard;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** Explicit user corrections update policy without asking a model to summarize them. */
public final class BrowsingPolicy {
    private static final Object LOCK = new Object();
    public final boolean noSearch;
    public final boolean noProducts;
    public BrowsingPolicy(File directory, String importedPreferences, String prompt) throws IOException {
        synchronized (LOCK) {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create policy directory");
        File file = new File(directory, "browsing-policy.properties");
        Properties policy = new Properties();
        if (file.isFile()) try (FileInputStream in = new FileInputStream(file)) { policy.load(in); }
        boolean search = Boolean.parseBoolean(policy.getProperty("noSearch", String.valueOf(importedPreferences.contains("禁止搜索"))));
        boolean products = Boolean.parseBoolean(policy.getProperty("noProducts", String.valueOf(importedPreferences.contains("不看单品"))));
        for (String clause : prompt.split("[，,。；;！!\\n]")) {
            if (clause.matches("(?s).*(不限定范围|不限范围|内容不限|看到啥刷啥|看到什么刷什么).*")) products = false;
            if (clause.matches("(?s).*(禁止搜索|禁止搜|不要搜|不准搜|别搜).*")) search = true;
            else if (clause.matches("(?s).*(允许搜索|可以搜索).*")) search = false;
            if (clause.matches("(?s).*(不看产品|不看单品|不要看产品|别看产品|禁止.*单品).*")) products = true;
            else if (clause.matches("(?s).*(允许看单品|可以看单品|允许看产品|可以看产品).*")) products = false;
        }
        noSearch = search;
        noProducts = products;
        policy.setProperty("noSearch", String.valueOf(search));
        policy.setProperty("noProducts", String.valueOf(products));
        File temporary = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            policy.store(out, "Explicit user preferences only; no historical task goals");
            out.getFD().sync();
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
    public String context() {
        return "\n## 当前浏览偏好\n" + (noSearch ? "禁止搜索；从推荐页浏览。" : "搜索未被用户禁止。")
                + (noProducts ? "不看单品；跳过产品选购和测评。" : "单品内容未被用户禁止。") + "\n";
    }
}
