package com.xraypulse.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.xraypulse.app.model.RuleAction
import com.xraypulse.app.model.RuleType
import com.xraypulse.app.model.SecurityType
import com.xraypulse.app.model.TransportType
import com.xraypulse.app.model.VpnProtocol

// Enum converters never throw: an unknown value stored by an older app
// version (e.g. an enum member that was later removed) must not crash the
// whole app while reading the database. Safe defaults match entity defaults.
class VpnTypeConverters {
    @TypeConverter fun fromProtocol(v: VpnProtocol): String = v.name
    @TypeConverter fun toProtocol(v: String): VpnProtocol =
        runCatching { VpnProtocol.valueOf(v) }.getOrDefault(VpnProtocol.VLESS)

    @TypeConverter fun fromTransport(v: TransportType): String = v.name
    @TypeConverter fun toTransport(v: String): TransportType =
        runCatching { TransportType.valueOf(v) }.getOrDefault(TransportType.TCP)

    @TypeConverter fun fromSecurity(v: SecurityType): String = v.name
    @TypeConverter fun toSecurity(v: String): SecurityType =
        runCatching { SecurityType.valueOf(v) }.getOrDefault(SecurityType.TLS)

    @TypeConverter fun fromRuleType(v: RuleType): String = v.name
    @TypeConverter fun toRuleType(v: String): RuleType =
        runCatching { RuleType.valueOf(v) }.getOrDefault(RuleType.DOMAIN)

    @TypeConverter fun fromRuleAction(v: RuleAction): String = v.name
    @TypeConverter fun toRuleAction(v: String): RuleAction =
        runCatching { RuleAction.valueOf(v) }.getOrDefault(RuleAction.PROXY)
}

@Database(
    entities = [
        ServerProfileEntity::class,
        SubscriptionEntity::class,
        RoutingRuleEntity::class
    ],
    version = 6,
    // exportSchema stays off: Room 2.7 + KSP2 schema export crashes with
    // kotlinx.serialization JsonDecodingException on this toolchain.
    // TODO: re-check with a newer Room/KSP pair before enabling; until then
    // every migration (1→2→3→4→5→6) is covered by a manual Robolectric migration
    // test in ExampleRobolectricTest instead of a generated schema.
    exportSchema = false
)
@TypeConverters(VpnTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun serverProfileDao(): ServerProfileDao
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun routingRuleDao(): RoutingRuleDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE server_profiles ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE server_profiles ADD COLUMN xhttpMode TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE server_profiles ADD COLUMN xhttpExtra TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE server_profiles ADD COLUMN pinSha256 TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Conditional subscription sync (If-None-Match / If-Modified-
                // Since) plus the digest of the last successful body.
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN etag TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN lastModified TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN bodySha256 TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Ручной порядок карточек подписок в главном списке; существующие
                // записи получают 0 и сохраняют прежний порядок (sortOrder, id DESC).
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "xray_pulse.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
