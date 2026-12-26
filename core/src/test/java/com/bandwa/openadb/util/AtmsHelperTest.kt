package com.bandwa.openadb.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AtmsHelperTest {
    private val pkg = "com.baidu.naviauto"
    private val header = "Stack id=12 bounds=[0,0][1280,720] displayId=4 userId=0"
    private val task = "taskId=55: $pkg/$pkg.SlashActivity bounds=[0,0][1280,720] userId=0 visible=true"
    private val top = "topActivity=ComponentInfo{$pkg/com.baidu.baidumaps.MapsActivity}"

    @Test fun prefersLiveMapOverStaleMainTask() {
        val output = """
            Stack id=1 bounds=[0,0][1920,720] displayId=0 userId=0
              ${task.replace("true", "false")} $top
            $header
              $task $top
        """.trimIndent()
        assertEquals(AtmsHelper.RunningTask(12, 4, true), AtmsHelper.parseTask(output, pkg))
    }

    @Test fun missingTopDuringCrashIsNotReady() {
        assertEquals(AtmsHelper.RunningTask(12, 4, false), AtmsHelper.parseTask("$header\n$task", pkg))
    }

    @Test fun rejectsOtherPackageAndMalformedStack() {
        assertNull(AtmsHelper.parseTask("$header\n${task.replace(pkg, pkg + "pro")} $top", pkg))
        assertNull(AtmsHelper.parseTask("$header\nStack id=?\n$task $top", pkg))
    }

    @Test fun distinguishesLauncherFromBaiduSplashRedirect() {
        val intent = "START u0 {act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] cmp=$pkg/"
        assertEquals(true, AtmsHelper.isExternalLaunch(intent + ".SlashActivity} from uid 10030", pkg, 10053))
        assertEquals(false, AtmsHelper.isExternalLaunch(intent + "com.baidu.baidumaps.MapsActivity} from uid 10053", pkg, 10053))
        assertEquals(false, AtmsHelper.isExternalLaunch("START u0 {cmp=$pkg/.SlashActivity} from uid 1000", pkg, 10053))
    }
}
