package com.apk.claw.android.tool.impl;

import android.view.accessibility.AccessibilityNodeInfo;

import com.apk.claw.android.ClawApplication;
import com.apk.claw.android.R;
import com.apk.claw.android.service.ClawAccessibilityService;
import com.apk.claw.android.tool.BaseTool;
import com.apk.claw.android.tool.ToolParameter;
import com.apk.claw.android.tool.ToolResult;
import com.apk.claw.android.agent.guard.AppInstancePolicy;
import com.apk.claw.android.agent.guard.MiuiAppChooser;
import java.io.File;
import java.util.Arrays;

import java.util.Collections;
import java.util.List;
import java.util.Map;

public class OpenAppTool extends BaseTool {

    @Override
    public String getName() {
        return "open_app";
    }

    @Override
    public String getDisplayName() {
        return ClawApplication.Companion.getInstance().getString(R.string.tool_name_open_app);
    }

    @Override
    public String getDescriptionEN() {
        return "Open an application by package name. For Xiaomi Xiaohongshu instances use instance=main or clone; preferred uses the user's saved explicit choice. Handles the trusted system picker and verifies foreground. Never guess an account.";
    }

    @Override
    public String getDescriptionCN() {
        return "通过包名打开应用。小米小红书多开可指定 instance=main（主应用/左边）、clone（分身/右边）、preferred（用户保存的选择）。自动处理已识别的系统选择框并验证前台，不猜账号。";
    }

    @Override
    public List<ToolParameter> getParameters() {
        return Arrays.asList(
                new ToolParameter("package_name", "string", "The package name of the app to open", true),
                new ToolParameter("instance", "string", "main, clone, or preferred (default). Do not guess an account.", false)
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> params) {
        ClawAccessibilityService service = ClawAccessibilityService.getInstance();
        if (service == null) {
            return ToolResult.error("Accessibility service is not running");
        }
        String packageName = requireString(params, "package_name");
        String instance = String.valueOf(params.getOrDefault("instance", "preferred"));
        if (!Arrays.asList("main", "clone", "preferred").contains(instance)) return ToolResult.error("Unknown app instance; use main, clone or preferred");
        if (instance.equals("preferred")) {
            try { instance = AppInstancePolicy.preferred(new File(ClawApplication.Companion.getInstance().getFilesDir(), "openclaw-memory"), packageName); }
            catch (java.io.IOException e) { return ToolResult.error("Cannot read app instance preference"); }
        }
        boolean selected = false;
        boolean attemptedChoice = false;
        boolean success = service.openApp(packageName);
        if (!success) {
            return ToolResult.error("Failed to open app: " + packageName + ". Make sure the app is installed.");
        }

        // startActivity returning normally does not prove a vendor allowed the launch.
        String foreground = "unknown";
        long deadline = android.os.SystemClock.elapsedRealtime() + 12000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root != null) {
                try {
                    foreground = String.valueOf(root.getPackageName());
                    if (packageName.equals(foreground)) {
                        if ("clone".equals(instance) && !selected) return ToolResult.error("Target is foreground, but clone selection was not verified. Do not interact with an unconfirmed account.");
                        return ToolResult.success("Opened app; foreground verified: " + packageName + (selected ? "; system picker selection verified: " + instance : ""));
                    }
                } finally { root.recycle(); }
            }
            String screen = service.getScreenTree();
            if (MiuiAppChooser.matches(screen, packageName) && !attemptedChoice) {
                if (instance == null) return ToolResult.error("App instance choice required: main=小红书（左边）, clone=双开小红书（右边）. Ask the user which instance; do not repeat launch.");
                try {
                    android.content.pm.ApplicationInfo info = service.getPackageManager().getApplicationInfo("com.miui.securitycore", 0);
                    if ((info.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) return ToolResult.error("Untrusted app picker");
                } catch (android.content.pm.PackageManager.NameNotFoundException e) { return ToolResult.error("Picker package unavailable"); }
                attemptedChoice = true;
                selected = clickPickerChoice(service, packageName, instance);
                if (!selected) return ToolResult.error("App picker choice outcome unknown; do not retry blindly");
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ToolResult.error("App launch interrupted; foreground was not verified: " + packageName);
            }
        }
        return ToolResult.error("Launch requested but target is not foreground: " + packageName
                + "; actual foreground: " + foreground
                + "; picker choice attempted=" + attemptedChoice + ", selected=" + selected
                + ". Read the current screen to identify a remaining prompt. Do not repeat launch blindly.");
    }

    private boolean clickPickerChoice(ClawAccessibilityService service, String pkg, String instance) {
        if (!MiuiAppChooser.matches(service.getScreenTree(), pkg)) return false;
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return false;
        try {
            if (!"com.miui.securitycore".contentEquals(root.getPackageName())) return false;
            List<AccessibilityNodeInfo> choices = root.findAccessibilityNodeInfosByViewId(
                "com.miui.securitycore:id/" + ("clone".equals(instance) ? "app2" : "app1"));
            try {
                if (choices.size() != 1) return false;
                AccessibilityNodeInfo choice = choices.get(0);
                if (!choice.refresh() || !choice.isVisibleToUser() || !choice.isClickable() || !choice.isEnabled()) return false;
                List<AccessibilityNodeInfo> icons = choice.findAccessibilityNodeInfosByViewId("android:id/icon");
                try {
                    String expected = "clone".equals(instance) ? "双开小红书" : "小红书";
                    if (icons.size() != 1 || !expected.contentEquals(icons.get(0).getContentDescription())) return false;
                } finally { for (AccessibilityNodeInfo node : icons) node.recycle(); }
                // An accessibility action targets this system window. Never fall back to a
                // screen tap, which could hit a launcher icon if the picker disappears.
                return choice.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            } finally { for (AccessibilityNodeInfo node : choices) node.recycle(); }
        } finally { root.recycle(); }
    }
}
