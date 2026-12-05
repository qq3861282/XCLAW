package com.apk.claw.android.tool.impl;

import com.apk.claw.android.ClawApplication;
import com.apk.claw.android.R;
import com.apk.claw.android.tool.BaseTool;
import com.apk.claw.android.tool.ToolParameter;
import com.apk.claw.android.tool.ToolResult;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class FinishTool extends BaseTool {

    @Override
    public String getName() {
        return "finish";
    }

    @Override
    public String getDisplayName() {
        return ClawApplication.Companion.getInstance().getString(R.string.tool_name_finish);
    }

    @Override
    public String getDescriptionEN() {
        return "Finish a one-off task. Continuous tasks end only at the requested time or user stop; ordinary finish is only a checkpoint. Set status=blocked only for a real obstacle requiring help, never an iteration count.";
    }

    @Override
    public String getDescriptionCN() {
        return "结束一次性任务。持续任务只能到指定时间或用户叫停；普通完成只记作阶段进度。确有需要处理的阻塞时设置 status=blocked，不能因内部轮数结束。";
    }

    @Override
    public List<ToolParameter> getParameters() {
        return Arrays.asList(
                new ToolParameter("summary", "string", "Actual outcome or the concrete obstacle", true),
                new ToolParameter("status", "string", "completed or blocked; blocked requires a real obstacle, never an iteration budget", false)
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> params) {
        String summary = requireString(params, "summary");
        return ToolResult.success(("blocked".equals(params.get("status")) ? "任务阻塞: " : "完成任务: ") + summary);
    }
}
