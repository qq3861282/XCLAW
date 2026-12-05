package com.apk.claw.android.agent.runtime

import com.apk.claw.android.agent.guard.TaskBudget
import org.junit.Assert.*
import org.junit.Test

class TaskIntentTest {
    private val now = 1_800_000_000_000L

    @Test fun reportedFeishuPreferencesPreserveTheTaskAndItsDeadline() {
        val first = TaskIntent.resolve("刷抖音一小时", null, now)!!
        val next = TaskIntent.resolve("负能量的贴纸别评论点赞", first, now + 1000)!!
        assertEquals(first.id, next.id)
        assertEquals(first.deadlineAt, next.deadlineAt)
        assertEquals(StopMode.UNTIL_TIME, next.stopMode)
        assertTrue(next.goal.contains("别评论点赞"))
        val resumed = TaskIntent.resolve("怎么又停了？继续", next, now + 2000)!!
        assertEquals(first.id, resumed.id)
        assertEquals(first.deadlineAt, resumed.deadlineAt)
        assertEquals(first.id, TaskIntent.resolve("为啥停下来了？继续", next, now + 2000)!!.id)
        for (text in listOf("？", "?", "为啥停下来了？", "为什么停下来了？")) assertTrue(text, TaskIntent.isStatus(text))
        assertFalse(TaskIntent.isStatus("怎么又停了？继续"))
        assertNull(TaskIntent.resolve("负能量的帖子别评论点赞", null, now))
    }

    @Test fun anExplicitPlatformSwitchKeepsTheContinuousStoppingRule() {
        val first = TaskIntent.resolve("刷抖音一小时", null, now)!!
        for (app in listOf("小红书", "快手", "视频号", "抖音")) {
            val next = TaskIntent.resolve("换$app", first, now + 1000)!!
            assertEquals(first.id, next.id)
            assertEquals(first.deadlineAt, next.deadlineAt)
            assertEquals(StopMode.UNTIL_TIME, next.stopMode)
            assertTrue(next.baseGoal.contains(app))
        }
        assertEquals(StopMode.ONCE, TaskIntent.resolve("打开小红书", first, now)!!.stopMode)
        assertEquals(StopMode.ONCE, TaskIntent.resolve("换小红书", null, now)!!.stopMode)
    }

    @Test fun actualReportedWordingKeepsBrowsingProtectionAndFollowUpContext() {
        val first = TaskIntent.resolve("连续做2小时小红书随机帖子评论点赞收藏互动以及评论区点赞互动", null, now)!!
        assertTrue(first.browsing); assertEquals(StopMode.UNTIL_TIME, first.stopMode)
        for (prompt in listOf("也要控制评论的节奏 尽量给评论区的人多点赞", "选贴也要选有人点赞过和收藏过的贴", "在这个过程中别忘了给作者本身点赞收藏和评论")) {
            val next = TaskIntent.resolve(prompt, first, now + 1000)!!
            assertEquals(first.id, next.id); assertTrue(next.browsing); assertEquals(first.deadlineAt, next.deadlineAt)
        }
        val memoryTask = TaskRequest("写入永久记忆，打开小红书，选择第一个")
        assertTrue(TaskIntent.resolve("继续，刷两小时小红书", memoryTask, now)!!.browsing)
    }

    @Test fun anIterationCountCannotBeDisguisedAsABlockingReason() {
        assertTrue(TaskIntent.isInternalLimitReason("100次到了"))
        assertTrue(TaskIntent.isInternalLimitReason("已经执行60轮"))
        assertFalse(TaskIntent.isInternalLimitReason("请手动登录小红书"))
        assertFalse(TaskIntent.isInternalLimitReason("模型接口403额度不足"))
    }

