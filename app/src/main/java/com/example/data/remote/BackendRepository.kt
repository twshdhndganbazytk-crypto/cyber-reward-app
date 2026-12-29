package com.example.data.remote

import android.content.Context
import android.util.Log
import com.example.data.local.AdLogEntity
import com.example.data.local.AppDatabase
import com.example.data.local.CycleEntity
import com.example.data.local.PreferencesManager
import com.example.data.local.PurchaseHistoryEntity
import com.example.data.local.RewardClaimHistoryEntity
import com.example.data.local.SquareEntity
import com.example.data.local.UserEntity
import com.example.model.AdSquare
import com.example.model.DailyCycle
import com.example.model.LeaderboardEntry
import com.example.model.Prize
import com.example.model.PurchaseHistoryRecord
import com.example.model.SquareStatus
import com.example.model.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID

import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class Result<out T> {
    data class Success<out T>(val data: T) : Result<T>()
    data class Error(val message: String, val code: Int = -1) : Result<Nothing>()
}

data class HealthCheckResult(
    val isSuccessful: Boolean,
    val httpStatusCode: Int = 0,
    val latencyMs: Long = 0,
    val serverStatus: String = "",
    val uptimeSeconds: Double = 0.0,
    val errorCategory: String? = null,
    val message: String,
    val tip: String = ""
)

class BackendRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val prefs: PreferencesManager
) {
    private val userDao = database.userDao()
    private val squareDao = database.squareDao()
    private val cycleDao = database.cycleDao()
    private val adLogDao = database.adLogDao()
    private val purchaseHistoryDao = database.purchaseHistoryDao()
    private val rewardClaimHistoryDao = database.rewardClaimHistoryDao()
    val supabaseClient = SupabaseApiClient(prefs)

    private val client = NetworkClientProvider.createResilientClient()

    // 24 hours in milliseconds
    private val CYCLE_DURATION_MS = 24 * 60 * 60 * 1000L

    /**
     * Test server reachability and diagnostics via GET /api/health.
     * Retries once on transient timeout or connection drops (safe idempotent check).
     */
    suspend fun checkServerHealth(): HealthCheckResult = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/health"
        val request = Request.Builder()
            .url(url)
            .get()
            .build()

        var lastError: ClassifiedNetworkError? = null
        var lastHttpCode = 0

        for (attempt in 1..2) {
            val startTime = System.currentTimeMillis()
            try {
                client.newCall(request).execute().use { response ->
                    val latencyMs = System.currentTimeMillis() - startTime
                    lastHttpCode = response.code
                    val body = response.body?.string().orEmpty()

                    if (response.isSuccessful) {
                        val json = try { JSONObject(body) } catch (e: Exception) { null }
                        val serverStatus = json?.optString("status") ?: "ok"
                        val uptime = json?.optDouble("uptime") ?: 0.0

                        return@withContext HealthCheckResult(
                            isSuccessful = true,
                            httpStatusCode = response.code,
                            latencyMs = latencyMs,
                            serverStatus = serverStatus,
                            uptimeSeconds = uptime,
                            errorCategory = null,
                            message = "اتصال به سرور ${ApiConfig.activeHost()} با موفقیت برقرار است (تاخیر: ${latencyMs}ms).",
                            tip = "سرور آنلاین است و درخواست‌ها بدون اختلال پردازش می‌شوند."
                        )
                    } else {
                        return@withContext HealthCheckResult(
                            isSuccessful = false,
                            httpStatusCode = response.code,
                            latencyMs = latencyMs,
                            errorCategory = "HTTP_${response.code}",
                            message = "سرور کد وضعیت ${response.code} برگرداند.",
                            tip = if (response.code in 502..504) "سرور موقتاً در حال راه‌اندازی مجدد است. لطفاً چند لحظه بعد مجدداً تلاش کنید." else "سرور پاسخ ناموفق ارسال کرد."
                        )
                    }
                }
            } catch (e: Exception) {
                val classified = classifyNetworkException(e)
                lastError = classified
                if (attempt < 2 && (classified.category == NetworkErrorCategory.TIMEOUT_FAILURE || classified.category == NetworkErrorCategory.TCP_CONNECT_FAILURE)) {
                    kotlinx.coroutines.delay(1200)
                    continue
                }
            }
        }

        val err = lastError ?: ClassifiedNetworkError(
            NetworkErrorCategory.GENERAL_NETWORK_ERROR,
            "Unknown connection failure",
            "خطای نامشخص در ارتباط با سرور",
            "لطفاً ارتباط اینترنت خود را بررسی نمایید."
        )

        HealthCheckResult(
            isSuccessful = false,
            httpStatusCode = lastHttpCode,
            latencyMs = 0,
            errorCategory = err.category.code,
            message = "${err.category.titlePersian}: ${err.userFacingMessage}",
            tip = err.recommendedAction
        )
    }

    /**
     * Test Neon PostgreSQL database connection and schema readiness via GET /api/health/db.
     */
    suspend fun checkDatabaseHealth(): HealthCheckResult = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/health/db"
        val request = Request.Builder()
            .url(url)
            .get()
            .build()

        val startTime = System.currentTimeMillis()
        try {
            client.newCall(request).execute().use { response ->
                val latencyMs = System.currentTimeMillis() - startTime
                val body = response.body?.string().orEmpty()
                val json = try { JSONObject(body) } catch (e: Exception) { null }
                val dbObj = json?.optJSONObject("database")
                val dbStatus = json?.optString("status")?.ifBlank { null }
                    ?: dbObj?.optString("status")
                    ?: "unknown"
                val schemaPresent = json?.optInt("tablesCount", -1)?.takeIf { it >= 0 }
                    ?: json?.optJSONObject("schema")?.optInt("presentCount", 0)
                    ?: 0
                val missingCount = json?.optJSONArray("missingTables")?.length() ?: 0
                val isSuccess = response.isSuccessful && (dbStatus == "connected" || json?.optBoolean("success") == true)

                if (isSuccess) {
                    HealthCheckResult(
                        isSuccessful = true,
                        httpStatusCode = response.code,
                        latencyMs = latencyMs,
                        serverStatus = dbStatus,
                        errorCategory = null,
                        message = "اتصال به دیتابیس Neon PostgreSQL با موفقیت برقرار است ($schemaPresent جدول فعال).",
                        tip = "بانک اطلاعاتی Neon PostgreSQL آماده پاسخ‌گویی است."
                    )
                } else {
                    HealthCheckResult(
                        isSuccessful = false,
                        httpStatusCode = response.code,
                        latencyMs = latencyMs,
                        serverStatus = dbStatus,
                        errorCategory = "PG_${response.code}",
                        message = json?.optString("message")?.ifBlank { null }
                            ?: json?.optString("error")?.ifBlank { null }
                            ?: "اتصال Neon PostgreSQL برقرار نشد (تعداد جداول مفقود: $missingCount).",
                        tip = "لطفاً اتصال DATABASE_URL و اجرای مایگریشن‌های Neon PostgreSQL را بررسی کنید."
                    )
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            HealthCheckResult(
                isSuccessful = false,
                httpStatusCode = 0,
                latencyMs = 0,
                errorCategory = classified.category.code,
                message = "${classified.category.titlePersian}: ${classified.userFacingMessage}",
                tip = classified.recommendedAction
            )
        }
    }

    suspend fun checkD1Health(): HealthCheckResult = checkDatabaseHealth()

    /**
     * Request OTP code via backend POST /api/auth/otp/request.
     */
    suspend fun requestOtp(phoneNumber: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanPhone = phoneNumber.trim()
        if (!cleanPhone.matches(Regex("^09[0-9]{9}\$"))) {
            return@withContext Result.Error("شماره موبایل وارد شده باید ۱۱ رقمی و با 09 شروع شود.")
        }

        val url = "${prefs.serverUrl.trimEnd('/')}/api/auth/otp/request"
        val payload = JSONObject().apply {
            put("phoneNumber", cleanPhone)
        }

        try {
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val debugOtp = json.optString("debugOtp", "")
                    val msg = json.optString("message", "کد تایید ارسال گردید.")
                    Result.Success(debugOtp.ifBlank { msg })
                } else {
                    val errJson = try { JSONObject(body) } catch(e: Exception) { null }
                    val msg = errJson?.optString("error") ?: "خطا در ارسال کد تایید از سرور"
                    Result.Error(msg, response.code)
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian} - ${classified.userFacingMessage} (${classified.recommendedAction})")
        }
    }

    /**
     * Normalizes Iranian phone numbers to canonical 09xxxxxxxxx ASCII digits
     * so reinstalling and logging in with Persian digits, spaces, or +98 never
     * creates a mismatch against the existing account.
     */
    private fun normalizeIranPhoneNumber(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '0'..'9' -> sb.append(ch)
            }
        }
        val digits = sb.toString()
        return when {
            digits.startsWith("00989") && digits.length == 14 -> "0${digits.substring(4)}"
            digits.startsWith("989") && digits.length == 12 -> "0${digits.substring(2)}"
            digits.startsWith("9") && digits.length == 10 -> "0$digits"
            else -> digits
        }
    }

    /**
     * Direct registration or login using server-side validated credentials (no SMS dependency).
     * Connects to POST /api/auth/login on backend.
     */
    suspend fun loginDirectly(
        firstName: String,
        lastName: String,
        phoneNumber: String,
        password: String = ""
    ): Result<User> = withContext(Dispatchers.IO) {
        val cleanPhone = normalizeIranPhoneNumber(phoneNumber)
        if (!cleanPhone.matches(Regex("^09[0-9]{9}\$"))) {
            return@withContext Result.Error("شماره موبایل وارد شده باید ۱۱ رقمی و با 09 شروع شود.")
        }

        val url = "${prefs.serverUrl.trimEnd('/')}/api/auth/login"
        val payload = JSONObject().apply {
            put("firstName", firstName.trim())
            put("lastName", lastName.trim())
            put("phoneNumber", cleanPhone)
            if (password.isNotBlank()) {
                put("password", password.trim())
            }
        }

        try {
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val userObj = json.optJSONObject("user")
                    if (userObj == null) {
                        return@withContext Result.Error("پاسخ نامعتبر از سرور: اطلاعات کاربر یافت نشد.")
                    }

                    val userId = userObj.optString("id")
                    val fName = userObj.optString("firstName", firstName)
                    val lName = userObj.optString("lastName", lastName)
                    val phone = userObj.optString("phoneNumber", cleanPhone)
                    val token = userObj.optString("token", "")
                    val score = userObj.optInt("totalScore", 0)

                    if (userId.isBlank() || token.isBlank()) {
                        return@withContext Result.Error("پاسخ نامعتبر از سرور احراز هویت: شناسه یا توکن کاربر معتبر نیست.")
                    }

                    val user = User(
                        id = userId,
                        firstName = fName,
                        lastName = lName,
                        phoneNumber = phone,
                        totalScore = score,
                        token = token,
                        registeredAt = System.currentTimeMillis()
                    )

                    userDao.saveUser(
                        UserEntity(
                            id = user.id,
                            firstName = user.firstName,
                            lastName = user.lastName,
                            phoneNumber = user.phoneNumber,
                            totalScore = user.totalScore,
                            token = user.token,
                            registeredAt = user.registeredAt
                        )
                    )
                    prefs.saveUserSession(user.id, user.firstName, user.lastName, user.phoneNumber, user.token, user.totalScore)
                    ensureActiveCycle(user.id)

                    Result.Success(user)
                } else {
                    val errJson = try { JSONObject(body) } catch (_: Exception) { null }
                    val msg = errJson?.optString("error")?.ifBlank { null }
                        ?: errJson?.optString("message")?.ifBlank { null }
                        ?: "خطا در ورود یا ثبت‌نام (کد ${response.code})"
                    Result.Error(msg, response.code)
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian} - ${classified.userFacingMessage} (${classified.recommendedAction})")
        }
    }

    suspend fun registerOrLoginUser(
        firstName: String,
        lastName: String,
        phoneNumber: String
    ): Result<User> = loginDirectly(firstName, lastName, phoneNumber, "")

    /**
     * Verify SMS OTP and complete user registration or login via backend POST /api/auth/otp/verify.
     */
    suspend fun verifyOtpAndLogin(
        firstName: String,
        lastName: String,
        phoneNumber: String,
        otpCode: String
    ): Result<User> = withContext(Dispatchers.IO) {
        val cleanPhone = normalizeIranPhoneNumber(phoneNumber)

        if (otpCode.length < 4) {
            return@withContext Result.Error("کد تایید وارد شده نامعتبر است.")
        }

        val url = "${prefs.serverUrl.trimEnd('/')}/api/auth/otp/verify"
        val payload = JSONObject().apply {
            put("firstName", firstName.trim())
            put("lastName", lastName.trim())
            put("phoneNumber", cleanPhone)
            put("otpCode", otpCode.trim())
        }

        try {
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val userObj = json.optJSONObject("user")
                    if (userObj == null) {
                        return@withContext Result.Error("پاسخ نامعتبر از سرور: اطلاعات کاربر یافت نشد.")
                    }

                    val userId = userObj.optString("id")
                    val fName = userObj.optString("firstName", firstName)
                    val lName = userObj.optString("lastName", lastName)
                    val phone = userObj.optString("phoneNumber", cleanPhone)
                    val token = userObj.optString("token", "")
                    val score = userObj.optInt("totalScore", 0)

                    if (userId.isBlank() || token.isBlank()) {
                        return@withContext Result.Error("پاسخ نامعتبر از سرور احراز هویت: توکن یا شناسه کاربر معتبر نیست.")
                    }

                    val user = User(
                        id = userId,
                        firstName = fName,
                        lastName = lName,
                        phoneNumber = phone,
                        totalScore = score,
                        token = token,
                        registeredAt = System.currentTimeMillis()
                    )

                    userDao.saveUser(
                        UserEntity(
                            id = user.id,
                            firstName = user.firstName,
                            lastName = user.lastName,
                            phoneNumber = user.phoneNumber,
                            totalScore = user.totalScore,
                            token = user.token,
                            registeredAt = user.registeredAt
                        )
                    )
                    prefs.saveUserSession(user.id, user.firstName, user.lastName, user.phoneNumber, user.token, user.totalScore)
                    ensureActiveCycle(user.id)

                    Result.Success(user)
                } else {
                    val errJson = try { JSONObject(body) } catch(e: Exception) { null }
                    val msg = errJson?.optString("error") ?: "کد تایید نامعتبر یا منقضی شده است."
                    Result.Error(msg, response.code)
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian} - ${classified.userFacingMessage} (${classified.recommendedAction})")
        }
    }

    private fun getTodayIranMidnight(nowMs: Long = System.currentTimeMillis()): Long {
        // Iran Standard Time is fixed UTC+3:30 year-round (matches server & Cloudflare Worker)
        val offsetMs = (3 * 3600 + 30 * 60) * 1000L
        val dayMs = 24 * 3600 * 1000L
        val tehranWallMs = nowMs + offsetMs
        val startOfDayWallMs = Math.floorDiv(tehranWallMs, dayMs) * dayMs
        return startOfDayWallMs - offsetMs
    }

    private fun getNextIranMidnight(nowMs: Long = System.currentTimeMillis()): Long {
        return getTodayIranMidnight(nowMs) + 24 * 3600 * 1000L
    }

    /**
     * Ensures an active cycle is present, resetting at midnight Iran time (12 AM Tehran time).
     */
    suspend fun ensureActiveCycle(userId: String): DailyCycle = withContext(Dispatchers.IO) {
        val currentCycleEntity = cycleDao.getCurrentCycle()
        val currentTime = System.currentTimeMillis()
        val nextMidnight = getNextIranMidnight(currentTime)
        val todayMidnight = getTodayIranMidnight(currentTime)

        if (currentCycleEntity == null ||
            currentCycleEntity.userId != userId ||
            currentTime >= currentCycleEntity.endTimeMs
        ) {
            // Cycle missing, belongs to another user, or expired: start a new cycle resetting at midnight Iran time
            val newCycleId = "CYC_" + (todayMidnight / 1000)
            val startTime = todayMidnight
            val endTime = nextMidnight

            val newCycle = CycleEntity(
                cycleId = newCycleId,
                userId = userId,
                startTimeMs = startTime,
                endTimeMs = endTime,
                completedSquares = 0
            )
            cycleDao.saveCycle(newCycle)

            // Reset all 100 squares to READY state with new cycle ID
            val freshSquares = (1..100).map { num ->
                SquareEntity(
                    squareNumber = num,
                    status = SquareStatus.READY.name,
                    completedAt = null,
                    cycleId = newCycleId
                )
            }
            squareDao.insertOrUpdateSquares(freshSquares)

            return@withContext DailyCycle(
                cycleId = newCycleId,
                startTimeMs = startTime,
                endTimeMs = endTime,
                completedSquaresCount = 0,
                totalSquares = 100
            )
        } else {
            // Cycle is active: ensure all 100 squares are populated
            val existingSquares = squareDao.getAllSquares()
            if (existingSquares.size < 100) {
                val filledSquares = (1..100).map { num ->
                    existingSquares.find { it.squareNumber == num } ?: SquareEntity(
                        squareNumber = num,
                        status = SquareStatus.READY.name,
                        completedAt = null,
                        cycleId = currentCycleEntity.cycleId
                    )
                }
                squareDao.insertOrUpdateSquares(filledSquares)
            }

            val completedCount = squareDao.getAllSquares().count { it.status == SquareStatus.COMPLETED.name }
            return@withContext DailyCycle(
                cycleId = currentCycleEntity.cycleId,
                startTimeMs = currentCycleEntity.startTimeMs,
                endTimeMs = currentCycleEntity.endTimeMs,
                completedSquaresCount = completedCount,
                totalSquares = 100
            )
        }
    }

    /**
     * Get all 100 squares for current active cycle from server API with local Room fallback
     */
    suspend fun getSquares(userId: String): List<AdSquare> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/squares"
        try {
            val reqBuilder = Request.Builder().url(url).header("x-user-id", userId).get()
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            client.newCall(reqBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val cycleObj = json.optJSONObject("cycle")
                    val squaresArray = json.optJSONArray("squares") ?: org.json.JSONArray()

                    val cycleId = cycleObj?.optString("cycleId") ?: "CYC_DEFAULT"
                    val startTime = cycleObj?.optLong("startTime") ?: System.currentTimeMillis()
                    val endTime = cycleObj?.optLong("endTime") ?: (startTime + 24 * 3600 * 1000L)

                    val cycleEntity = CycleEntity(
                        cycleId = cycleId,
                        userId = userId,
                        startTimeMs = startTime,
                        endTimeMs = endTime,
                        completedSquares = 0
                    )
                    cycleDao.saveCycle(cycleEntity)

                    val pendingLogs = adLogDao.getPendingSyncLogs(userId)
                    val pendingBySquare = pendingLogs
                        .filter { it.cycleId == cycleId }
                        .associateBy { it.squareNumber }
                    val serverCompletedPendingCleanup = mutableListOf<Int>()

                    val entities = mutableListOf<SquareEntity>()
                    val domainSquares = mutableListOf<AdSquare>()
                    for (i in 0 until squaresArray.length()) {
                        val sqObj = squaresArray.getJSONObject(i)
                        val num = sqObj.optInt("squareNumber")
                        val serverStatusStr = sqObj.optString("status", "READY")
                        val serverCompletedAt = sqObj.optLong("completedAt", 0L).takeIf { it > 0L }

                        val pendingLog = pendingBySquare[num]
                        val finalStatus: String
                        val finalCompletedAt: Long?
                        if (serverStatusStr == SquareStatus.COMPLETED.name) {
                            finalStatus = SquareStatus.COMPLETED.name
                            finalCompletedAt = serverCompletedAt
                            if (pendingLog != null) {
                                serverCompletedPendingCleanup.add(num)
                            }
                        } else if (pendingLog != null) {
                            finalStatus = SquareStatus.PENDING_SYNC.name
                            finalCompletedAt = pendingLog.timestamp
                        } else {
                            finalStatus = serverStatusStr
                            finalCompletedAt = serverCompletedAt
                        }

                        entities.add(SquareEntity(squareNumber = num, status = finalStatus, completedAt = finalCompletedAt, cycleId = cycleId))
                        domainSquares.add(
                            AdSquare(
                                squareNumber = num,
                                status = try { SquareStatus.valueOf(finalStatus) } catch (_: Exception) { SquareStatus.READY },
                                completedAt = finalCompletedAt,
                                cycleId = cycleId
                            )
                        )
                    }
                    if (serverCompletedPendingCleanup.isNotEmpty()) {
                        adLogDao.deletePendingLogsBySquare(userId, serverCompletedPendingCleanup)
                    }
                    if (entities.isNotEmpty()) {
                        squareDao.insertOrUpdateSquares(entities)
                    }
                    return@withContext domainSquares
                }
            }
        } catch (_: Exception) {
        }
        getLocalSquares(userId)
    }

    /**
     * Reads squares strictly from local Room DB with zero network calls.
     */
    suspend fun getLocalSquares(userId: String): List<AdSquare> = withContext(Dispatchers.IO) {
        val cycle = ensureActiveCycle(userId)
        val pendingBySquare = adLogDao.getPendingSyncLogs(userId)
            .filter { it.cycleId == cycle.cycleId }
            .associateBy { it.squareNumber }
        squareDao.getAllSquares().map { entity ->
            val pendingLog = pendingBySquare[entity.squareNumber]
            if (entity.status != SquareStatus.COMPLETED.name && pendingLog != null) {
                entity.toDomain().copy(
                    status = SquareStatus.PENDING_SYNC,
                    completedAt = pendingLog.timestamp
                )
            } else {
                entity.toDomain()
            }
        }
    }

    suspend fun getPendingSyncLogs(userId: String): List<AdLogEntity> = withContext(Dispatchers.IO) {
        adLogDao.getPendingSyncLogs(userId)
    }

    suspend fun getPendingSyncCount(userId: String): Int = withContext(Dispatchers.IO) {
        adLogDao.countPendingSyncLogs(userId)
    }

    /**
     * Saves a watched square locally into Room DB with ZERO network requests.
     * Returns the updated count of pending unsent squares.
     */
    suspend fun queueCompletedSquareLocally(
        userId: String,
        squareNumber: Int,
        rewardNonce: String,
        adDurationSeconds: Int
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (squareNumber !in 1..100) {
            return@withContext Result.Error("شماره مربع نامعتبر است.")
        }
        val activeCycle = ensureActiveCycle(userId)
        if (activeCycle.isExpired) {
            return@withContext Result.Error("دوره ۲۴ ساعته منقضی شده است. جدول در حال به‌روزرسانی است.")
        }
        val square = squareDao.getSquareByNumber(squareNumber)
        if (square != null &&
            (square.status == SquareStatus.COMPLETED.name || square.status == SquareStatus.PENDING_SYNC.name) &&
            square.cycleId == activeCycle.cycleId
        ) {
            val count = adLogDao.countPendingSyncLogs(userId)
            return@withContext Result.Success(count)
        }
        val alreadyRecorded = adLogDao.countRecordedForSquareInCycle(userId, squareNumber, activeCycle.cycleId)
        if (alreadyRecorded > 0) {
            squareDao.setSquareStatus(squareNumber, SquareStatus.PENDING_SYNC.name, System.currentTimeMillis())
            return@withContext Result.Success(adLogDao.countPendingSyncLogs(userId))
        }
        if (adDurationSeconds < 5) {
            return@withContext Result.Error("تبلیغ به طور کامل مشاهده نشد.")
        }

        val now = System.currentTimeMillis()
        val sessionId = "PENDING_" + UUID.randomUUID().toString().take(12)
        adLogDao.insertLog(
            AdLogEntity(
                sessionId = sessionId,
                userId = userId,
                squareNumber = squareNumber,
                cycleId = activeCycle.cycleId,
                timestamp = now,
                durationSeconds = adDurationSeconds,
                status = SquareStatus.PENDING_SYNC.name,
                token = rewardNonce
            )
        )
        squareDao.updateSquare(
            SquareEntity(
                squareNumber = squareNumber,
                status = SquareStatus.PENDING_SYNC.name,
                completedAt = now,
                cycleId = activeCycle.cycleId
            )
        )
        val pendingCount = adLogDao.countPendingSyncLogs(userId)
        Result.Success(pendingCount)
    }

    /**
     * Submits ALL locally queued squares in ONE single atomic HTTP request to reduce server load.
     * - On first manual send (!forceIgnoreMinCount && !prefs.hasCompletedFirstBatchSync), requires >= 5 squares.
     * - On subsequent sends (or midnight auto-sync), sends any count >= 1.
     */
    suspend fun submitPendingSquaresBatch(
        userId: String,
        forceIgnoreMinCount: Boolean = false
    ): Result<com.example.model.BatchAdSubmitResult> = withContext(Dispatchers.IO) {
        val pendingLogs = adLogDao.getPendingSyncLogs(userId)
        if (pendingLogs.isEmpty()) {
            return@withContext Result.Error("مربع آماده‌ای برای ارسال وجود ندارد.", 400)
        }
        val minRequired = if (!forceIgnoreMinCount && !prefs.hasCompletedFirstBatchSync) 5 else 1
        if (pendingLogs.size < minRequired) {
            val remaining = minRequired - pendingLogs.size
            return@withContext Result.Error(
                "برای اولین ارسال باید حداقل ۵ مربع مشاهده کنید ($remaining مربع دیگر باقی مانده است).",
                422
            )
        }

        val url = "${prefs.serverUrl.trimEnd('/')}/api/ads/complete-batch"
        val itemsArray = org.json.JSONArray()
        pendingLogs.forEach { log ->
            itemsArray.put(
                JSONObject().apply {
                    put("squareNumber", log.squareNumber)
                    put("rewardNonce", log.token)
                    put("adDurationSeconds", log.durationSeconds)
                    put("completedAt", log.timestamp)
                }
            )
        }
        val payload = JSONObject().apply {
            put("userId", userId)
            put("items", itemsArray)
        }

        var lastErrorMsg = "خطا در ارتباط با سرور برای ارسال امتیازها"
        var lastErrorCode = -1

        for (attempt in 1..2) {
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("x-user-id", userId)
                    .header("Content-Type", "application/json")
                if (prefs.authToken.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                    reqBuilder.header("x-auth-token", prefs.authToken)
                }
                val request = reqBuilder
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val json = JSONObject(body)
                        val newScore = json.optInt("newTotalScore", prefs.totalScore)
                        val acceptedCount = json.optInt("acceptedCount", 0)
                        val awardedPoints = json.optInt("awardedPoints", acceptedCount)
                        val skippedArr = json.optJSONArray("skippedSquares")
                        val acceptedArr = json.optJSONArray("acceptedSquares")
                        val now = System.currentTimeMillis()

                        val allHandledSquares = mutableListOf<Int>()
                        if (acceptedArr != null) {
                            for (i in 0 until acceptedArr.length()) allHandledSquares.add(acceptedArr.optInt(i))
                        }
                        if (skippedArr != null) {
                            for (i in 0 until skippedArr.length()) allHandledSquares.add(skippedArr.optInt(i))
                        }
                        if (allHandledSquares.isEmpty()) {
                            allHandledSquares.addAll(pendingLogs.map { it.squareNumber })
                        }

                        allHandledSquares.distinct().forEach { sqNum ->
                            squareDao.setSquareStatus(sqNum, SquareStatus.COMPLETED.name, now)
                        }
                        adLogDao.markAllPendingLogsCompleted(userId)

                        userDao.updateScore(userId, newScore)
                        prefs.totalScore = newScore

                        if (!forceIgnoreMinCount || pendingLogs.size >= 5) {
                            prefs.hasCompletedFirstBatchSync = true
                        }

                        val defaultMsg = if (acceptedCount > 0) {
                            "$acceptedCount مربع با موفقیت ارسال شد و $awardedPoints امتیاز ثبت گردید."
                        } else {
                            "همه مربع‌های انتخابی قبلاً ثبت شده بودند."
                        }

                        return@withContext Result.Success(
                            com.example.model.BatchAdSubmitResult(
                                acceptedCount = acceptedCount,
                                skippedCount = skippedArr?.length() ?: 0,
                                awardedPoints = awardedPoints,
                                newTotalScore = newScore,
                                message = json.optString("message", defaultMsg).ifBlank { defaultMsg }
                            )
                        )
                    } else {
                        val errJson = try { JSONObject(body) } catch (_: Exception) { null }
                        val msg = errJson?.optString("error")?.ifBlank { null }
                            ?: "خطا در ارسال دسته‌ای مربع‌ها (کد ${response.code})"
                        lastErrorMsg = msg
                        lastErrorCode = response.code
                        if (response.code in 400..499) {
                            return@withContext Result.Error(msg, response.code)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("BackendRepository", "Attempt $attempt to submit batch failed: ${e.message}")
                val classified = classifyNetworkException(e)
                lastErrorMsg = "${classified.category.titlePersian}: ${classified.userFacingMessage}"
                lastErrorCode = -1
                if (attempt < 2) {
                    kotlinx.coroutines.delay(1500L)
                }
            }
        }
        return@withContext Result.Error(lastErrorMsg, lastErrorCode)
    }

    suspend fun instantUnlockSquare(userId: String, squareNumber: Int): Result<JSONObject> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/squares/instant-unlock"
        val payload = JSONObject().apply {
            put("squareNumber", squareNumber)
        }
        try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("x-user-id", userId)
                .header("Content-Type", "application/json")
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            val request = reqBuilder.post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    Result.Success(JSONObject(body))
                } else {
                    val errJson = try { JSONObject(body) } catch (_: Exception) { null }
                    Result.Error(errJson?.optString("error") ?: "خطا در بازگشایی آنی مربع")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در ارتباط با سرور: ${e.message}")
        }
    }

    /**
     * ATOMIC POINT AWARD & ANTI-CHEAT VERIFICATION:
     * - Validates square number (1..100)
     * - Checks if 24h cycle is still active
     * - Verifies idempotency: square not already completed in this cycle
     * - Verifies reward nonce from Tapsell Plus SDK
     * - Increments user score atomically
     * - Marks square as COMPLETED and locks it
     * - Logs immutable ad session record
     */
    suspend fun completeAdAndAwardPoint(
        userId: String,
        squareNumber: Int,
        rewardNonce: String,
        adDurationSeconds: Int
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (squareNumber !in 1..100) {
            return@withContext Result.Error("شماره مربع نامعتبر است.")
        }

        val activeCycle = ensureActiveCycle(userId)
        if (activeCycle.isExpired) {
            return@withContext Result.Error("دوره ۲۴ ساعته منقضی شده است. جدول در حال به‌روزرسانی است.")
        }

        val square = squareDao.getSquareByNumber(squareNumber)
        if (square != null && square.status == SquareStatus.COMPLETED.name && square.cycleId == activeCycle.cycleId) {
            return@withContext Result.Error("شما قبلاً در این دوره امتیاز این مربع را دریافت کرده‌اید.")
        }

        // Anti-fraud: Verify minimum watch time requirement (rewarded video standard)
        if (adDurationSeconds < 5) {
            return@withContext Result.Error("تبلیغ به طور کامل مشاهده نشد.")
        }

        // Send point registration to Backend API with authenticated headers and safe retry
        val url = "${prefs.serverUrl.trimEnd('/')}/api/ads/complete"
        val payload = JSONObject().apply {
            put("userId", userId)
            put("squareNumber", squareNumber)
            put("rewardNonce", rewardNonce)
            put("adDurationSeconds", adDurationSeconds)
        }

        var lastErrorMsg = "خطا در ارتباط با سرور برای ثبت امتیاز تبلیغ"
        var lastErrorCode = -1

        for (attempt in 1..3) {
            try {
                val requestBuilder = Request.Builder()
                    .url(url)
                    .header("x-user-id", userId)
                    .header("Content-Type", "application/json")
                if (prefs.authToken.isNotBlank()) {
                    requestBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                    requestBuilder.header("x-auth-token", prefs.authToken)
                }
                val request = requestBuilder
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val json = JSONObject(body)
                        val newScore = json.optInt("newTotalScore", prefs.totalScore + 1)
                        val now = System.currentTimeMillis()
                        val sessionId = "ADS_" + UUID.randomUUID().toString().take(12)

                        // 1. Mark square as completed and lock it
                        squareDao.setSquareStatus(squareNumber, SquareStatus.COMPLETED.name, now)

                        // 2. Increment score
                        userDao.updateScore(userId, newScore)
                        prefs.totalScore = newScore

                        // 3. Log audit ad session locally
                        adLogDao.insertLog(
                            AdLogEntity(
                                sessionId = sessionId,
                                userId = userId,
                                squareNumber = squareNumber,
                                cycleId = activeCycle.cycleId,
                                timestamp = now,
                                durationSeconds = adDurationSeconds,
                                status = "COMPLETED",
                                token = rewardNonce
                            )
                        )

                        return@withContext Result.Success(newScore)
                    } else {
                        val errJson = try { JSONObject(body) } catch (e: Exception) { null }
                        val msg = errJson?.optString("error")?.ifBlank { null } ?: "خطا در تایید تبلیغ توسط سرور (کد ${response.code})"
                        lastErrorMsg = msg
                        lastErrorCode = response.code
                        if (response.code == 409 && (msg.contains("قبلاً") || msg.contains("completed"))) {
                            val now = System.currentTimeMillis()
                            squareDao.setSquareStatus(squareNumber, SquareStatus.COMPLETED.name, now)
                            return@withContext Result.Success(prefs.totalScore)
                        }
                        if (response.code in 400..499) {
                            return@withContext Result.Error(msg, response.code)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("BackendRepository", "Attempt $attempt to complete ad failed: ${e.message}")
                val classified = classifyNetworkException(e)
                lastErrorMsg = "${classified.category.titlePersian}: ${classified.userFacingMessage}"
                lastErrorCode = -1
                if (attempt < 3) {
                    kotlinx.coroutines.delay(2000L * attempt)
                }
            }
        }

        return@withContext Result.Error(lastErrorMsg, lastErrorCode)
    }

    /**
     * Mark square status (e.g. LOADING, PLAYING, FAILED)
     */
    suspend fun updateSquareStatus(squareNumber: Int, status: SquareStatus) = withContext(Dispatchers.IO) {
        squareDao.setSquareStatus(squareNumber, status.name, null)
    }

    /**
     * Fetch public competition leaderboard from server.
     * Endpoint: GET /api/leaderboard
     * Only public rank, full display name, and total score are returned.
     * Returns Result.Success or Result.Error with distinct HTTP error code or network error code.
     */
    suspend fun fetchLeaderboard(currentUserId: String): Result<List<LeaderboardEntry>> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/leaderboard"
        try {
            val reqBuilder = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache, no-store")
                .header("Pragma", "no-cache")
                .header("x-user-id", currentUserId)
                .get()
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            val request = reqBuilder.build()

            client.newCall(request).execute().use { response ->
                val code = response.code
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val array = json.optJSONArray("leaderboard")
                    val rawList = mutableListOf<LeaderboardEntry>()
                    if (array != null) {
                        for (i in 0 until array.length()) {
                            val item = array.getJSONObject(i)
                            val itemUserId = item.optString("userId").trim()
                            rawList.add(
                                LeaderboardEntry(
                                    rank = item.optInt("rank", i + 1),
                                    userId = itemUserId,
                                    displayName = item.optString("displayName", "کاربر مسابقه"),
                                    totalScore = item.optInt("totalScore", 0),
                                    isCurrentUser = item.optBoolean(
                                        "isCurrentUser",
                                        itemUserId.isNotEmpty() && itemUserId == currentUserId
                                    ),
                                    adsCompletedToday = 0
                                )
                            )
                        }
                    }
                    // Deduplicate strictly by non-blank userId so one account never appears twice,
                    // without collapsing distinct users when the server omits userId for privacy.
                    val seenUserIds = mutableSetOf<String>()
                    val list = mutableListOf<LeaderboardEntry>()
                    for (entry in rawList.sortedWith(compareByDescending<LeaderboardEntry> { it.totalScore }.thenBy { it.rank })) {
                        if (entry.userId.isNotEmpty() && !seenUserIds.add(entry.userId)) {
                            continue
                        }
                        list.add(entry.copy(rank = list.size + 1))
                    }
                    Result.Success(list)
                } else {
                    val errJson = try { JSONObject(body) } catch (_: Exception) { null }
                    val serverMsg = errJson?.optString("error")?.ifBlank { null }
                        ?: errJson?.optString("message")?.ifBlank { null }
                    Result.Error(
                        serverMsg ?: "خطا در دریافت جدول رتبه‌بندی از سرور (کد $code)",
                        code
                    )
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}", -1)
        }
    }

    /**
     * Get real-time Leaderboard from server without fake fallback data
     */
    suspend fun getLeaderboard(currentUserId: String): List<LeaderboardEntry> = withContext(Dispatchers.IO) {
        when (val res = fetchLeaderboard(currentUserId)) {
            is Result.Success -> res.data
            is Result.Error -> emptyList()
        }
    }

    /**
     * Get real prizes and terms
     */
    fun getPrizes(): List<Prize> {
        return listOf(
            Prize(
                id = "PRZ_1",
                rankRequired = "رتبه اول",
                title = "گوشی هوشمند سامسونگ Galaxy A55",
                description = "جایزه ویژه برترین شرکت‌کننده دوره با بالاترین امتیاز ثبت‌شده و مشاهده منظم تبلیغات روزانه",
                prizeValue = "۲۵,۰۰۰,۰۰۰ تومان",
                drawDatePersian = "جمعه آخر هر ماه",
                minPointsToQualify = 100,
                iconName = "trophy_gold"
            ),
            Prize(
                id = "PRZ_2",
                rankRequired = "رتبه دوم",
                title = "ساعت هوشمند Galaxy Watch 6",
                description = "اهدا به کاربر رتبه دوم با بیشترین تعداد مربع‌های تکمیل شده و امتیاز پاک",
                prizeValue = "۱۲,۰۰۰,۰۰۰ تومان",
                drawDatePersian = "جمعه آخر هر ماه",
                minPointsToQualify = 80,
                iconName = "trophy_silver"
            ),
            Prize(
                id = "PRZ_3",
                rankRequired = "رتبه سوم",
                title = "هدفون بی‌سیم نویز کنسلینگ Anker",
                description = "اهدا به نفر سوم جدول رتبه‌بندی رقابت ماهانه",
                prizeValue = "۵,۰۰۰,۰۰۰ تومان",
                drawDatePersian = "جمعه آخر هر ماه",
                minPointsToQualify = 60,
                iconName = "trophy_bronze"
            ),
            Prize(
                id = "PRZ_4",
                rankRequired = "قرعه‌کشی همگانی",
                title = "۵۰ کارت هدیه ۵۰۰ هزار تومانی",
                description = "قرعه‌کشی عادلانه بین تمام کاربرانی که حداقل یک دوره ۱۰۰ مربعی را کامل کرده باشند",
                prizeValue = "۲۵,۰۰۰,۰۰۰ تومان مجموعاً",
                drawDatePersian = "پانزدهم هر ماه",
                minPointsToQualify = 100,
                iconName = "gift"
            )
        )
    }

    /**
     * Force reset cycle for testing and admin inspection
     */
    suspend fun forceResetCycle(userId: String): DailyCycle = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val newCycleId = "CYC_" + (now / 1000)
        val startTime = now
        val endTime = startTime + CYCLE_DURATION_MS

        val newCycle = CycleEntity(
            cycleId = newCycleId,
            userId = userId,
            startTimeMs = startTime,
            endTimeMs = endTime,
            completedSquares = 0
        )
        cycleDao.saveCycle(newCycle)
        squareDao.resetAllSquares(newCycleId)

        DailyCycle(
            cycleId = newCycleId,
            startTimeMs = startTime,
            endTimeMs = endTime,
            completedSquaresCount = 0,
            totalSquares = 100
        )
    }

    suspend fun getPanels(): Result<org.json.JSONArray> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/panels"
        try {
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val panels = json.optJSONArray("panels") ?: org.json.JSONArray()
                    Result.Success(panels)
                } else {
                    Result.Error("خطا در دریافت اطلاعات پنل‌ها از سرور")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در دریافت پنل‌ها: ${e.message}")
        }
    }

    suspend fun getMyMembership(userId: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/panels/me?userId=$userId"
        try {
            val reqBuilder = Request.Builder().url(url).header("x-user-id", userId).get()
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            val request = reqBuilder.build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    Result.Success(json)
                } else {
                    Result.Error("خطا در دریافت وضعیت پنل کاربر", response.code)
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در دریافت وضعیت پنل: ${e.message}")
        }
    }

    suspend fun verifyPurchase(
        userId: String,
        productId: String,
        purchaseToken: String,
        orderId: String? = null,
        packageName: String? = null,
        purchaseData: String,
        signature: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (purchaseToken.isBlank() || purchaseData.isBlank() || signature.isBlank()) {
            return@withContext Result.Error("اطلاعات و امضای دیجیتال خرید مایکت نامعتبر یا ناقص است.")
        }
        val url = "${prefs.serverUrl.trimEnd('/')}/api/purchases/verify"
        val payload = JSONObject().apply {
            put("userId", userId)
            put("productId", productId)
            put("purchaseToken", purchaseToken)
            if (!orderId.isNullOrBlank()) put("orderId", orderId)
            if (!packageName.isNullOrBlank()) put("packageName", packageName)
            put("purchaseData", purchaseData)
            put("signature", signature)
        }
        try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("x-user-id", userId)
                .header("Content-Type", "application/json")
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            val request = reqBuilder
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    persistVerifiedPurchaseFromJson(
                        json = json,
                        fallbackUserId = userId,
                        fallbackProductId = productId,
                        fallbackOrderId = orderId
                    )
                    Result.Success(json)
                } else {
                    val errJson = try { JSONObject(body) } catch (e: Exception) { null }
                    Result.Error(errJson?.optString("error") ?: "خطا در تایید خرید از سرور", response.code)
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در تایید خرید: ${e.message}")
        }
    }

    suspend fun getCurrentCompetition(userId: String?): Result<Pair<com.example.model.CompetitionInfo, Int>> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/competition/current"
        try {
            val reqBuilder = Request.Builder().url(url).get()
            if (!userId.isNullOrBlank()) {
                reqBuilder.header("x-user-id", userId)
            }
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            client.newCall(reqBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val compObj = json.optJSONObject("competition")
                    if (compObj != null) {
                        val comp = com.example.model.CompetitionInfo(
                            id = compObj.optString("id", "COMP_1"),
                            competitionNumber = compObj.optInt("competitionNumber", 1),
                            title = compObj.optString("title", "مسابقه شماره ۱"),
                            status = compObj.optString("status", "ACTIVE"),
                            startedAtMs = compObj.optLong("startedAt", System.currentTimeMillis()),
                            endedAtMs = if (compObj.has("endedAt") && !compObj.isNull("endedAt")) compObj.optLong("endedAt") else null,
                            totalParticipants = compObj.optInt("totalParticipants", 0),
                            totalScore = compObj.optInt("totalScore", 0)
                        )
                        val userScore = json.optInt("userScore", 0)
                        Result.Success(Pair(comp, userScore))
                    } else {
                        Result.Error("اطلاعات مسابقه در پاسخ سرور یافت نشد.")
                    }
                } else {
                    Result.Error("سرور در دریافت وضعیت مسابقه پاسخ ناموفق ارسال کرد (کد ${response.code}).")
                }
            }
        } catch (e: Exception) {
            Result.Error("عدم برقراری ارتباط با سرور جهت دریافت وضعیت مسابقه: ${e.message}")
        }
    }

    suspend fun getActiveAnnouncement(): Result<com.example.model.HomeAnnouncement?> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/announcement/active"
        try {
            val request = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache, no-store")
                .header("Pragma", "no-cache")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val annObj = json.optJSONObject("announcement")
                    if (annObj != null) {
                        val announcement = com.example.model.HomeAnnouncement(
                            id = annObj.optString("id"),
                            title = annObj.optString("title"),
                            content = annObj.optString("content"),
                            type = annObj.optString("type", "ANNOUNCEMENT"),
                            isActive = annObj.optBoolean("isActive", true),
                            competitionId = annObj.optString("competitionId").takeIf { it.isNotBlank() },
                            competitionTitle = annObj.optString("competitionTitle").takeIf { it.isNotBlank() },
                            startsAtMs = if (annObj.has("startsAt") && !annObj.isNull("startsAt")) annObj.optLong("startsAt") else null,
                            endsAtMs = if (annObj.has("endsAt") && !annObj.isNull("endsAt")) annObj.optLong("endsAt") else null,
                            createdAtMs = annObj.optLong("createdAt", System.currentTimeMillis()),
                            updatedAtMs = annObj.optLong("updatedAt", System.currentTimeMillis()),
                            bgColor = annObj.optString("bgColor", "#10B981").ifBlank { "#10B981" },
                            textColor = annObj.optString("textColor", "#FFFFFF").ifBlank { "#FFFFFF" },
                            isMarquee = annObj.optBoolean("isMarquee", true)
                        )
                        prefs.cachedAnnouncementJson = annObj.toString()
                        Result.Success(announcement)
                    } else {
                        prefs.cachedAnnouncementJson = ""
                        Result.Success(null)
                    }
                } else {
                    val cached = parseCachedAnnouncement()
                    if (cached != null) {
                        Result.Success(cached)
                    } else {
                        Result.Error("سرور در دریافت پیام صفحه اصلی کد ${response.code} ارسال کرد.")
                    }
                }
            }
        } catch (e: Exception) {
            val cached = parseCachedAnnouncement()
            if (cached != null) {
                Result.Success(cached)
            } else {
                Result.Error("خطای ارتباط با سرور در دریافت اطلاعیه: ${e.message}")
            }
        }
    }

    fun parseCachedAnnouncement(): com.example.model.HomeAnnouncement? {
        val raw = prefs.cachedAnnouncementJson
        if (raw.isBlank()) return null
        return try {
            val annObj = JSONObject(raw)
            com.example.model.HomeAnnouncement(
                id = annObj.optString("id"),
                title = annObj.optString("title"),
                content = annObj.optString("content"),
                type = annObj.optString("type", "ANNOUNCEMENT"),
                isActive = annObj.optBoolean("isActive", true),
                competitionId = annObj.optString("competitionId").takeIf { it.isNotBlank() },
                competitionTitle = annObj.optString("competitionTitle").takeIf { it.isNotBlank() },
                startsAtMs = if (annObj.has("startsAt") && !annObj.isNull("startsAt")) annObj.optLong("startsAt") else null,
                endsAtMs = if (annObj.has("endsAt") && !annObj.isNull("endsAt")) annObj.optLong("endsAt") else null,
                createdAtMs = annObj.optLong("createdAt", System.currentTimeMillis()),
                updatedAtMs = annObj.optLong("updatedAt", System.currentTimeMillis()),
                bgColor = annObj.optString("bgColor", "#10B981").ifBlank { "#10B981" },
                textColor = annObj.optString("textColor", "#FFFFFF").ifBlank { "#FFFFFF" },
                isMarquee = annObj.optBoolean("isMarquee", true)
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Fetch the Irancell login notification config from the app public API.
     */
    suspend fun fetchLoginNotificationConfig(): Result<com.example.model.LoginNotificationConfig> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/app/login-notification"
        Log.d("BackendRepository", "Fetching login notification from: $url")
        try {
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                Log.d("BackendRepository", "Response code: ${response.code}, Body: $body")
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val settingsObj = json.optJSONObject("data") ?: json.optJSONObject("settings")
                    if (settingsObj != null) {
                        val config = com.example.model.LoginNotificationConfig(
                            id = settingsObj.optString("id", "default"),
                            isVisible = settingsObj.optBoolean("is_visible", true),
                            badgeText = settingsObj.optString("badge_text", "سرویس اختصاصی مشترکین ایرانسل"),
                            badgeIcon = settingsObj.optString("badge_icon", "verified"),
                            mainTitle = settingsObj.optString("main_title", "سامانه منحصرأ ویژه مشترکان ارجمند ایرانسل"),
                            mainDescription = settingsObj.optString("main_description", ""),
                            warningIsVisible = settingsObj.optBoolean("warning_is_visible", true),
                            warningTitle = settingsObj.optString("warning_title", "شرط الزامی: ورود با «اینترنت دیتای ایرانسل»"),
                            warningDescription = settingsObj.optString("warning_description", ""),
                            warningIcon = settingsObj.optString("warning_icon", "signal_cellular_alt"),
                            updatedAt = settingsObj.optLong("updated_at", System.currentTimeMillis())
                        )
                        prefs.cachedLoginNotificationJson = settingsObj.toString()
                        Result.Success(config)
                    } else {
                        Log.w("BackendRepository", "Settings object not found in response, using cached or default")
                        val fallback = parseCachedLoginNotification() ?: com.example.model.LoginNotificationConfig()
                        Result.Success(fallback)
                    }
                } else {
                    Log.w("BackendRepository", "Login notification server response code: ${response.code}, using cached or default")
                    val fallback = parseCachedLoginNotification() ?: com.example.model.LoginNotificationConfig()
                    Result.Success(fallback)
                }
            }
        } catch (e: Exception) {
            Log.w("BackendRepository", "Login notification notice: ${e.message}, using cached or default")
            val fallback = parseCachedLoginNotification() ?: com.example.model.LoginNotificationConfig()
            Result.Success(fallback)
        }
    }

    fun parseCachedLoginNotification(): com.example.model.LoginNotificationConfig? {
        val raw = prefs.cachedLoginNotificationJson
        if (raw.isBlank()) return null
        return try {
            val settingsObj = JSONObject(raw)
            com.example.model.LoginNotificationConfig(
                id = settingsObj.optString("id", "default"),
                isVisible = settingsObj.optBoolean("is_visible", true),
                badgeText = settingsObj.optString("badge_text", "سرویس اختصاصی مشترکین ایرانسل"),
                badgeIcon = settingsObj.optString("badge_icon", "verified"),
                mainTitle = settingsObj.optString("main_title", "سامانه منحصرأ ویژه مشترکان ارجمند ایرانسل"),
                mainDescription = settingsObj.optString("main_description", ""),
                warningIsVisible = settingsObj.optBoolean("warning_is_visible", true),
                warningTitle = settingsObj.optString("warning_title", "شرط الزامی: ورود با «اینترنت دیتای ایرانسل»"),
                warningDescription = settingsObj.optString("warning_description", ""),
                warningIcon = settingsObj.optString("warning_icon", "signal_cellular_alt"),
                updatedAt = settingsObj.optLong("updated_at", System.currentTimeMillis())
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Create a new support ticket via POST /api/support/tickets
     */
    suspend fun createSupportTicket(
        subject: String,
        category: String,
        message: String
    ): Result<com.example.model.SupportTicket> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/support/tickets"
        val payload = JSONObject().apply {
            put("subject", subject.trim())
            put("category", category.trim())
            put("message", message.trim())
        }

        try {
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer ${prefs.authToken}")
                .header("x-auth-token", prefs.authToken)
                .header("x-user-id", prefs.userId)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val tObj = json.optJSONObject("ticket")
                        ?: return@withContext Result.Error("پاسخ نامعتبر از سرور")
                    val ticket = com.example.model.SupportTicket(
                        id = tObj.optString("id"),
                        trackingCode = tObj.optString("trackingCode"),
                        subject = tObj.optString("subject"),
                        category = tObj.optString("category", "OTHER"),
                        status = tObj.optString("status", "NEW"),
                        createdAtMs = tObj.optLong("createdAt", System.currentTimeMillis()),
                        updatedAtMs = tObj.optLong("updatedAt", System.currentTimeMillis()),
                        lastMessageAtMs = tObj.optLong("updatedAt", System.currentTimeMillis()),
                        lastMessage = tObj.optString("lastMessage", message),
                        lastSenderType = tObj.optString("lastSenderType", "USER")
                    )
                    Result.Success(ticket)
                } else {
                    val err = try { JSONObject(body).optString("error") } catch (e: Exception) { null }
                    Result.Error(err ?: "خطا در ثبت درخواست پشتیبانی (کد ${response.code})")
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}")
        }
    }

    /**
     * Fetch user's support tickets via GET /api/support/tickets
     */
    suspend fun getUserSupportTickets(): Result<List<com.example.model.SupportTicket>> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/support/tickets"

        try {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${prefs.authToken}")
                .header("x-auth-token", prefs.authToken)
                .header("x-user-id", prefs.userId)
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val arr = json.optJSONArray("tickets") ?: org.json.JSONArray()
                    val list = mutableListOf<com.example.model.SupportTicket>()
                    for (i in 0 until arr.length()) {
                        val tObj = arr.getJSONObject(i)
                        list.add(
                            com.example.model.SupportTicket(
                                id = tObj.optString("id"),
                                trackingCode = tObj.optString("trackingCode"),
                                subject = tObj.optString("subject"),
                                category = tObj.optString("category", "OTHER"),
                                status = tObj.optString("status", "NEW"),
                                createdAtMs = tObj.optLong("createdAtMs", System.currentTimeMillis()),
                                updatedAtMs = tObj.optLong("updatedAtMs", System.currentTimeMillis()),
                                lastMessageAtMs = tObj.optLong("lastMessageAtMs", System.currentTimeMillis()),
                                lastMessage = tObj.optString("lastMessage"),
                                lastSenderType = tObj.optString("lastSenderType", "USER")
                            )
                        )
                    }
                    Result.Success(list)
                } else {
                    val err = try { JSONObject(body).optString("error") } catch (e: Exception) { null }
                    Result.Error(err ?: "خطا در دریافت لیست تیکت‌ها (کد ${response.code})")
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}")
        }
    }

    /**
     * Get ticket details and conversation thread via GET /api/support/tickets/:id
     */
    suspend fun getTicketDetails(ticketId: String): Result<Pair<com.example.model.SupportTicket, List<com.example.model.SupportMessage>>> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/support/tickets/$ticketId"

        try {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${prefs.authToken}")
                .header("x-auth-token", prefs.authToken)
                .header("x-user-id", prefs.userId)
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val tObj = json.optJSONObject("ticket")
                        ?: return@withContext Result.Error("اطلاعات تیکت در پاسخ سرور یافت نشد.")
                    val ticket = com.example.model.SupportTicket(
                        id = tObj.optString("id"),
                        trackingCode = tObj.optString("trackingCode"),
                        subject = tObj.optString("subject"),
                        category = tObj.optString("category", "OTHER"),
                        status = tObj.optString("status", "NEW"),
                        createdAtMs = tObj.optLong("createdAtMs", System.currentTimeMillis()),
                        updatedAtMs = tObj.optLong("updatedAtMs", System.currentTimeMillis()),
                        lastMessageAtMs = tObj.optLong("lastMessageAtMs", System.currentTimeMillis())
                    )

                    val mArr = json.optJSONArray("messages") ?: org.json.JSONArray()
                    val messages = mutableListOf<com.example.model.SupportMessage>()
                    for (i in 0 until mArr.length()) {
                        val mObj = mArr.getJSONObject(i)
                        messages.add(
                            com.example.model.SupportMessage(
                                id = mObj.optString("id"),
                                ticketId = mObj.optString("ticketId"),
                                senderType = mObj.optString("senderType", "USER"),
                                senderId = mObj.optString("senderId"),
                                senderName = mObj.optString("senderName"),
                                messageText = mObj.optString("messageText"),
                                createdAtMs = mObj.optLong("createdAtMs", System.currentTimeMillis())
                            )
                        )
                    }
                    Result.Success(Pair(ticket, messages))
                } else {
                    val err = try { JSONObject(body).optString("error") } catch (e: Exception) { null }
                    Result.Error(err ?: "خطا در دریافت پیام‌های تیکت (کد ${response.code})")
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}")
        }
    }

    /**
     * Send user message in an existing ticket via POST /api/support/tickets/:id/messages
     */
    suspend fun sendTicketMessage(ticketId: String, message: String): Result<com.example.model.SupportMessage> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/support/tickets/$ticketId/messages"
        val payload = JSONObject().apply {
            put("message", message.trim())
        }

        try {
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer ${prefs.authToken}")
                .header("x-auth-token", prefs.authToken)
                .header("x-user-id", prefs.userId)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val mObj = json.optJSONObject("message")
                        ?: return@withContext Result.Error("پاسخ نامعتبر از سرور")
                    val newMsg = com.example.model.SupportMessage(
                        id = mObj.optString("id"),
                        ticketId = mObj.optString("ticketId"),
                        senderType = mObj.optString("senderType", "USER"),
                        senderId = mObj.optString("senderId"),
                        senderName = mObj.optString("senderName"),
                        messageText = mObj.optString("messageText"),
                        createdAtMs = mObj.optLong("createdAtMs", System.currentTimeMillis())
                    )
                    Result.Success(newMsg)
                } else {
                    val err = try { JSONObject(body).optString("error") } catch (e: Exception) { null }
                    Result.Error(err ?: "خطا در ارسال پیام (کد ${response.code})")
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}")
        }
    }

    suspend fun updateNotificationPreference(userId: String, enabled: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/user/settings/notifications"
        val payload = JSONObject().apply {
            put("enabled", enabled)
        }
        try {
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer ${prefs.authToken}")
                .header("x-auth-token", prefs.authToken)
                .header("x-user-id", userId)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    Result.Success(enabled)
                } else {
                    Result.Error("خطا در به‌روزرسانی تنظیمات اعلان از سرور")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه: ${e.message}")
        }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    // ==============================================================
    // Independent Rewards Service Integration
    // ==============================================================

    private val baseApiUrl: String
        get() {
            val base = ApiConfig.normalizeBaseUrl(prefs.serverUrl)
            return "$base/api"
        }

    suspend fun fetchRewardCategories(): Result<List<com.example.model.RewardCategoryItem>> = withContext(Dispatchers.IO) {
        val url = "$baseApiUrl/rewards/categories"
        try {
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val arr = json.optJSONArray("categories") ?: org.json.JSONArray()
                    val list = mutableListOf<com.example.model.RewardCategoryItem>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        list.add(
                            com.example.model.RewardCategoryItem(
                                id = obj.optString("id"),
                                name = obj.optString("name"),
                                slug = obj.optString("slug"),
                                icon = obj.optString("icon", "gift"),
                                sortOrder = obj.optInt("sort_order", 0),
                                isActive = obj.optBoolean("is_active", true)
                            )
                        )
                    }
                    Result.Success(list)
                } else {
                    Result.Error("خطا در دریافت دسته‌بندی جوایز از سرور (کد ${response.code})", response.code)
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}")
        }
    }

    suspend fun fetchRewardAppearance(): Result<com.example.model.RewardAppearanceConfig> = withContext(Dispatchers.IO) {
        val url = "$baseApiUrl/rewards/appearance"
        try {
            val request = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache, no-store")
                .header("Pragma", "no-cache")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val obj = json.optJSONObject("appearance") ?: JSONObject()
                    val activeSecObj = obj.optJSONObject("active_sections")
                    val isActive = activeSecObj?.optBoolean("isActive", true)
                        ?: obj.optBoolean("is_active", true)

                    val rawUrl = obj.optString("hero_banner_url", "")
                    val resolvedUrl = ApiConfig.resolveBackendAssetUrl(
                        rawUrl = rawUrl,
                        baseUrl = baseApiUrl.substringBeforeLast("/api")
                    )

                    val heroTitle = obj.optString("hero_title", "").ifBlank { "جایزه ویژه دوره جاری" }
                    val config = com.example.model.RewardAppearanceConfig(
                        id = obj.optString("id", "default"),
                        heroTitle = heroTitle,
                        heroSubtitle = obj.optString("hero_subtitle", ""),
                        heroBannerUrl = resolvedUrl,
                        primaryColor = obj.optString("primary_color", "#10B981"),
                        termsText = obj.optString("terms_text", ""),
                        isActive = isActive
                    )
                    prefs.cachedRewardCaption = heroTitle
                    Result.Success(config)
                } else {
                    val errJson = try { JSONObject(body) } catch (_: Exception) { null }
                    val serverMsg = errJson?.optString("message")?.ifBlank { null }
                        ?: errJson?.optString("error")?.ifBlank { null }
                    Result.Error(
                        serverMsg ?: "خطا در دریافت بنر جایزه از سرور (کد ${response.code})",
                        response.code
                    )
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}", -1)
        }
    }

    fun getCachedRewardAppearance(): com.example.model.RewardAppearanceConfig {
        val cachedTitle = prefs.cachedRewardCaption.ifBlank { "جایزه ویژه دوره جاری" }
        return com.example.model.RewardAppearanceConfig(heroTitle = cachedTitle)
    }

    suspend fun updateRewardAppearance(
        heroTitle: String,
        heroSubtitle: String,
        heroBannerUrl: String,
        isActive: Boolean,
        termsText: String = "",
        adminKey: String = ""
    ): Result<com.example.model.RewardAppearanceConfig> = withContext(Dispatchers.IO) {
        val url = "$baseApiUrl/rewards/admin/appearance"
        val payload = JSONObject().apply {
            put("hero_title", heroTitle.trim())
            put("hero_subtitle", heroSubtitle.trim())
            put("hero_banner_url", heroBannerUrl.trim())
            put("active_sections", JSONObject().put("isActive", isActive))
            put("is_active", isActive)
            put("terms_text", termsText.trim())
        }

        try {
            val requestBuilder = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
            if (adminKey.isNotBlank()) {
                requestBuilder.header("x-admin-key", adminKey)
                requestBuilder.header("Authorization", "Bearer $adminKey")
            }
            val request = requestBuilder
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val obj = json.optJSONObject("appearance") ?: JSONObject()
                    val config = com.example.model.RewardAppearanceConfig(
                        id = obj.optString("id", "default"),
                        heroTitle = obj.optString("hero_title", heroTitle),
                        heroSubtitle = obj.optString("hero_subtitle", heroSubtitle),
                        heroBannerUrl = obj.optString("hero_banner_url", heroBannerUrl),
                        primaryColor = obj.optString("primary_color", "#10B981"),
                        termsText = obj.optString("terms_text", termsText),
                        isActive = isActive
                    )
                    Result.Success(config)
                } else {
                    val err = try { JSONObject(body).optString("message") } catch (e: Exception) { null }
                    Result.Error(err ?: "خطا در بروزرسانی بنر هدیه (کد ${response.code})")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطا در ارتباط با سرور: ${e.message}")
        }
    }

    suspend fun fetchRewards(
        categorySlug: String? = null,
        featuredOnly: Boolean = false,
        searchQuery: String? = null
    ): Result<List<com.example.model.RewardItem>> = withContext(Dispatchers.IO) {
        val builder = android.net.Uri.parse("$baseApiUrl/rewards").buildUpon()
        if (!categorySlug.isNullOrEmpty()) builder.appendQueryParameter("category", categorySlug)
        if (featuredOnly) builder.appendQueryParameter("featured", "true")
        if (!searchQuery.isNullOrBlank()) builder.appendQueryParameter("search", searchQuery)

        try {
            val request = Request.Builder().url(builder.build().toString()).get().build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val arr = json.optJSONArray("rewards") ?: org.json.JSONArray()
                    val list = mutableListOf<com.example.model.RewardItem>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        list.add(
                            com.example.model.RewardItem(
                                id = obj.optString("id"),
                                title = obj.optString("title"),
                                description = obj.optString("description", ""),
                                categoryId = obj.optString("category_id", null),
                                categoryName = obj.optString("category_name", null),
                                costPoints = obj.optInt("cost_points", 0),
                                stockQuantity = obj.optInt("stock_quantity", 0),
                                imageUrl = ApiConfig.resolveBackendAssetUrl(
                                    obj.optString("image_url", ""),
                                    baseApiUrl.substringBeforeLast("/api")
                                ),
                                isFeatured = obj.optBoolean("is_featured", false),
                                isActive = obj.optBoolean("is_active", true),
                                sortOrder = obj.optInt("sort_order", 0)
                            )
                        )
                    }
                    Result.Success(list)
                } else {
                    Result.Error("خطا در دریافت فهرست جوایز از سرور (کد ${response.code})", response.code)
                }
            }
        } catch (e: Exception) {
            val classified = classifyNetworkException(e)
            Result.Error("${classified.category.titlePersian}: ${classified.userFacingMessage}")
        }
    }

    suspend fun submitRewardClaim(
        rewardId: String,
        recipientName: String,
        phone: String,
        address: String
    ): Result<com.example.model.RewardClaimRecord> = withContext(Dispatchers.IO) {
        val userId = prefs.userId
        if (userId.isEmpty()) {
            return@withContext Result.Error("لطفاً ابتدا وارد حساب کاربری خود شوید.")
        }

        val url = "$baseApiUrl/rewards/claim"
        val payload = JSONObject().apply {
            put("user_id", userId)
            put("reward_id", rewardId)
            put("recipient_name", recipientName)
            put("phone", phone)
            put("shipping_address", address)
        }

        try {
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .header("x-user-id", userId)
                .header("Authorization", "Bearer ${prefs.authToken}")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val json = try { JSONObject(body) } catch (e: Exception) { JSONObject() }

                if (response.isSuccessful && json.optBoolean("success")) {
                    val cObj = json.optJSONObject("claim") ?: JSONObject()
                    val record = com.example.model.RewardClaimRecord(
                        id = cObj.optString("id"),
                        trackingCode = json.optString("tracking_code", cObj.optString("tracking_code")),
                        userId = userId,
                        rewardId = rewardId,
                        rewardTitle = cObj.optString("reward_title", ""),
                        rewardImage = cObj.optString("reward_image", ""),
                        costPoints = cObj.optInt("cost_points", 0),
                        status = cObj.optString("status", "PENDING"),
                        recipientName = recipientName,
                        phone = phone,
                        shippingAddress = address,
                        trackingNumber = cObj.optString("tracking_number", ""),
                        adminNotes = cObj.optString("admin_notes", ""),
                        createdAt = cObj.optString("created_at")
                    )
                    if (record.id.isNotBlank()) {
                        rewardClaimHistoryDao.upsertClaim(RewardClaimHistoryEntity.fromDomain(record))
                    }
                    Result.Success(record)
                } else {
                    val msg = json.optString("message", "ثبت درخواست جایزه ناموفق بود")
                    Result.Error(msg)
                }
            }
        } catch (e: Exception) {
            Result.Error("خطا در ارسال درخواست دریافت جایزه: ${e.message}")
        }
    }

    suspend fun getCachedClaimsHistory(userId: String): List<com.example.model.RewardClaimRecord> =
        withContext(Dispatchers.IO) {
            if (userId.isBlank()) return@withContext emptyList()
            rewardClaimHistoryDao.getClaimsHistory(userId).map { it.toDomain() }
        }

    suspend fun fetchUserClaimsHistory(userId: String): Result<List<com.example.model.RewardClaimRecord>> = withContext(Dispatchers.IO) {
        val url = "$baseApiUrl/rewards/claims/user/$userId"
        try {
            val reqBuilder = Request.Builder().url(url).header("x-user-id", userId).get()
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            val request = reqBuilder.build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val arr = json.optJSONArray("claims") ?: org.json.JSONArray()
                    val list = mutableListOf<com.example.model.RewardClaimRecord>()
                    val entities = mutableListOf<RewardClaimHistoryEntity>()
                    val now = System.currentTimeMillis()
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val record = com.example.model.RewardClaimRecord(
                            id = obj.optString("id"),
                            trackingCode = obj.optString("tracking_code"),
                            userId = userId,
                            rewardId = obj.optString("reward_id"),
                            rewardTitle = obj.optString("reward_title", ""),
                            rewardImage = obj.optString("reward_image", ""),
                            costPoints = obj.optInt("cost_points", 0),
                            status = obj.optString("status", "PENDING"),
                            recipientName = obj.optString("recipient_name", ""),
                            phone = obj.optString("phone", ""),
                            shippingAddress = obj.optString("shipping_address", ""),
                            trackingNumber = obj.optString("tracking_number", ""),
                            adminNotes = obj.optString("admin_notes", ""),
                            createdAt = obj.optString("created_at", "")
                        )
                        list.add(record)
                        if (record.id.isNotBlank()) {
                            entities.add(
                                RewardClaimHistoryEntity.fromDomain(
                                    record = record,
                                    updatedAtMs = parseIsoTimestampMs(record.createdAt) ?: (now - i)
                                )
                            )
                        }
                    }
                    // Server-authoritative reconciliation overwrites any stale/tampered local rows
                    // ONLY when backend returns HTTP 200. Offline keeps cached Room rows intact.
                    rewardClaimHistoryDao.replaceForUser(userId, entities)
                    Result.Success(list)
                } else {
                    Result.Error("خطا در دریافت سوابق جوایز", response.code)
                }
            }
        } catch (e: Exception) {
            Result.Error("خطا در ارتباط با سرور: ${e.message}")
        }
    }

    suspend fun fetchStoreProducts(): Result<List<com.example.model.StoreProduct>> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/store/products"
        try {
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val array = json.optJSONArray("products") ?: org.json.JSONArray()
                    val list = mutableListOf<com.example.model.StoreProduct>()
                    for (i in 0 until array.length()) {
                        val item = array.getJSONObject(i)
                        list.add(
                            com.example.model.StoreProduct(
                                id = item.optString("id"),
                                title = item.optString("title"),
                                description = item.optString("description"),
                                productType = item.optString("productType"),
                                unitsGranted = item.optInt("unitsGranted"),
                                priceToman = item.optLong("priceToman"),
                                myketSku = item.optString("myketSku"),
                                badge = item.optString("badge"),
                                isActive = item.optBoolean("isActive", true),
                                isReadyInMyket = item.optBoolean("isReadyInMyket", true),
                                sortOrder = item.optInt("sortOrder")
                            )
                        )
                    }
                    Result.Success(list)
                } else {
                    Result.Error("خطا در دریافت لیست محصولات فروشگاه")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در دریافت محصولات: ${e.message}")
        }
    }

    suspend fun fetchUserEntitlements(userId: String): Result<com.example.model.UserEntitlements> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/store/user-entitlements?userId=$userId"
        try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("x-user-id", userId)
                .get()
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            val request = reqBuilder.build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    val entObj = json.optJSONObject("entitlements")
                    if (entObj != null) {
                        Result.Success(
                            com.example.model.UserEntitlements(
                                instantUnlockCredits = entObj.optInt("instantUnlockCredits"),
                                isVip = entObj.optBoolean("isVip"),
                                totalPurchasedToman = entObj.optLong("totalPurchasedToman"),
                                accountTier = entObj.optString("accountTier", if (entObj.optBoolean("isVip")) "GOLD" else "NORMAL"),
                                multiplier = entObj.optInt("multiplier", if (entObj.optBoolean("isVip")) 6 else 1)
                            )
                        )
                    } else {
                        Result.Success(com.example.model.UserEntitlements())
                    }
                } else {
                    Result.Error("خطا در دریافت سهمیه‌های کاربر")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در دریافت سهمیه‌ها: ${e.message}")
        }
    }

    suspend fun getCachedPurchaseHistory(userId: String): List<PurchaseHistoryRecord> =
        withContext(Dispatchers.IO) {
            if (userId.isBlank()) return@withContext emptyList()
            purchaseHistoryDao.getPurchaseHistory(userId).map { it.toDomain() }
        }

    suspend fun fetchUserPurchaseHistory(userId: String): Result<List<PurchaseHistoryRecord>> =
        withContext(Dispatchers.IO) {
            if (userId.isBlank()) return@withContext Result.Error("شناسه کاربر نامعتبر است.")
            val url = "${prefs.serverUrl.trimEnd('/')}/api/store/purchases?userId=${android.net.Uri.encode(userId)}"
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("x-user-id", userId)
                    .get()
                if (prefs.authToken.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                    reqBuilder.header("x-auth-token", prefs.authToken)
                }
                client.newCall(reqBuilder.build()).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val json = JSONObject(body)
                        val arr = json.optJSONArray("purchases") ?: org.json.JSONArray()
                        val list = mutableListOf<PurchaseHistoryRecord>()
                        val entities = mutableListOf<PurchaseHistoryEntity>()
                        val now = System.currentTimeMillis()
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            val purchaseId = obj.optString("purchaseId", obj.optString("purchase_id"))
                            if (purchaseId.isBlank()) continue
                            val createdAt = obj.optString("createdAt", obj.optString("created_at", ""))
                            val createdAtMs = obj.optLong("createdAtMs", -1L).takeIf { it > 0L }
                                ?: parseIsoTimestampMs(createdAt)
                                ?: (now - i)
                            val record = PurchaseHistoryRecord(
                                purchaseId = purchaseId,
                                userId = obj.optString("userId", obj.optString("user_id", userId)),
                                productId = obj.optString("productId", obj.optString("product_id", "")),
                                productTitle = obj.optString("productTitle", obj.optString("product_title", "محصول فروشگاه")),
                                productType = obj.optString("productType", obj.optString("product_type", "SQUARE_UNLOCK")),
                                amountToman = obj.optLong("amountToman", obj.optLong("amount", 0L)),
                                unitsGranted = obj.optInt("unitsGranted", obj.optInt("units_granted", 0)),
                                orderId = obj.optString("orderId", obj.optString("myket_order_id", purchaseId)),
                                status = obj.optString("status", "SUCCESS"),
                                createdAt = createdAt,
                                createdAtMs = createdAtMs
                            )
                            list.add(record)
                            entities.add(PurchaseHistoryEntity.fromDomain(record))
                        }
                        // Server-authoritative sync: replaces any stale/tampered local rows for this user
                        // ONLY on verified HTTP 200 response. Offline errors preserve local Room rows untouched.
                        purchaseHistoryDao.replaceForUser(userId, entities)
                        Result.Success(list)
                    } else {
                        Result.Error("خطا در دریافت سوابق خریدها", response.code)
                    }
                }
            } catch (e: Exception) {
                Result.Error("خطای شبکه در دریافت سوابق خریدها: ${e.message}")
            }
        }

    private suspend fun persistVerifiedPurchaseFromJson(
        json: JSONObject,
        fallbackUserId: String,
        fallbackProductId: String,
        fallbackOrderId: String?
    ) {
        val pObj = json.optJSONObject("purchase") ?: return
        val purchaseId = pObj.optString("purchaseId", pObj.optString("purchase_id"))
            .ifBlank { fallbackOrderId.orEmpty() }
        if (purchaseId.isBlank()) return
        val createdAt = pObj.optString("createdAt", pObj.optString("created_at", ""))
        val createdAtMs = pObj.optLong("createdAtMs", -1L).takeIf { it > 0L }
            ?: parseIsoTimestampMs(createdAt)
            ?: System.currentTimeMillis()
        val record = PurchaseHistoryRecord(
            purchaseId = purchaseId,
            userId = pObj.optString("userId", fallbackUserId),
            productId = pObj.optString("productId", fallbackProductId),
            productTitle = pObj.optString("productTitle", "محصول فروشگاه"),
            productType = pObj.optString("productType", "SQUARE_UNLOCK"),
            amountToman = pObj.optLong("amountToman", 0L),
            unitsGranted = pObj.optInt("unitsGranted", 0),
            orderId = pObj.optString("orderId", fallbackOrderId ?: purchaseId),
            status = pObj.optString("status", "SUCCESS"),
            createdAt = createdAt,
            createdAtMs = createdAtMs
        )
        purchaseHistoryDao.upsertPurchase(PurchaseHistoryEntity.fromDomain(record))
    }

    private fun parseIsoTimestampMs(raw: String?): Long? {
        val str = raw?.trim().orEmpty()
        if (str.isBlank()) return null
        str.toLongOrNull()?.let { if (it > 0L) return it }
        val formats = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in formats) {
            try {
                val sdf = java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
                val date = sdf.parse(str)
                if (date != null) return date.time
            } catch (_: Exception) {
            }
        }
        return null
    }

    suspend fun verifyStorePurchase(
        userId: String,
        productId: String,
        purchaseToken: String,
        orderId: String? = null,
        packageName: String? = null,
        purchaseData: String? = null,
        signature: String? = null
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (purchaseToken.isBlank() || purchaseData.isNullOrBlank() || signature.isNullOrBlank()) {
            return@withContext Result.Error("اطلاعات و امضای دیجیتال خرید مایکت ناقص یا نامعتبر است.")
        }
        val url = "${prefs.serverUrl.trimEnd('/')}/api/store/verify-purchase"
        val payload = JSONObject().apply {
            put("userId", userId)
            put("productId", productId)
            put("purchaseToken", purchaseToken)
            if (!orderId.isNullOrBlank()) put("orderId", orderId)
            if (!packageName.isNullOrBlank()) put("packageName", packageName)
            put("purchaseData", purchaseData)
            put("signature", signature)
        }
        try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("x-user-id", userId)
                .header("Content-Type", "application/json")
            if (prefs.authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${prefs.authToken}")
                reqBuilder.header("x-auth-token", prefs.authToken)
            }
            val request = reqBuilder
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    persistVerifiedPurchaseFromJson(
                        json = json,
                        fallbackUserId = userId,
                        fallbackProductId = productId,
                        fallbackOrderId = orderId
                    )
                    Result.Success(json)
                } else {
                    val errJson = try { JSONObject(body) } catch (e: Exception) { null }
                    Result.Error(errJson?.optString("error") ?: "خطا در تایید خرید از فروشگاه")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در تایید خرید فروشگاه: ${e.message}")
        }
    }

    suspend fun submitFeedback(rating: Int, comment: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        val url = "${prefs.serverUrl.trimEnd('/')}/api/user/feedback"
        val payload = JSONObject().apply {
            put("rating", rating)
            put("comment", comment)
        }
        try {
            val request = Request.Builder()
                .url(url)
                .header("x-user-id", prefs.userId)
                .header("x-auth-token", prefs.authToken)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(body)
                    Result.Success(json)
                } else {
                    val errJson = try { JSONObject(body) } catch (e: Exception) { null }
                    Result.Error(errJson?.optString("error") ?: "خطا در ثبت بازخورد")
                }
            }
        } catch (e: Exception) {
            Result.Error("خطای شبکه در ثبت بازخورد: ${e.message}")
        }
    }

    suspend fun fetchActiveAdBanners(): Result<List<com.example.model.PromoAdBanner>> = withContext(Dispatchers.IO) {
        val baseUrl = prefs.serverUrl.trimEnd('/')
        val url = "$baseUrl/api/ad-banners/active"

        for (attempt in 1..2) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                    .header("Cache-Control", "no-cache")
                    .header("Pragma", "no-cache")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val json = JSONObject(body)
                        val arr = json.optJSONArray("banners") ?: org.json.JSONArray()
                        val deviceNowMs = System.currentTimeMillis()
                        val serverNowMs = json.optLong("serverNow", deviceNowMs).takeIf { it > 0L } ?: deviceNowMs
                        prefs.cachedAdBannersClockOffsetMs = serverNowMs - deviceNowMs
                        val parsed = parseAdBannersJsonArray(arr, baseUrl, referenceNowMs = serverNowMs)
                        prefs.cachedAdBannersJson = arr.toString()
                        Log.d("BackendRepository", "[AdBanners] Fetched ${parsed.size} active banner(s) from $url")
                        return@withContext Result.Success(parsed)
                    } else {
                        Log.w("BackendRepository", "[AdBanners] Server returned HTTP ${response.code} from $url (attempt $attempt)")
                        if (attempt < 2 && response.code in 502..504) {
                            kotlinx.coroutines.delay(900)
                        } else {
                            return@withContext Result.Success(parseCachedAdBanners())
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("BackendRepository", "[AdBanners] Network error fetching $url (attempt $attempt): ${e.message}")
                if (attempt < 2) {
                    kotlinx.coroutines.delay(900)
                }
            }
        }
        Result.Success(parseCachedAdBanners())
    }

    fun parseCachedAdBanners(): List<com.example.model.PromoAdBanner> {
        val raw = prefs.cachedAdBannersJson
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val effectiveNowMs = System.currentTimeMillis() + prefs.cachedAdBannersClockOffsetMs
            parseAdBannersJsonArray(arr, prefs.serverUrl.trimEnd('/'), referenceNowMs = effectiveNowMs)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseFlexibleTimestampMs(obj: JSONObject, camelKey: String, snakeKey: String): Long? {
        val key = when {
            obj.has(camelKey) && !obj.isNull(camelKey) -> camelKey
            obj.has(snakeKey) && !obj.isNull(snakeKey) -> snakeKey
            else -> return null
        }
        val num = obj.optLong(key, -1L)
        if (num > 0L) return num
        val str = obj.optString(key, "").trim()
        if (str.isBlank()) return null
        str.toLongOrNull()?.let { if (it > 0L) return it }
        return try {
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.parse(str)?.time
        } catch (_: Exception) {
            null
        }
    }

    fun parseAdBannersJsonArray(
        arr: org.json.JSONArray,
        baseUrl: String = ApiConfig.BASE_URL,
        referenceNowMs: Long = System.currentTimeMillis()
    ): List<com.example.model.PromoAdBanner> {
        val list = mutableListOf<com.example.model.PromoAdBanner>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            val rawImageUrl = obj.optString("imageUrl", obj.optString("image_url")).trim()
            val resolvedImage = ApiConfig.resolveBackendAssetUrl(rawImageUrl, baseUrl)
            val targetUrl = obj.optString("targetUrl", obj.optString("target_url")).trim()
            if (id.isBlank() || resolvedImage.isBlank()) continue
            if (!com.example.model.PromoBannerUrlValidator.isSafeHttpUrl(targetUrl)) continue

            val startAtMs = parseFlexibleTimestampMs(obj, "startAt", "start_at")
            val endAtMs = parseFlexibleTimestampMs(obj, "endAt", "end_at")

            val placementsArr = obj.optJSONArray("placements")
            val placementsList = mutableListOf<String>()
            if (placementsArr != null) {
                for (j in 0 until placementsArr.length()) {
                    val p = placementsArr.optString(j).trim().lowercase()
                    if (p.isNotEmpty()) placementsList.add(p)
                }
            }
            if (placementsList.isEmpty()) placementsList.add("home")

            list.add(
                com.example.model.PromoAdBanner(
                    id = id,
                    title = obj.optString("title", ""),
                    imageUrl = resolvedImage,
                    targetUrl = targetUrl,
                    linkOpenMode = obj.optString("linkOpenMode", obj.optString("link_open_mode", "external"))
                        .lowercase()
                        .let { if (it == "internal") "internal" else "external" },
                    isActive = obj.optBoolean("isActive", obj.optBoolean("is_active", true)),
                    startAtMs = startAtMs,
                    endAtMs = endAtMs,
                    displayOrder = obj.optInt("displayOrder", obj.optInt("display_order", i)),
                    updatedAtMs = parseFlexibleTimestampMs(obj, "updatedAt", "updated_at") ?: 0L,
                    placements = placementsList
                )
            )
        }
        return com.example.model.PromoBannerUrlValidator.filterAndSortActive(list, nowMs = referenceNowMs)
    }

    suspend fun recordAdBannerImpression(bannerId: String, userId: String, placement: String? = null) = withContext(Dispatchers.IO) {
        if (bannerId.isBlank()) return@withContext
        val url = "${prefs.serverUrl.trimEnd('/')}/api/ad-banners/${android.net.Uri.encode(bannerId)}/impression"
        try {
            val payload = JSONObject().apply {
                if (userId.isNotBlank()) put("userId", userId)
                if (!placement.isNullOrBlank()) put("placement", placement)
            }
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(request).execute().close()
        } catch (_: Exception) {
            // Non-blocking analytics
        }
    }

    suspend fun recordAdBannerClick(bannerId: String, userId: String, tapNonce: String, placement: String? = null) = withContext(Dispatchers.IO) {
        if (bannerId.isBlank()) return@withContext
        val url = "${prefs.serverUrl.trimEnd('/')}/api/ad-banners/${android.net.Uri.encode(bannerId)}/click"
        try {
            val payload = JSONObject().apply {
                if (userId.isNotBlank()) put("userId", userId)
                if (tapNonce.isNotBlank()) put("tapNonce", tapNonce)
                if (!placement.isNullOrBlank()) put("placement", placement)
            }
            val request = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(request).execute().close()
        } catch (_: Exception) {
            // Non-blocking analytics
        }
    }
}

