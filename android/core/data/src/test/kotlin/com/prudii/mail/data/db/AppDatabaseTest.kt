package com.prudii.mail.data.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import org.robolectric.RobolectricTestRunner
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(RobolectricTestRunner::class)
class AppDatabaseTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun schemaIsExported() {
        val name = ApplicationProvider.getApplicationContext<Context>().getDatabasePath("schema.db").path
        helper.createDatabase(name, 1).close()
    }
}
