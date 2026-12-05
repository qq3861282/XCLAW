package com.apk.claw.android.agent.runtime

import com.apk.claw.android.agent.guard.TaskBudget

/** User goals and stopping rules are independent of planner turns and wording of follow-ups. */
object TaskIntent {
    fun isInternalLimitReason(text: String) = Regex("\\d+\\s*(轮|次|步|turns?|iterations?)|轮数|次数上限|达到.*上限|iterations?|turn limit", RegexOption.IGNORE_CASE).containsMatchIn(text)
    fun taskType(text: String): TaskType {
        val browsing = Regex("刷|浏览|养号|推荐流|[看逛].*(小红书|抖音|快手|视频|帖子|笔记)|browse|scroll.*feed", RegexOption.IGNORE_CASE).containsMatchIn(text)
        val socialWork = Regex("小红书|抖音|快手|TikTok", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
            Regex("连续做|随机.*(帖子|笔记)|帖子.*(互动|评论|点赞)|评论.*点赞|点赞.*收藏").containsMatchIn(text)
        return if (browsing || socialWork) TaskType.BROWSING else TaskType.GENERAL
    }
    fun untilStopped(text: String) = Regex("一直|持续|别停|不要停|不停下|直到.*(叫停|停止|通知)|等我.*(通知|停止|叫停)|我.*(通知|叫停).*才.*(停|结束)|until.*(stop|tell)|keep (going|browsing)", RegexOption.IGNORE_CASE).containsMatchIn(text)
    fun stopMode(text: String, deadlineAt: Long, type: TaskType): StopMode = when {
        deadlineAt > 0 -> StopMode.UNTIL_TIME
        untilStopped(text) -> StopMode.UNTIL_STOP
        Regex("[看刷览].{0,8}[一二两三四五六七八九十\\d]+[篇条个]|看完.*(结束|停止)|只看这[篇条]|看一眼").containsMatchIn(text) -> StopMode.ONCE
        type == TaskType.BROWSING -> StopMode.UNTIL_STOP
        else -> StopMode.ONCE
    }
    private fun explicitlyUntilStop(text: String) = Regex("直到.*(叫停|停止|通知)|等我.*(通知|停止|叫停)|我.*(通知|叫停).*才.*(停|结束)|一直(刷|浏览|运行)|持续(刷|浏览|运行)|until.*(stop|tell)", RegexOption.IGNORE_CASE).containsMatchIn(text)
    fun isStop(text: String) = Regex("^(请|现在|先|可以|好了[，,\\s]*|行了[，,\\s]*)?(停止|停|停下|停一下|取消|暂停|结束任务|别刷了|不刷了|不用刷了|不要再刷了|别再刷了|停止浏览|stop|cancel)(当前任务|任务|吧|了)?[！!。\\s]*$", RegexOption.IGNORE_CASE).matches(text.trim())
    fun isStatus(text: String) = text.trim().matches(Regex("[？?]+")) || Regex("^(现在)?(状态|进度|在干什么|在干嘛|什么情况|做到哪了|进行到哪了|怎么样了|进展如何|还在运行吗|还在刷吗|刷了多久|还有多久|还剩多久|怎么又?停了|为什么停了|(为啥|为什么|怎么)又?停下?来了)[？?。！!\\s]*$", RegexOption.IGNORE_CASE).matches(text.trim())
    fun isFollowUp(text: String) = Regex("^(继续|接着|别停|不要停|记得|记住|另外|还有|改成|改为|只看|不看|别看|禁止|不要|允许|可以|不限定|不限|看到啥|看到什么|等我|不是说|怎么又?停了|再刷|再浏览|也要|选帖|选贴|在这个过程中|回复要求|控制.*节奏)").containsMatchIn(text.trim())
    private fun changesScope(text: String) = Regex("只看|不看|别看|改成|改为|不限定|不限|看到啥|看到什么").containsMatchIn(text)
    private fun target(text: String): String = Regex("小红书|抖音|快手|视频号|哔哩哔哩|B站|微博|知乎|YouTube|TikTok", RegexOption.IGNORE_CASE).find(text)?.value ?: "当前目标应用"

    fun resolve(text: String, previous: TaskRequest?, now: Long, forceFollowUp: Boolean = false): TaskRequest? {
        val prompt = text.trim()
        // Preference subjects may precede the prohibition (e.g. negative posts: don't like).
        val contextualPreference = Regex("(别|不要|不许|禁止)(评论|点赞|收藏|关注|回复)").containsMatchIn(prompt)
        val switchApp = previous?.browsing == true && Regex("^(换|切换到?|改刷|接下来刷|接着刷)\\s*(小红书|抖音|快手|视频号|TikTok)[。！!\\s]*$", RegexOption.IGNORE_CASE).matches(prompt)
        val resumeQuestion = Regex("^(为啥|为什么|怎么).*(停|停止).*(继续|接着)").containsMatchIn(prompt)
        val followUp = isFollowUp(prompt) || contextualPreference || switchApp || resumeQuestion || forceFollowUp
        val explicitBrowsing = taskType(prompt) == TaskType.BROWSING
        val changesApp = previous != null && target(prompt) != "当前目标应用" && target(prompt) != target(previous.baseGoal)
        if (followUp && previous == null && !explicitBrowsing) return null
        val inherit = followUp && previous != null && (!changesApp || switchApp || forceFollowUp)
        val duration = TaskBudget.requestedDuration(prompt)
        if (!inherit) {
            val deadline = if (duration > 0) Math.addExact(now, duration) else 0L
            return TaskRequest(prompt, deadlineAt = deadline, startedAt = now)
        }
        previous!!
        val updates = (previous.updates + prompt).takeLast(24)
        val base = when {
            switchApp || (forceFollowUp && changesApp) -> "在${target(prompt)}浏览推荐内容，遵守用户最新范围要求。"
            previous.browsing && changesScope(prompt) -> "在${target(previous.baseGoal)}浏览推荐内容，遵守用户最新范围要求。"
            else -> previous.baseGoal
        }
        val mode = when {
            duration > 0 -> StopMode.UNTIL_TIME
            explicitlyUntilStop(prompt) -> StopMode.UNTIL_STOP
            previous.stopMode == StopMode.UNTIL_TIME && previous.deadlineAt <= now -> StopMode.UNTIL_STOP
            else -> previous.stopMode
        }
        val deadline = when {
            duration > 0 -> Math.addExact(now, duration)
            mode == StopMode.UNTIL_TIME -> previous.deadlineAt
            else -> 0L
        }
        return previous.copy(goal = base + "\n用户后续要求（最新要求优先）：\n" + updates.joinToString("\n"),
            baseGoal = base, updates = updates, stopMode = mode, deadlineAt = deadline,
            taskType = if (previous.browsing || explicitBrowsing) TaskType.BROWSING else previous.taskType)
    }
}