    @Test fun theActualThreeUserMessagesPreserveOneContinuousBrowsingTask() {
        val first = TaskIntent.resolve("去浏览最新的帖子，小红书的，不限定范围，看到啥刷啥", null, now)!!
        val second = TaskIntent.resolve("继续别停，记得看评论，回复评论，等我通知再结束", first, now + 600_000)!!
        val third = TaskIntent.resolve("怎么又停了？不是说等我通知才能停？", second, now + 1_200_000)!!
        for (task in listOf(first, second, third)) {
            assertEquals(first.id, task.id); assertEquals(TaskType.BROWSING, task.taskType)
            assertEquals(StopMode.UNTIL_STOP, task.stopMode); assertEquals(0, task.deadlineAt)
            assertTrue(task.shouldContinue(now + 10 * 3_600_000))
        }
        assertTrue(third.goal.contains("回复评论")); assertTrue(third.goal.contains("不限定范围"))
        assertFalse(third.goal.contains("摄影拍摄")); assertFalse(third.userStoppingRule(now).contains("轮"))
    }

    @Test fun followUpsDoNotRestartOrRemoveATwoHourDeadline() {
        val first = TaskIntent.resolve("刷抖音两个小时", null, now)!!
        val second = TaskIntent.resolve("继续别停，记得看评论", first, now + 600_000)!!
        assertEquals(StopMode.UNTIL_TIME, second.stopMode)
        assertEquals(now + 7_200_000, first.deadlineAt); assertEquals(first.deadlineAt, second.deadlineAt)
        assertEquals(first.id, second.id)
        assertFalse(second.shouldContinue(first.deadlineAt)); assertTrue(second.shouldContinue(first.deadlineAt - 1))
    }

    @Test fun anExplicitUntilStoppedCorrectionReplacesTheOldDeadline() {
        val first = TaskIntent.resolve("刷小红书30分钟", null, now)!!
        val second = TaskIntent.resolve("等我通知再结束", first, now + 1000)!!
        assertEquals(first.id, second.id); assertEquals(StopMode.UNTIL_STOP, second.stopMode)
        assertEquals(0, second.deadlineAt)
    }

    @Test fun naturalDurationsAndLongerRequestsAreHonored() {
        assertEquals(7_200_000, TaskBudget.requestedDuration("看抖音两小时"))
        assertEquals(5_400_000, TaskBudget.requestedDuration("刷一个半小时"))
        assertEquals(5_400_000, TaskBudget.requestedDuration("刷1小时30分钟"))
        assertEquals(1_800_000, TaskBudget.requestedDuration("刷半个小时"))
        assertEquals(1_800_000, TaskBudget.requestedDuration("刷半小时"))
        assertEquals(3_600_000, TaskBudget.requestedDuration("刷一小时，每15分钟汇报"))
        assertEquals(86_400_000, TaskBudget.requestedDuration("刷24小时"))
        assertEquals(TaskType.BROWSING, TaskIntent.resolve("看抖音两小时", null, now)!!.taskType)
    }

    @Test fun aOneOffActionStillCompletesNormally() {
        val request = TaskIntent.resolve("打开抖音", null, now)!!
        assertEquals(StopMode.ONCE, request.stopMode); assertFalse(request.continuous)
        assertEquals(StopMode.ONCE, TaskIntent.resolve("打开小红书看一篇帖子", null, now)!!.stopMode)
    }

    @Test fun continuingWithoutContextNeverInventsATask() {
        assertNull(TaskIntent.resolve("继续别停", null, now))
    }

    @Test fun stopAndStatusHaveNaturalFormsAndNegationIsNotStop() {
        for (text in listOf("停止", "停吧", "可以停了", "好了，停吧", "别刷了", "取消任务")) assertTrue(text, TaskIntent.isStop(text))
        for (text in listOf("别停", "不要停", "不要停止", "等我通知再结束")) assertFalse(text, TaskIntent.isStop(text))
        for (text in listOf("状态", "现在进度", "还有多久", "现在怎么样了", "还在刷吗？")) assertTrue(text, TaskIntent.isStatus(text))
    }

    @Test fun changingScopeRetiresAnOldSpecificTargetAndKeepsTheApp() {
        val first = TaskIntent.resolve("刷抖音2小时，旧作者的冰箱帖子", null, now)!!
        val second = TaskIntent.resolve("不要看产品，只看拍摄", first, now + 1000)!!
        assertFalse(second.goal.contains("旧作者")); assertTrue(second.goal.contains("抖音"))
        assertTrue(second.browsing); assertEquals(first.deadlineAt, second.deadlineAt)
    }
}
