package com.apk.claw.android.agent.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative extraction for observed Xiaohongshu detail pages, not feed cards or comments. */
public final class ContentIdentity {
    private static final Pattern TEXT = Pattern.compile("text=\"([^\"]+)\"");
    public final String author;
    public final String title;
    private ContentIdentity(String author, String title) { this.author = author; this.title = title; }
    public String key() { return author.trim() + "\n" + title.trim(); }

    public static ContentIdentity parse(String screen) {
        if (screen == null || !screen.contains("com.xingin.xhs")) return null;
        // Detail pages have an author followed by the follow control. The feed has navigation here.
        List<String> values = new ArrayList<>();
        Matcher matcher = TEXT.matcher(screen);
        while (matcher.find()) values.add(matcher.group(1).trim());
        int follow = -1;
        for (int i = 1; i < Math.min(values.size(), 5); i++) {
            if (values.get(i).matches("关注|已关注|互相关注")) { follow = i; break; }
        }
        if (follow < 0) return null;
        String author = values.get(follow - 1);
        if (author.matches("发现|推荐|关注|附近|直播|购物|消息|我|首页|搜索") || author.length() > 45) return null;
        for (int i = follow + 1; i < values.size(); i++) {
            String title = values.get(i);
            // Commenters below a scrolled-off title are not new post titles.
            if (title.matches(".*条评论.*|评论\\s*\\d+.*")) return null;
            if (title.matches("\\d+/\\d+|\\d+|展开.*|说点什么.*") || title.length() < 6) continue;
            if (title.startsWith("回复") || title.startsWith("大家都在搜")) return null;
            return new ContentIdentity(author, title.substring(0, Math.min(100, title.length())));
        }
        return null;
    }
}
