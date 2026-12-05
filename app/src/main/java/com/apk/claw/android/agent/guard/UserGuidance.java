package com.apk.claw.android.agent.guard;

import java.util.LinkedHashMap;
import java.util.Map;

/** Only explicit user rules become durable guidance. Operational goals never do. */
public final class UserGuidance {
    private UserGuidance() {}
    public static Map<String, String> extract(String message) {
        Map<String, String> rules = new LinkedHashMap<>();
        for (String raw : message.split("[，,。；;！!\\n]")) {
            String clause = raw.trim().replaceFirst("^(请记住|记得|记住|写入永久记忆|以后)[：:，,\\s]*", "");
            if (!clause.matches("^(禁止|不要|不看|别看|只看|喜欢|偏好|允许|可以|避免|每篇|同一作者|同一会话同一作者|最多|看评论|回复评论|不限定范围|不限范围|看到啥|看到什么).{0,180}$")) continue;
            String topic;
            if (clause.contains("搜索")) topic = "search";
            else if (clause.matches(".*(单品|家电|测评|开箱|促销).*")) topic = "products";
            else if (clause.matches(".*(评论|点赞|关注|互动).*")) topic = "interactions";
            else if (clause.contains("作者")) topic = "authors";
            else if (clause.matches(".*(看|喜欢|偏好|内容).*")) topic = "content";
            else continue;
            rules.put(topic, clause);
        }
        return rules;
    }
}
