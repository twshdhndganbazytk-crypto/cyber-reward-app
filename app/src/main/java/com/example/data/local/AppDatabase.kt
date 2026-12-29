package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UserEntity::class,
        SquareEntity::class,
        CycleEntity::class,
        AdLogEntity::class,
        PurchaseHistoryEntity::class,
        RewardClaimHistoryEntity::class,
        PaymentReceiptEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun squareDao(): SquareDao
    abstract fun cycleDao(): CycleDao
    abstract fun adLogDao(): AdLogDao
    abstract fun purchaseHistoryDao(): PurchaseHistoryDao
    abstract fun rewardClaimHistoryDao(): RewardClaimHistoryDao
    abstract fun paymentReceiptDao(): PaymentReceiptDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `purchase_history` (
                        `purchaseId` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `productId` TEXT NOT NULL,
                        `productTitle` TEXT NOT NULL,
                        `productType` TEXT NOT NULL,
                        `amountToman` INTEGER NOT NULL,
                        `unitsGranted` INTEGER NOT NULL,
                        `orderId` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `createdAt` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`purchaseId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_purchase_history_userId_createdAtMs` ON `purchase_history` (`userId`, `createdAtMs`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reward_claim_history` (
                        `id` TEXT NOT NULL,
                        `trackingCode` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `rewardId` TEXT NOT NULL,
                        `rewardTitle` TEXT NOT NULL,
                        `rewardImage` TEXT NOT NULL,
                        `costPoints` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `recipientName` TEXT NOT NULL,
                        `phone` TEXT NOT NULL,
                        `shippingAddress` TEXT NOT NULL,
                        `trackingNumber` TEXT NOT NULL,
                        `adminNotes` TEXT NOT NULL,
                        `createdAt` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_reward_claim_history_userId_updatedAtMs` ON `reward_claim_history` (`userId`, `updatedAtMs`)"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `payment_receipts` (
                        `receiptId` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `productId` TEXT NOT NULL,
                        `productTitle` TEXT NOT NULL,
                        `productType` TEXT NOT NULL,
                        `amountToman` INTEGER NOT NULL,
                        `trackingNumber` TEXT NOT NULL,
                        `transactionId` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `paymentMethod` TEXT NOT NULL,
                        `paidAtMs` INTEGER NOT NULL,
                        `isTest` INTEGER NOT NULL,
                        `multiplierApplied` INTEGER NOT NULL,
                        `pointsAwarded` INTEGER NOT NULL,
                        `statusLabel` TEXT NOT NULL,
                        PRIMARY KEY(`receiptId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_payment_receipts_userId_paidAtMs` ON `payment_receipts` (`userId`, `paidAtMs`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_payment_receipts_transactionId` ON `payment_receipts` (`transactionId`)"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "reqabat_jayezah.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}

