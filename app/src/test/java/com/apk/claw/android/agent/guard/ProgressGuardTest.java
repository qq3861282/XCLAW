package com.apk.claw.android.agent.guard;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.Files;

public class ProgressGuardTest {
    private static String screen(String author, String title) {
        return "Package: com.xingin.xhs\n[TextView] text=\"" + author + "\" bounds=[10,10][200,50]\n"
                + "[TextView] text=\"关注\"\n[TextView] text=\"1/8\"\n[TextView] text=\"" + title + "\"\n";
    }

    @Test public void changedCoordinatesDoNotConcealAStall() {
        ProgressGuard guard = new ProgressGuard();
        assertNull(guard.beforeAction(screen("作者甲", "摄影光线拍摄流程详解"), 1));
        assertNull(guard.beforeAction(screen("作者甲", "摄影光线拍摄流程详解").replace("10,10", "11,12"), 2));
        assertNotNull(guard.beforeAction(screen("作者甲", "摄影光线拍摄流程详解"), 3));
        assertNotNull(guard.beforeAction(screen("作者甲", "摄影光线拍摄流程详解"), 4));
        assertNotNull(guard.beforeAction(screen("作者甲", "摄影光线拍摄流程详解"), 5));
        assertTrue(guard.shouldStop());
    }

    @Test public void alternatingPagesAreDetected() {
        ProgressGuard guard = new ProgressGuard();
        for (int i = 0; i < 5; i++) assertNull(guard.beforeAction(screen("作者", "页面内容足够长" + (i % 2)), i));
        assertNotNull(guard.beforeAction(screen("作者", "页面内容足够长1"), 6));
    }

    @Test public void changingImagesDoesNotResetThePostDeadline() {
        ProgressGuard guard = new ProgressGuard();
        guard.enterContent("author/post", 1);
        assertNull(guard.beforeAction(screen("作者", "摄影流程第一个页面"), 2));
        assertNotNull(guard.beforeAction(screen("作者", "摄影流程第二个页面"), 180002));
    }

    @Test public void observationsPersistAcrossRestartsAndAuthorsHaveALimit() throws Exception {
        java.io.File directory = Files.createTempDirectory("claw-visit-test").toFile();
        ContentVisitLedger first = new ContentVisitLedger(directory);
        ContentIdentity post = ContentIdentity.parse(screen("作者甲", "摄影光线拍摄流程详解"));
        assertNotNull(post);
        assertNull(first.enter(post, 1000));
        ContentVisitLedger restarted = new ContentVisitLedger(directory);
        assertNotNull(restarted.enter(post, 2000));
        assertNull(restarted.enter(ContentIdentity.parse(screen("作者甲", "摄影验收拍摄流程详解")), 3000));
        assertNull(restarted.enter(ContentIdentity.parse(screen("作者甲", "摄影预算拍摄流程详解")), 4000));
        assertNotNull(restarted.enter(ContentIdentity.parse(screen("作者甲", "摄影布局拍摄流程详解")), 5000));
        assertTrue(restarted.context().contains("不是待办任务"));
    }

    @Test public void feedCardsAndOtherAppsAreNotMistakenForPostDetails() {
        assertNull(ContentIdentity.parse("Package: com.xingin.xhs\ntext=\"发现\"\ntext=\"关注\"\ntext=\"推荐流里的卡片标题\""));
        assertNull(ContentIdentity.parse(screen("作者", "标题足够六个字符").replace("com.xingin.xhs", "other.app")));
    }

    @Test public void aRequestedDurationIsNotSilentlyShortened() {
        assertEquals(6 * 3600000L, TaskBudget.requestedDuration("刷小红书6小时，每15分钟检查"));
        assertEquals(900000L, TaskBudget.requestedDuration("browse for 15 minutes"));
        assertEquals(999 * 3600000L, TaskBudget.requestedDuration("刷999小时"));
        assertEquals(0L, TaskBudget.requestedDuration("打开设置"));
    }

    @Test public void userCorrectionsReplaceOldPreferencesAndSurviveRestarts() throws Exception {
        java.io.File directory = Files.createTempDirectory("claw-policy-test").toFile();
        BrowsingPolicy old = new BrowsingPolicy(directory, "禁止搜索。不看单品。", "开始浏览");
        assertTrue(old.noSearch);
        assertTrue(old.noProducts);
        BrowsingPolicy updated = new BrowsingPolicy(directory, "禁止搜索。不看单品。", "现在允许搜索，可以看单品");
        assertFalse(updated.noSearch);
        assertFalse(updated.noProducts);
        BrowsingPolicy restarted = new BrowsingPolicy(directory, "禁止搜索。不看单品。", "继续浏览");
        assertFalse(restarted.noSearch);
        assertFalse(restarted.noProducts);
    }

    @Test public void anUnknownCommentOutcomeCannotBeRetriedAfterRestart() throws Exception {
        java.io.File directory = Files.createTempDirectory("claw-interaction-test").toFile();
        assertTrue(new ContentVisitLedger(directory).reserveInteraction("author/post", "comment", 1000));
        assertFalse(new ContentVisitLedger(directory).reserveInteraction("author/post", "comment", 2000));
        assertTrue(new ContentVisitLedger(directory).reserveInteraction("another/post", "comment", 3000));
    }

    @Test public void authorCountsAndTheCurrentPostSurviveAPlannerHandoff() throws Exception {
        var directory = Files.createTempDirectory("logical-task-visits").toFile();
        var first = ContentIdentity.parse(screen("作者甲", "第一篇摄影拍摄内容"));
        assertNull(new ContentVisitLedger(directory,"logical-task").enter(first,1000));
        var continued = new ContentVisitLedger(directory,"logical-task");
        assertNull(continued.enter(first,2000));
        continued.leaveContent(); assertNotNull(continued.enter(first,2500));
        assertNull(continued.enter(ContentIdentity.parse(screen("作者甲","第二篇摄影拍摄内容")),3000));
        assertNotNull(new ContentVisitLedger(directory,"logical-task").enter(ContentIdentity.parse(screen("作者甲","第三篇摄影拍摄内容")),4000));
    }

    @Test public void scrollingIntoCommentsDoesNotInventANewPostTitle() {
        assertNull(ContentIdentity.parse("Package: com.xingin.xhs\ntext=\"作者甲\"\ntext=\"关注\"\ntext=\"共 184 条评论\"\ntext=\"长昵称评论者\"\ntext=\"评论正文不应当成笔记标题\""));
    }

    @Test public void closingAKeyboardDoesNotResetThePostStayLimit() {
        var guard=new ProgressGuard(); guard.enterContent("same-post",1000);
        guard.recoveryAttempt(); guard.successfulRecovery();
        assertNotNull(guard.beforeAction(screen("作者甲","仍然在同一篇摄影笔记"),181001));
    }

    @Test public void unrestrictedContentClearsAnOlderProductExclusion() throws Exception {
        var directory=Files.createTempDirectory("scope-update").toFile();
        new BrowsingPolicy(directory,"不看单品。","开始浏览");
        assertFalse(new BrowsingPolicy(directory,"不看单品。","不限定范围，看到啥刷啥").noProducts);
    }
}
