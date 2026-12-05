package com.apk.claw.android.agent.runtime

object ModelFailure {
    fun terminalMessage(code: Int, body: String): String? = when {
        code == 401 || code == 403 -> "模型接口鉴权或访问被拒绝（HTTP $code），请检查模型配置和接口额度。"
        code == 402 || Regex("quota|pre-consume|余额不足|额度不足|用量上限|Token Plan|\\(2056\\)", RegexOption.IGNORE_CASE).containsMatchIn(body) ->
            "模型接口额度或套餐用量不足（HTTP $code），任务已停止；充值或恢复额度后可继续原任务。"
        else -> null
    }
}
