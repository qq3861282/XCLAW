package com.apk.claw.android.agent.guard;

import org.junit.Test;
import static org.junit.Assert.*;

public class UserGuidanceTest {
    @Test public void operationalGoalsAreNeverPromotedToPreferences() {
        assertTrue(UserGuidance.extract("刷六小时小红书，去旧作者的冰箱帖子，找到他继续看").isEmpty());
        assertTrue(UserGuidance.extract("分析这篇文章说的不要搜索是什么意思").isEmpty());
    }
    @Test public void explicitRulesAreClassifiedAndTheLatestTopicWins() {
        var rules = UserGuidance.extract("记住：禁止搜索，不看单品，只看摄影拍摄，允许搜索");
        assertEquals("允许搜索", rules.get("search"));
        assertEquals("不看单品", rules.get("products"));
        assertEquals("只看摄影拍摄", rules.get("content"));
        assertEquals(3, rules.size());
    }
    @Test public void executionPolicyAlsoUsesTheLatestClause() throws Exception {
        var directory = java.nio.file.Files.createTempDirectory("policy-latest").toFile();
        var policy = new BrowsingPolicy(directory, "", "禁止搜索，不看单品，允许搜索，可以看单品");
        assertFalse(policy.noSearch);
        assertFalse(policy.noProducts);
    }
}
