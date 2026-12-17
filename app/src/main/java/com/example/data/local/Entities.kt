package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.model.AdSquare
import com.example.model.SquareStatus

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey val id: String,
    val firstName: String,
    val lastName: String,
    val phoneNumber: String,
    val totalScore: Int,
    val token: String,
    val registeredAt: Long
)

@Entity(tableName = "squares")
data class SquareEntity(
    @PrimaryKey val squareNumber: Int, // 1..50
    val status: String,
    val completedAt: Long?,
    val cycleId: String
) {
    fun toDomain(): AdSquare {
        val squareStatus = try {
            SquareStatus.valueOf(status)
        } catch (e: Exception) {
            SquareStatus.READY
        }
        return AdSquare(
            squareNumber = squareNumber,
            status = squareStatus,
            completedAt = completedAt,
            cycleId = cycleId
        )
    }

    companion object {
        fun fromDomain(square: AdSquare): SquareEntity {
            return SquareEntity(
                squareNumber = square.squareNumber,
                status = square.status.name,
                completedAt = square.completedAt,
                cycleId = square.cycleId
            )
        }
    }
}

@Entity(tableName = "daily_cycles")
data class CycleEntity(
    @PrimaryKey val cycleId: String,
    val userId: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val completedSquares: Int
)

@Entity(tableName = "ad_logs")
data class AdLogEntity(
    @PrimaryKey val sessionId: String,
    val userId: String,
    val squareNumber: Int,
    val cycleId: String,
    val timestamp: Long,
    val durationSeconds: Int,
    val status: String,
    val token: String
)

@Entity(
    tableName = "purchase_history",
    indices = [Index(value = ["userId", "createdAtMs"])]
)
data class PurchaseHistoryEntity(
    @PrimaryKey val purchaseId: String,
    val userId: String,
    val productId: String,
    val productTitle: String,
    val productType: String,
    val amountToman: Long,
    val unitsGranted: Int,
    val orderId: String,
    val status: String,
    val createdAt: String,
    val createdAtMs: Long
) {
    fun toDomain(): com.example.model.PurchaseHistoryRecord =
        com.example.model.PurchaseHistoryRecord(
            purchaseId = purchaseId,
            userId = userId,
            productId = productId,
            productTitle = productTitle,
            productType = productType,
            amountToman = amountToman,
            unitsGranted = unitsGranted,
            orderId = orderId,
            status = status,
            createdAt = createdAt,
            createdAtMs = createdAtMs
        )

    companion object {
        fun fromDomain(record: com.example.model.PurchaseHistoryRecord): PurchaseHistoryEntity =
            PurchaseHistoryEntity(
                purchaseId = record.purchaseId,
                userId = record.userId,
                productId = record.productId,
                productTitle = record.productTitle,
                productType = record.productType,
                amountToman = record.amountToman,
                unitsGranted = record.unitsGranted,
                orderId = record.orderId,
                status = record.status,
                createdAt = record.createdAt,
                createdAtMs = record.createdAtMs
            )
    }
}

@Entity(
    tableName = "reward_claim_history",
    indices = [Index(value = ["userId", "updatedAtMs"])]
)
data class RewardClaimHistoryEntity(
    @PrimaryKey val id: String,
    val trackingCode: String,
    val userId: String,
    val rewardId: String,
    val rewardTitle: String,
    val rewardImage: String,
    val costPoints: Int,
    val status: String,
    val recipientName: String,
    val phone: String,
    val shippingAddress: String,
    val trackingNumber: String,
    val adminNotes: String,
    val createdAt: String,
    val updatedAtMs: Long
) {
    fun toDomain(): com.example.model.RewardClaimRecord =
        com.example.model.RewardClaimRecord(
            id = id,
            trackingCode = trackingCode,
            userId = userId,
            rewardId = rewardId,
            rewardTitle = rewardTitle,
            rewardImage = rewardImage,
            costPoints = costPoints,
            status = status,
            recipientName = recipientName,
            phone = phone,
            shippingAddress = shippingAddress,
            trackingNumber = trackingNumber,
            adminNotes = adminNotes,
            createdAt = createdAt
        )

    companion object {
        fun fromDomain(
            record: com.example.model.RewardClaimRecord,
            updatedAtMs: Long = System.currentTimeMillis()
        ): RewardClaimHistoryEntity =
            RewardClaimHistoryEntity(
                id = record.id,
                trackingCode = record.trackingCode,
                userId = record.userId,
                rewardId = record.rewardId,
                rewardTitle = record.rewardTitle,
                rewardImage = record.rewardImage,
                costPoints = record.costPoints,
                status = record.status,
                recipientName = record.recipientName,
                phone = record.phone,
                shippingAddress = record.shippingAddress,
                trackingNumber = record.trackingNumber,
                adminNotes = record.adminNotes,
                createdAt = record.createdAt,
                updatedAtMs = updatedAtMs
            )
    }
}

