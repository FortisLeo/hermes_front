package com.rishitgoklani.hermes_front_mobile.data.eval

import com.rishitgoklani.hermes_front_mobile.domain.eval.EvalProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileEvalStoreTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun savesLoadsAndClearsTheOpenRun() {
        val file = File(dir.root, "eval/active"); val store = FileEvalStore(file)
        assertNull(store.load())
        store.save(EvalProfile.Ui, 42L); assertEquals(EvalProfile.Ui to 42L, FileEvalStore(file).load())
        store.clear(); assertNull(store.load())
        file.parentFile!!.mkdirs(); file.writeText("garbage"); assertNull(store.load())
    }
}
