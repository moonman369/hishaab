package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class SyncCoreTest {
    @Test
    fun AC_M002_3_syncCoreTestsRunOnTheJvmWithoutAndroid() {
        assertTrue(SyncCore.VERSION.matches(Regex("""\d+\.\d+\.\d+""")))
    }

    /** sync-core is compiled into the Android module, so it must never depend on the Android SDK. */
    @Test
    fun mainSourcesHaveNoAndroidImports() {
        val offenders = File("src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readLines().any { it.trimStart().startsWith("import android.") || it.trimStart().startsWith("import androidx.") } }
            .map { it.path }
            .toList()
        assertTrue(offenders.isEmpty(), "Android imports in sync-core: $offenders")
    }
}
