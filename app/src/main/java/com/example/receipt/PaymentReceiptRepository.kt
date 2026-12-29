package com.example.receipt

import com.example.data.local.PaymentReceiptDao
import com.example.data.local.PaymentReceiptEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Strictly local Repository for Payment Receipts backed by Room.
 * Zero network calls, zero server dependencies.
 */
class PaymentReceiptRepository(private val dao: PaymentReceiptDao) {

    fun observeReceiptsForUser(userId: String): Flow<List<PaymentReceipt>> =
        dao.getReceiptsForUserFlow(userId).map { list -> list.map { it.toDomain() } }

    fun observeAllReceipts(): Flow<List<PaymentReceipt>> =
        dao.getAllReceiptsFlow().map { list -> list.map { it.toDomain() } }

    suspend fun getReceiptsForUser(userId: String): List<PaymentReceipt> =
        dao.getReceiptsForUser(userId).map { it.toDomain() }

    suspend fun getReceiptById(receiptId: String): PaymentReceipt? =
        dao.getReceiptById(receiptId)?.toDomain()

    suspend fun getReceiptByTransactionId(transactionId: String): PaymentReceipt? =
        dao.getReceiptByTransactionId(transactionId)?.toDomain()

    suspend fun saveReceipt(receipt: PaymentReceipt) {
        if (receipt.isTest) return
        dao.upsertReceipt(PaymentReceiptEntity.fromDomain(receipt))
    }

    suspend fun deleteReceipt(receiptId: String) {
        dao.deleteReceiptById(receiptId)
    }

    suspend fun purgeTestReceipts() {
        dao.deleteTestReceipts()
    }
}
