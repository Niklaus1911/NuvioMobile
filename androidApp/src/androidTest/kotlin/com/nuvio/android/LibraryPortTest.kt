package com.nuvio.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nuvio.app.features.library.MobileLibraryProbe
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryPortTest {
    @Test fun compareLibrary() {
        val result = MobileLibraryProbe.run()
        android.util.Log.i("MobileLibraryProbe", result)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString("stream", result + "\n")
        })
    }
}
