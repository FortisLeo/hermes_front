package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskListParserTest {
    // Shape of `am stack list` on Android 16, shortened.
    private val output = """
RootTask id=521 bounds=[0,0][720,1280] displayId=2 userId=0
 configuration={1.0 ldltr winConfig={ mBounds=Rect(0, 0 - 720, 1280) } display=2}
  taskId=521: com.android.settings/com.android.settings.MainSettings bounds=[0,0][720,1280] userId=0 visible=true topActivity=ComponentInfo{com.android.settings/com.android.settings.MainSettings}

RootTask id=510 bounds=[0,0][720,1640] displayId=0 userId=0
  taskId=510: com.android.chrome/com.google.android.apps.chrome.Main bounds=[0,0][720,1640] userId=0 visible=false topActivity=ComponentInfo{com.android.chrome/com.google.android.apps.chrome.Main}
RootTask id=3 bounds=[0,0][720,1640] displayId=0 userId=0
  taskId=4: unknown bounds=[0,0][720,1640] userId=0 visible=false
"""

    @Test fun readsEveryTaskWithItsDisplayAndVisibility() = assertEquals(
        listOf(VTask(521, 2, "com.android.settings", true), VTask(510, 0, "com.android.chrome", false)), TaskListParser.parse(output))

    @Test fun nothingFromAnErrorMessage() = assertEquals(emptyList<VTask>(), TaskListParser.parse("Error: unknown command"))
}
