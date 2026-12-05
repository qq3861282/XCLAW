package com.apk.claw.android.agent.guard;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.Files;
import java.io.File;

public class AppInstancePolicyTest {
    @Test public void explicitChoiceSurvivesRestartAndLatestChoiceWins() throws Exception {
        File dir=Files.createTempDirectory("app-choice").toFile();
        AppInstancePolicy.record(dir, "写入永久记忆，打开小红书，弹窗如果有两个小红书让你选择启动应用，选择第一个，也就是左边那一个");
        assertEquals("main", AppInstancePolicy.preferred(dir, AppInstancePolicy.XHS));
        AppInstancePolicy.record(dir,"刷两小时小红书");
        assertEquals("main", AppInstancePolicy.preferred(dir, AppInstancePolicy.XHS));
        AppInstancePolicy.record(dir,"打开小红书分身，右边那个");
        assertEquals("clone", AppInstancePolicy.preferred(dir, AppInstancePolicy.XHS));
        assertEquals("main",AppInstancePolicy.explicitChoice("请选择主应用，不选双开小红书",AppInstancePolicy.XHS));
        assertNull(AppInstancePolicy.explicitChoice("小红书有双开选择框",AppInstancePolicy.XHS));
        assertNull(AppInstancePolicy.explicitChoice("选择第一个", "com.other.app"));
    }
    private String picker() {
        return "Package: com.miui.securitycore\n[TextView] text=\"请选择要使用的应用\" id=\"com.miui.securitycore:id/alertTitle\"\n"
            +"[ImageView] desc=\"小红书\" id=\"android:id/icon\" bounds=[298,1900][421,2023]\n"
            +"[ImageView] desc=\"双开小红书\" id=\"android:id/icon\" bounds=[657,1900][780,2023]\n";
    }
    @Test public void chooserUsesFreshNamedBoundsAndRejectsUntrustedOrAmbiguousScreens() {
        assertArrayEquals(new int[]{359,1961},MiuiAppChooser.target(picker(),AppInstancePolicy.XHS,"main"));
        assertArrayEquals(new int[]{718,1961},MiuiAppChooser.target(picker(),AppInstancePolicy.XHS,"clone"));
        assertArrayEquals(new int[]{150,250},MiuiAppChooser.target(picker().replace("[298,1900][421,2023]","[100,200][200,300]"),AppInstancePolicy.XHS,"main"));
        assertNull(MiuiAppChooser.target(picker().replace("Package: com.miui.securitycore","Package: evil.app"),AppInstancePolicy.XHS,"main"));
        assertNull(MiuiAppChooser.target(picker(),AppInstancePolicy.XHS,"preferred"));
        assertNull(MiuiAppChooser.target(picker()+picker().split("\n")[2],AppInstancePolicy.XHS,"main"));
    }
}
