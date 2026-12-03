package com.helix.core.storage

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory

/** Corruption is an error, never permission to delete a file. */
internal class PreservingSQLiteOpenHelperFactory(
    private val preview: AuxiliaryPreviewDatabase? = null,
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val delegate = configuration.callback
        val callback =
            object : SupportSQLiteOpenHelper.Callback(delegate.version) {
                override fun onConfigure(db: SupportSQLiteDatabase) = delegate.onConfigure(db)

                override fun onCreate(db: SupportSQLiteDatabase) = delegate.onCreate(db)

                override fun onUpgrade(
                    db: SupportSQLiteDatabase,
                    oldVersion: Int,
                    newVersion: Int,
                ) = delegate.onUpgrade(db, oldVersion, newVersion)

                override fun onDowngrade(
                    db: SupportSQLiteDatabase,
                    oldVersion: Int,
                    newVersion: Int,
                ) = delegate.onDowngrade(db, oldVersion, newVersion)

                override fun onOpen(db: SupportSQLiteDatabase) = delegate.onOpen(db)

                override fun onCorruption(db: SupportSQLiteDatabase): Unit =
                    throw SQLiteDatabaseCorruptException("Database corruption requires explicit recovery")
            }
        val helper =
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration
                    .builder(configuration.context)
                    .name(configuration.name)
                    .callback(callback)
                    .noBackupDirectory(configuration.useNoBackupDirectory)
                    .allowDataLossOnRecovery(false)
                    .build(),
            )
        val name = configuration.name
        if (preview == null || name == null) return helper
        // Workers, tools and backup can open a store without visiting its screen. Never let
        // a rejected preview reach a writable SQLite connection before foreground confirmation.
        val checked by lazy {
            try {
                PreviewDatabaseGate.requireCompatible(configuration.context, name, preview.databaseClass)
            } catch (required: PreviewDatabaseResetRequired) {
                throw IllegalStateException("${preview.fileName} requires repair on the reminders screen", required)
            }
        }
        return object : SupportSQLiteOpenHelper by helper {
            override val writableDatabase: SupportSQLiteDatabase
                get() = checked.let { helper.writableDatabase }

            override val readableDatabase: SupportSQLiteDatabase
                get() = checked.let { helper.readableDatabase }
        }
    }
}
