package com.apk.claw.android.agent.guard;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Map;

public class ActionPreconditionTest {
    private String screen(String counter, String button) {
        return "Package: com.xingin.xhs\n[TextView] text=\"" + counter + "\" bounds=[0,0][80,40]\n"
                + "[Button] text=\"" + button + "\" id=\"send\" [clickable] bounds=[100,100][200,200]\n";
    }
    @Test public void anUnrelatedCounterDoesNotInvalidateAStableTarget() {
        assertTrue(ActionPrecondition.matches("tap", Map.of("x",150,"y",150), screen("100","发送"), screen("101","发送")));
    }
    @Test public void aChangedTargetOrPackageIsRejected() {
        assertFalse(ActionPrecondition.matches("tap", Map.of("x",150,"y",150), screen("100","发送"), screen("101","删除")));
        assertFalse(ActionPrecondition.matches("tap", Map.of("x",150,"y",150), screen("100","发送"), screen("101","发送").replace("com.xingin.xhs","other.app")));
    }
    @Test public void repliesToDifferentRecipientsHaveIndependentDeduplicationKeys() throws Exception {
        var dir=java.nio.file.Files.createTempDirectory("reply-targets").toFile();
        String first=InteractionIdentity.replyTarget("[EditText] text=\"回复 @甲：\" [editable] [focused]");
        String second=InteractionIdentity.replyTarget("[EditText] text=\"回复 @乙：\" [editable] [focused]");
        assertNotEquals(first,second);
        assertTrue(new ContentVisitLedger(dir,"task").reserveInteraction("post",first,1000));
        assertTrue(new ContentVisitLedger(dir,"task").reserveInteraction("post",second,2000));
        assertFalse(new ContentVisitLedger(dir,"task").reserveInteraction("post",first,3000));
    }
}
