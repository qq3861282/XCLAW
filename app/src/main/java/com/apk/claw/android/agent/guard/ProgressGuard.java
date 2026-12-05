package com.apk.claw.android.agent.guard;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic circuit breaker; changing tap coordinates cannot hide a stalled screen. */
public final class ProgressGuard {
    private static final Pattern VALUES = Pattern.compile("(?:text|desc|id|pkg)=\"([^\"]*)\"");
    private final Deque<String> screens = new ArrayDeque<>();
    private int breaches;
    private String contentKey = "";
    private long contentSince;
    private int contentActions;

    public static String fingerprint(String screen) {
        if (screen == null || screen.trim().isEmpty()) return "";
        Matcher matcher = VALUES.matcher(screen);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String value = matcher.group(1).replaceAll("\\s+", " ").trim()
                    .replaceAll("\\b\\d{1,2}:\\d{2}(?::\\d{2})?\\b", "<time>");
            if (!value.isEmpty()) result.append(value).append('\n');
        }
        // A screen without accessible text is not evidence that a gesture worked.
        if (result.length() == 0) return "<unreadable>";
        Matcher states = Pattern.compile("\\[(?:checked|unchecked|selected|disabled)\\]").matcher(screen);
        while (states.find()) result.append(states.group()).append('\n');
        Matcher pkg = Pattern.compile("(?m)^Package: (.+)$").matcher(screen);
        if (pkg.find()) result.append("Package: ").append(pkg.group(1));
        return result.toString();
    }

    public void enterContent(String key, long now) {
        if (!key.equals(contentKey)) {
            contentKey = key;
            contentSince = now;
            contentActions = 0;
        }
    }

    public String beforeAction(String screen, long now) {
        String current = fingerprint(screen);
        if (current.isEmpty() || current.equals("<unreadable>")) {
            return reject("屏幕缺少可验证的信息；先重新观察，无法识别则停止。");
        }
        if (!contentKey.isEmpty() && (++contentActions > 30 || now - contentSince > 180_000)) {
            return reject("同一篇内容已达到停留上限；必须退出到推荐流，不能继续互动。");
        }
        screens.addLast(current);
        while (screens.size() > 9) screens.removeFirst();
        List<String> recent = new ArrayList<>(screens);
        int count = recent.size();
        if (count >= 3 && recent.get(count - 1).equals(recent.get(count - 2))
                && recent.get(count - 1).equals(recent.get(count - 3))) {
            return reject("连续三次操作没有可验证的页面进展；请返回并换一篇内容。");
        }
        for (int period = 2; period <= 3; period++) {
            if (count < period * 3) continue;
            boolean cycle = true;
            for (int i = count - period * 3; i < count - period; i++) {
                if (!recent.get(i).equals(recent.get(i + period))) { cycle = false; break; }
            }
            if (cycle) return reject("检测到页面往返循环；停止重复路径，重新规划。");
        }
        return null;
    }

    /** Permit one recovery navigation after a block; a failed recovery still increases breaches. */
    public void recoveryAttempt() { screens.clear(); }
    public void successfulRecovery() { screens.clear(); breaches = 0; }
    private String reject(String reason) { breaches++; return reason; }
    public String deny(String reason) { return reject(reason); }
    public boolean shouldStop() { return breaches >= 3; }
}
