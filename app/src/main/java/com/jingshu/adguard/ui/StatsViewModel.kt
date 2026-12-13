package com.jingshu.adguard.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.*
import com.jingshu.adguard.data.db.*
import com.jingshu.adguard.data.model.StatType
import com.jingshu.adguard.util.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** 今日、七日趋势与应用排名的数据源。 */
@OptIn(ExperimentalCoroutinesApi::class)
class StatsViewModel(application: Application) : AndroidViewModel(application) {
    data class DayBucket(val label: String, val count: Int)
    data class AppStatDisplay(val packageName: String, val displayName: String, val count: Int)
    private data class DaySlot(val key: String, val label: String)
    private data class Period(
        val todayStart: Long,
        val sevenStart: Long,
        val tomorrowStart: Long,
        val tz: String,
        val locale: String,
        val daySlots: List<DaySlot>
    )

    companion object {
        private val KEY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
        private const val SUBSCRIPTION_STOP_TIMEOUT_MS = 5_000L
    }

    private val statDao = JingShuDatabase.getInstance(application).statDao()
    private val periodFlow = MutableStateFlow(computePeriod())

    val todayStats: StateFlow<Map<StatType, Int>> = periodFlow
        .flatMapLatest { next ->
            statDao.getTodayCountByType(next.todayStart, next.tomorrowStart)
                .map { counts ->
                    if (counts.isEmpty()) emptyMap() else counts.associate { it.type to it.count }
                }
                .catch { Log.e("StatsViewModel", "today stats flow failed", it) }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_STOP_TIMEOUT_MS), emptyMap())

    val topBlockedApps: StateFlow<List<AppStatDisplay>> = periodFlow
        .flatMapLatest { next ->
            statDao.getTopBlockedApps(next.sevenStart, next.tomorrowStart)
                .distinctUntilChanged()
                .map { apps -> resolveTopApps(apps) }
                .catch { Log.e("StatsViewModel", "top apps flow failed", it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_STOP_TIMEOUT_MS), emptyList())

    val last7Days: StateFlow<List<DayBucket>> = periodFlow
        .flatMapLatest { next ->
            statDao.getDailyBlockedCounts(next.sevenStart, next.tomorrowStart)
                .distinctUntilChanged()
                .map { days -> buildTrend(days, next.daySlots) }
                .catch { Log.e("StatsViewModel", "daily trend flow failed", it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_STOP_TIMEOUT_MS), emptyList())

    init {
        // 仅在午夜边界唤醒一次，替代 60 秒轮询。
        viewModelScope.launch {
            while (isActive) {
                val waitMs = (periodFlow.value.tomorrowStart - System.currentTimeMillis()).coerceAtLeast(1_000L)
                delay(waitMs)
                refreshDateIfChanged()
            }
        }
    }

    /** 页面恢复时检查日期、时区与语言；变化后重新执行 Room 聚合查询。 */
    fun refreshDateIfChanged() {
        val current = periodFlow.value
        val tz = TimeZone.getDefault()
        val localeTag = Locale.getDefault().toLanguageTag()
        val span = DayWindow.of(timeZone = tz)
        if (current.todayStart == span.start &&
            current.tomorrowStart == span.end &&
            current.tz == tz.id &&
            current.locale == localeTag
        ) {
            return
        }
        if (current.locale != localeTag) {
            AppLabelCache.clear()
        }
        periodFlow.value = buildPeriod(span, tz, localeTag)
    }

    fun clearStats() {
        viewModelScope.launch {
            runCatchingCancellable { statDao.clearAll() }
                .onFailure { Log.e("StatsViewModel", "clear stats failed", it) }
        }
    }

    private fun computePeriod(): Period {
        val tz = TimeZone.getDefault()
        return buildPeriod(DayWindow.of(timeZone = tz), tz, Locale.getDefault().toLanguageTag())
    }

    private fun buildPeriod(span: DaySpan, tz: TimeZone, localeTag: String): Period {
        val sevenStart = DayWindow.shiftDays(span.start, -6, tz)
        val zone: ZoneId = tz.toZoneId()
        val labelFormatter = DateTimeFormatter.ofPattern("MM-dd", Locale.getDefault())
        val baseDate = Instant.ofEpochMilli(sevenStart).atZone(zone).toLocalDate()
        val slots = List(7) { offset ->
            val date = baseDate.plusDays(offset.toLong())
            DaySlot(KEY_FORMATTER.format(date), labelFormatter.format(date))
        }
        return Period(span.start, sevenStart, span.end, tz.id, localeTag, slots)
    }

    private suspend fun resolveTopApps(apps: List<AppCount>): List<AppStatDisplay> {
        if (apps.isEmpty()) return emptyList()
        val appContext = getApplication<Application>()
        return withContext(Dispatchers.IO) {
            apps.map { app ->
                AppStatDisplay(app.appPackage, AppLabelCache.getOrLoad(appContext, app.appPackage), app.count)
            }
        }
    }

    private fun buildTrend(days: List<DayCount>, slots: List<DaySlot>): List<DayBucket> {
        if (days.isEmpty()) return slots.map { DayBucket(it.label, 0) }
        val counts = HashMap<String, Int>(days.size * 2)
        for (i in 0 until days.size) {
            val d = days[i]
            counts[d.day] = d.count
        }
        return slots.map { slot -> DayBucket(slot.label, counts[slot.key] ?: 0) }
    }
}
