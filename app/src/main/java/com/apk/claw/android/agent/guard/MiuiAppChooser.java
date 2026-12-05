package com.apk.claw.android.agent.guard;

import java.util.regex.*;

/** Recognize the actual Xiaomi XSpace picker; coordinates always come from the fresh tree. */
public final class MiuiAppChooser {
    public static boolean matches(String screen, String pkg) {
        return AppInstancePolicy.XHS.equals(pkg) && screen != null &&
            screen.startsWith("Package: com.miui.securitycore\n") &&
            screen.contains("id=\"com.miui.securitycore:id/alertTitle\"") &&
            screen.contains("text=\"请选择要使用的应用\"") &&
            screen.contains("desc=\"小红书\"") && screen.contains("desc=\"双开小红书\"");
    }
    public static int[] target(String screen, String pkg, String instance) {
        if (!matches(screen, pkg) || !("main".equals(instance) || "clone".equals(instance))) return null;
        String desc = "clone".equals(instance) ? "双开小红书" : "小红书";
        int[] result = null;
        Pattern bounds = Pattern.compile("bounds=\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]");
        for (String line : screen.split("\n")) {
            if (!line.contains("desc=\"" + desc + "\"") || !line.contains("id=\"android:id/icon\"")) continue;
            Matcher m = bounds.matcher(line); if (!m.find() || result != null) return null;
            int l=Integer.parseInt(m.group(1)), t=Integer.parseInt(m.group(2));
            int r=Integer.parseInt(m.group(3)), b=Integer.parseInt(m.group(4));
            if (l >= r || t >= b) return null;
            result = new int[]{(l+r)/2,(t+b)/2};
        }
        return result;
    }
    private MiuiAppChooser() {}
}
