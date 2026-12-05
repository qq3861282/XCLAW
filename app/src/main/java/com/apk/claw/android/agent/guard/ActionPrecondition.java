package com.apk.claw.android.agent.guard;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validate the action's target; unrelated live counters need not invalidate a stable button. */
public final class ActionPrecondition {
    private static final Pattern BOUNDS = Pattern.compile("bounds=\\[(-?\\d+),\\s*(-?\\d+)\\]\\[(-?\\d+),\\s*(-?\\d+)\\]");
    private static final Pattern LABEL = Pattern.compile("(?:text|desc)=\"([^\"]*)\"");
    private ActionPrecondition() {}
    public static boolean matches(String tool, Map<String, Object> parameters, String before, String after) {
        if (ProgressGuard.fingerprint(before).equals(ProgressGuard.fingerprint(after))) return true;
        if (!packageLine(before).equals(packageLine(after))) return false;
        if (tool.equals("tap") || tool.equals("long_press")) {
            Object x = parameters.get("x"), y = parameters.get("y");
            if (!(x instanceof Number) || !(y instanceof Number)) return false;
            String first = target(before, ((Number)x).intValue(), ((Number)y).intValue());
            return first != null && first.equals(target(after, ((Number)x).intValue(), ((Number)y).intValue()));
        }
        if (tool.equals("input_text")) {
            String first = focusedInput(before);
            return first != null && first.equals(focusedInput(after));
        }
        return normalizeCounters(ProgressGuard.fingerprint(before)).equals(normalizeCounters(ProgressGuard.fingerprint(after)));
    }
    private static String packageLine(String screen) { return screen.split("\n", 2)[0]; }
    public static boolean targetsLabel(String screen, Map<String, Object> parameters, String label) {
        Object x=parameters.get("x"), y=parameters.get("y");
        if (!(x instanceof Number) || !(y instanceof Number)) return false;
        for (String line:screen.split("\n")) {
            if (!line.contains("text=\""+label+"\"") && !line.contains("desc=\""+label+"\"")) continue;
            Matcher b=BOUNDS.matcher(line); if(!b.find()) continue;
            int px=((Number)x).intValue(), py=((Number)y).intValue();
            if(Integer.parseInt(b.group(1))<=px && px<Integer.parseInt(b.group(3)) && Integer.parseInt(b.group(2))<=py && py<Integer.parseInt(b.group(4))) return true;
        }
        return false;
    }
    private static String normalizeCounters(String value) {
        return value.replaceAll("(?m)^\\d+(?:\\.\\d+)?[万千wW]?(?:条评论|个赞)?$", "<counter>")
                .replaceAll("\\d+(?:秒|分钟|小时)前", "<relative-time>");
    }
    private static String focusedInput(String screen) {
        for (String line : screen.split("\n")) if (line.contains("[editable]") && line.contains("[focused]")) return line.trim();
        return null;
    }
    private static String target(String screen, int x, int y) {
        String candidate = null; long area = Long.MAX_VALUE; int[] rect = null;
        for (String line : screen.split("\n")) {
            if (!line.contains("[clickable]") && !line.contains("[long-clickable]") && !line.contains("[editable]")) continue;
            Matcher bounds = BOUNDS.matcher(line); if (!bounds.find()) continue;
            int l = Integer.parseInt(bounds.group(1)), t = Integer.parseInt(bounds.group(2));
            int r = Integer.parseInt(bounds.group(3)), b = Integer.parseInt(bounds.group(4));
            long size = (long)(r - l) * (b - t);
            if (l <= x && x < r && t <= y && y < b && size > 0 && size < area) {
                candidate = line.trim(); area = size; rect = new int[]{l,t,r,b};
            }
        }
        if (candidate == null) return null;
        StringBuilder labels = new StringBuilder();
        for (String line : screen.split("\n")) {
            Matcher bounds = BOUNDS.matcher(line); if (!bounds.find()) continue;
            int l = Integer.parseInt(bounds.group(1)), t = Integer.parseInt(bounds.group(2));
            int r = Integer.parseInt(bounds.group(3)), b = Integer.parseInt(bounds.group(4));
            if (l < rect[0] || t < rect[1] || r > rect[2] || b > rect[3]) continue;
            Matcher label = LABEL.matcher(line);
            while (label.find()) if (!label.group(1).isBlank()) labels.append(label.group(1)).append('\n');
        }
        if (labels.length() == 0) return null;
        return candidate + "\n" + labels;
    }
}
