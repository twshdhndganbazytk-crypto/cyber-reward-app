package com.example.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.example.receipt.PaymentReceipt
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "payment_receipts",
    indices = [
        Index(value = ["userId", "paidAtMs"]),
        Index(value = ["transactionId"], unique = true)
    ]
)
data class PaymentReceiptEntity(
    @PrimaryKey val receiptId: String,
    val userId: String,
    val productId: String,
    val productTitle: String,
    val productType: String,
    val amountToman: Long,
    val trackingNumber: String,
    val transactionId: String,
    val description: String,
    val paymentMethod: String,
    val paidAtMs: Long,
    val isTest: Boolean,
    val multiplierApplied: Int,
    val pointsAwarded: Int,
    val statusLabel: String
) {
    fun toDomain(): PaymentReceipt = PaymentReceipt(
        receiptId = receiptId,
        userId = userId,
        productId = productId,
        productTitle = productTitle,
        productType = productType,
        amountToman = amountToman,
        trackingNumber = trackingNumber,
        transactionId = transactionId,
        description = description,
        paymentMethod = paymentMethod,
        paidAtMs = paidAtMs,
        isTest = isTest,
        multiplierApplied = multiplierApplied,
        pointsAwarded = pointsAwarded,
        statusLabel = statusLabel
    )

    companion object {
        fun fromDomain(r: PaymentReceipt): PaymentReceiptEntity = PaymentReceiptEntity(
            receiptId = r.receiptId,
            userId = r.userId,
            productId = r.productId,
            productTitle = r.productTitle,
            productType = r.productType,
            amountToman = r.amountToman,
            trackingNumber = r.trackingNumber,
            transactionId = r.transactionId,
            description = r.description,
            paymentMethod = r.paymentMethod,
            paidAtMs = r.paidAtMs,
            isTest = r.isTest,
            multiplierApplied = r.multiplierApplied,
            pointsAwarded = r.pointsAwarded,
            statusLabel = r.statusLabel
        )
    }
}

@Dao
interface PaymentReceiptDao {
    @Query("SELECT * FROM payment_receipts WHERE userId = :userId AND isTest = 0 ORDER BY paidAtMs DESC")
    fun getReceiptsForUserFlow(userId: String): Flow<List<PaymentReceiptEntity>>

    @Query("SELECT * FROM payment_receipts WHERE isTest = 0 ORDER BY paidAtMs DESC")
    fun getAllReceiptsFlow(): Flow<List<PaymentReceiptEntity>>

    @Query("SELECT * FROM payment_receipts WHERE userId = :userId AND isTest = 0 ORDER BY paidAtMs DESC")
    suspend fun getReceiptsForUser(userId: String): List<PaymentReceiptEntity>

    @Query("SELECT * FROM payment_receipts WHERE receiptId = :receiptId AND isTest = 0 LIMIT 1")
    suspend fun getReceiptById(receiptId: String): PaymentReceiptEntity?

    @Query("SELECT * FROM payment_receipts WHERE transactionId = :transactionId AND isTest = 0 LIMIT 1")
    suspend fun getReceiptByTransactionId(transactionId: String): PaymentReceiptEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReceipt(entity: PaymentReceiptEntity)

    @Query("DELETE FROM payment_receipts WHERE receiptId = :receiptId")
    suspend fun deleteReceiptById(receiptId: String)

    @Query("DELETE FROM payment_receipts WHERE isTest = 1")
    suspend fun deleteTestReceipts()
}
