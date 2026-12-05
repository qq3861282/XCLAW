package com.apk.claw.android.agent.guard;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replies to different people are distinct; an unknown outcome for the same target is not retried. */
public final class InteractionIdentity {
    private InteractionIdentity() {}
    public static String replyTarget(String screen) {
        for (String line : screen.split("\n")) {
            if (!line.contains("[editable]")) continue;
            Matcher recipient = Pattern.compile("回复\\s*@([^：:\"\\n]{1,80})[：:]").matcher(line);
            if (recipient.find()) return "reply:" + recipient.group(1).trim();
        }
        return "top-level-comment";
    }
}
