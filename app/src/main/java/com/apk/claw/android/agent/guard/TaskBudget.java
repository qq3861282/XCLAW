package com.apk.claw.android.agent.guard;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TaskBudget {
    private static final Pattern DURATION = Pattern.compile("(\\d+(?:\\.\\d+)?|[零一二两三四五六七八九十百]+)\\s*个?\\s*(半)?\\s*(小时|小時|hours?|h\\b|分钟|分鐘|minutes?|mins?)(半)?", Pattern.CASE_INSENSITIVE);
    private TaskBudget() {}
    public static long requestedDuration(String prompt) {
        Matcher matcher = DURATION.matcher(prompt);
        if (!matcher.find()) {
            if (prompt.matches("(?s).*半个?(小时|小時).*")) return 1_800_000L;
            if (prompt.matches("(?s).*半(小时|小時).*")) return 1_800_000L;
            return prompt.matches("(?s).*(一晚上|整晚|overnight).*") ? 6 * 3_600_000L : 0;
        }
        double value = number(matcher.group(1));
        if (matcher.group(2) != null || matcher.group(4) != null) value += 0.5;
        String unit = matcher.group(3).toLowerCase(java.util.Locale.ROOT);
        long multiplier = unit.startsWith("h") || unit.contains("小时") || unit.contains("小時") ? 3_600_000 : 60_000;
        long duration = Math.max(1, (long) (value * multiplier));
        int end = matcher.end();
        if (matcher.find() && prompt.substring(end, matcher.start()).trim().isEmpty()) {
            String nextUnit = matcher.group(3).toLowerCase(java.util.Locale.ROOT);
            if (multiplier == 3_600_000 && (nextUnit.contains("分") || nextUnit.startsWith("min")))
                duration = Math.addExact(duration, (long) (number(matcher.group(1)) * 60_000));
        }
        return duration;
    }
    private static double number(String text) {
        if (text.matches("[0-9.]+")) return Double.parseDouble(text);
        int total = 0, digit = 0;
        String digits = "零一二三四五六七八九";
        for (char c : text.toCharArray()) {
            if (c == '十' || c == '百') { total += (digit == 0 ? 1 : digit) * (c == '十' ? 10 : 100); digit = 0; }
            else digit = c == '两' ? 2 : digits.indexOf(c);
        }
        return total + digit;
    }
}
