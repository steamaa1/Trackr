package com.trackr.core.data.provider

import com.trackr.core.domain.math.RouteProjectionMath
import com.trackr.core.model.BusLineDetail
import com.trackr.core.model.BusLineDirection
import com.trackr.core.model.BusLineSummary
import com.trackr.core.model.DataSourceType
import com.trackr.core.model.EngineMode
import com.trackr.core.model.LineTimetable
import com.trackr.core.model.NearbyStop
import com.trackr.core.model.ProvinceCityCatalog
import com.trackr.core.model.StandardCityCatalog
import com.trackr.core.model.TransitCity
import com.trackr.core.model.TransitSearchResult
import com.trackr.core.model.isPureSubwayStation
import com.trackr.core.network.provider.ITransitProvider
import com.trackr.core.network.provider.model.LineDetailRequest
import com.trackr.core.network.provider.model.StopDetailRequest
import com.trackr.core.network.remote.common.suspendRunCatching
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** 数据源模式对应的数据源；未启用时没有对应数据源 */
val EngineMode.dataSource: DataSourceType?
    get() = when (this) {
        EngineMode.CHELAILE -> DataSourceType.CHELAILE
        EngineMode.MYGOLBS -> DataSourceType.MYGOLBS
        EngineMode.CUSTOM -> DataSourceType.CUSTOM
        EngineMode.NONE -> null
    }

/**
 * 实时公交数据源协调器。
 *
 * 支持旧版内置的车来了 / 掌上公交、用户自行接入的协议 v1 / 本地规则，以及停用状态。
 * 协调器负责在 Provider 之上做通用的整理：城市省份 / 上级地级市补全、搜索结果去地铁并排序、
 * 失败兜底为空结果等；选源规则：
 * - 内置模式：车来了与掌上公交同属内置数据源组，城市列表合并，搜索 / 附近站用当前选中的那一家，
 *   站点 / 线路 / 时刻表按旧版规则在两家内置源之间按 source / ID 路由；
 * - 自定义模式：只访问自定义 Provider，不请求内置接口；
 * - 停用：不访问任何数据源。
 */
class TransitProviderCoordinator(
    val providers: Map<DataSourceType, ITransitProvider>
) {
    constructor(provider: ITransitProvider) : this(mapOf(provider.sourceType to provider))

    private class CityCache(val key: String?, val generation: Long, val cities: List<TransitCity>)

    private val cityCacheLock = SynchronizedObject()
    private var cityCache: CityCache? = null
    private var maxSeenGeneration: Long = Long.MIN_VALUE

    /** 某个数据源对应的 Provider（直接查表，不判断当前是否启用）；没接入返回 null */
    fun providerFor(source: DataSourceType): ITransitProvider? = providers[source]

    /**
     * 当前模式下处理这个 source 实际会用的 Provider；用于缓存标识等不需要发请求的地方。
     * 自定义模式永远只用自定义 Provider，内置模式只在两家内置源之间路由。
     */
    fun activeProviderFor(source: DataSourceType, mode: EngineMode): ITransitProvider? = when (mode) {
        EngineMode.NONE -> null
        EngineMode.CUSTOM -> providers[DataSourceType.CUSTOM]
        EngineMode.CHELAILE, EngineMode.MYGOLBS -> when (source) {
            DataSourceType.CHELAILE -> providers[DataSourceType.CHELAILE]
            DataSourceType.MYGOLBS -> providers[DataSourceType.MYGOLBS]
            DataSourceType.CUSTOM -> preferredBuiltin(mode)
        }
    }

    private fun isBuiltinMode(mode: EngineMode): Boolean =
        mode == EngineMode.CHELAILE || mode == EngineMode.MYGOLBS

    private fun preferredBuiltin(mode: EngineMode): ITransitProvider? = when (mode) {
        EngineMode.CHELAILE -> providers[DataSourceType.CHELAILE]
        EngineMode.MYGOLBS -> providers[DataSourceType.MYGOLBS]
        else -> null
    }

    private fun preferredProvider(mode: EngineMode): ITransitProvider? = when (mode) {
        EngineMode.NONE -> null
        EngineMode.CUSTOM -> providers[DataSourceType.CUSTOM]
        EngineMode.CHELAILE, EngineMode.MYGOLBS -> preferredBuiltin(mode)
    }

    private fun geocodeProviders(mode: EngineMode): List<ITransitProvider> = when (mode) {
        EngineMode.NONE -> emptyList()
        EngineMode.CUSTOM -> listOfNotNull(providers[DataSourceType.CUSTOM])
        EngineMode.CHELAILE, EngineMode.MYGOLBS -> listOfNotNull(
            providers[DataSourceType.CHELAILE],
            providers[DataSourceType.MYGOLBS]
        )
    }

    private fun requireProvider(mode: EngineMode, what: String): ITransitProvider =
        preferredProvider(mode) ?: throw IllegalStateException("No transit provider for " + what)

    private fun citiesCacheKey(mode: EngineMode): String = when (mode) {
        EngineMode.NONE -> "NONE"
        EngineMode.CUSTOM -> "CUSTOM:" + providers[DataSourceType.CUSTOM]?.cacheKey.orEmpty()
        EngineMode.CHELAILE, EngineMode.MYGOLBS ->
            "BUILTIN:" + mode.name + ":" + providers[DataSourceType.CHELAILE]?.cacheKey.orEmpty() + "|" +
                providers[DataSourceType.MYGOLBS]?.cacheKey.orEmpty()
    }

    /**
     * 数据源支持的城市列表：内置模式合并车来了与掌上公交（旧版规则），自定义模式只读自建源；
     * 补全省份，并按 6 位国标区划码补全县级城市的上级地级市。
     *
     * [generation] 由调用方在数据源切换时递增；旧代次 / 旧 provider key 的慢请求不得覆盖新缓存。
     */
    suspend fun getSupportedCities(
        forceRefresh: Boolean = false,
        generation: Long = 0L,
        mode: EngineMode = EngineMode.CUSTOM
    ): List<TransitCity> {
        val key = citiesCacheKey(mode)
        val cached = synchronized(cityCacheLock) {
            if (generation > maxSeenGeneration) {
                maxSeenGeneration = generation
            }
            cityCache
        }
        if (!forceRefresh && cached != null && cached.key == key && cached.generation == generation && cached.cities.isNotEmpty()) {
            return cached.cities
        }
        val raw = when (mode) {
            EngineMode.NONE -> emptyList()
            EngineMode.CUSTOM -> suspendRunCatching {
                providers[DataSourceType.CUSTOM]?.getSupportedCities().orEmpty()
            }.getOrDefault(emptyList())
            EngineMode.CHELAILE, EngineMode.MYGOLBS -> loadBuiltinCities()
        }

        val normalized = normalizeCities(raw)
        synchronized(cityCacheLock) {
            val current = cityCache
            val currentKey = citiesCacheKey(mode)
            val keyStillMatches = currentKey == key
            val generationIsLatest = generation >= maxSeenGeneration &&
                (current == null || generation >= current.generation)
            val shouldWrite = keyStillMatches && generationIsLatest && (
                current == null ||
                    generation > current.generation ||
                    current.key != key ||
                    normalized.isNotEmpty() ||
                    forceRefresh
                )
            if (shouldWrite) {
                cityCache = CityCache(key, generation, normalized)
            }
        }
        return normalized
    }

    /** 旧版内置双源城市合并：车来了为主干，补上掌上公交的区划码，再追加掌上公交独有城市 */
    private suspend fun loadBuiltinCities(): List<TransitCity> {
        val chelaileProvider = providers[DataSourceType.CHELAILE]
        val mygolbsProvider = providers[DataSourceType.MYGOLBS]
        val (chelaileCities, mygolbsCities) = coroutineScope {
            val cl = async {
                suspendRunCatching { chelaileProvider?.getSupportedCities().orEmpty() }.getOrDefault(emptyList())
            }
            val mg = async {
                suspendRunCatching { mygolbsProvider?.getSupportedCities().orEmpty() }.getOrDefault(emptyList())
            }
            cl.await() to mg.await()
        }

        val mgMap = LinkedHashMap<String, TransitCity>()
        for (mgCity in mygolbsCities) {
            val cleanName = ProvinceCityCatalog.cleanCityName(mgCity.cityName)
            if (cleanName.isNotBlank() && !mgMap.containsKey(cleanName)) {
                mgMap[cleanName] = mgCity
            }
        }

        val matchedMgKeys = HashSet<String>()
        val result = ArrayList<TransitCity>()
        for (cCity in chelaileCities) {
            val cleanName = ProvinceCityCatalog.cleanCityName(cCity.cityName)
            val mgMatch = mgMap[cleanName]
            val effectiveProv = if (cCity.province.isNotBlank()) {
                cCity.province
            } else {
                ProvinceCityCatalog.inferProvince(cCity.cityName)
            }
            if (mgMatch != null) matchedMgKeys.add(cleanName)
            result.add(
                cCity.copy(
                    cityName = cleanName.ifBlank { cCity.cityName },
                    province = effectiveProv,
                    mygolbsCityCode = mgMatch?.mygolbsCityCode
                )
            )
        }
        for ((cleanName, mgCity) in mgMap) {
            if (matchedMgKeys.contains(cleanName)) continue
            val effectiveProv = if (mgCity.province.isNotBlank()) {
                mgCity.province
            } else {
                ProvinceCityCatalog.inferProvince(mgCity.cityName)
            }
            result.add(
                mgCity.copy(
                    cityId = "",
                    cityName = cleanName.ifBlank { mgCity.cityName },
                    province = effectiveProv
                )
            )
        }
        return result
    }

    private fun normalizeCities(raw: List<TransitCity>): List<TransitCity> {
        // 先按协议标准城市表补齐名称 / 省份 / 上级地级市，再按 adcode 或 uniqueKey 去重（保留第一个）
        val seenKeys = HashSet<String>()
        val seenAdcodes = HashSet<String>()
        val result = raw.map { city ->
            val normalized = StandardCityCatalog.normalize(city)
            val effectiveProv = if (normalized.province.isNotBlank() && normalized.province != "其他") {
                normalized.province
            } else {
                ProvinceCityCatalog.inferProvince(normalized.cityName, normalized.mygolbsCityCode)
            }
            normalized.copy(province = effectiveProv)
        }.filter { city ->
            val cityKey = city.uniqueKey
            if (cityKey.isBlank()) return@filter false
            val stdAdcode = StandardCityCatalog.findByAdcode(city.mygolbsCityCode)?.adcode
            if (stdAdcode != null && !seenAdcodes.add(stdAdcode)) return@filter false
            seenKeys.add(cityKey)
        }

        // 依据区划码补全县级城市的上级地级市，使县级市 / 县能按「省 → 地级市 → 县级」归组展示和定位校验
        val prefectureByCode = HashMap<String, String>()
        for (city in result) {
            val code = city.mygolbsCityCode?.trim()?.takeIf { it.length == 6 && it.all(Char::isDigit) } ?: continue
            if (code.endsWith("00") && !prefectureByCode.containsKey(code)) {
                prefectureByCode[code] = city.cityName
            }
        }
        return result.map { city ->
            if (!city.parentCity.isNullOrBlank()) return@map city
            val prefCode = ProvinceCityCatalog.prefectureCodeOf(city.mygolbsCityCode)
            val parent = prefCode?.let { prefectureByCode[it] }
                ?.takeIf { ProvinceCityCatalog.cleanCityName(it) != ProvinceCityCatalog.cleanCityName(city.cityName) }
            if (parent != null) city.copy(parentCity = parent) else city
        }
    }

    /**
     * 城市全部线路；数据源不支持「列全部」时返回空表（首页退回搜索）。
     */
    suspend fun listAllLines(
        city: TransitCity,
        mode: EngineMode = EngineMode.CUSTOM
    ): List<BusLineSummary> {
        val p = preferredProvider(mode) ?: return emptyList()
        return suspendRunCatching { p.listAllLines(city) }.getOrNull().orEmpty()
    }

    /**
     * 这批城市里「数据源连不上」的城市名（数据源在 manifest 里声明支持城市在线探测时才有意义）。
     */
    suspend fun unreachableCities(
        cities: List<TransitCity>,
        mode: EngineMode = EngineMode.CUSTOM
    ): Set<String> {
        val p = preferredProvider(mode) ?: return emptySet()
        val candidates = cities.take(24)
        if (candidates.isEmpty()) return emptySet()
        return coroutineScope {
            candidates.map { city ->
                async { city.cityName to suspendRunCatching { p.isCityReachable(city) }.getOrDefault(true) }
            }.map { it.await() }
        }.filterNot { it.second }.map { it.first }.toSet()
    }

    /** 逆地理定位：返回城市名，不支持或失败返回 null */
    suspend fun resolveCityByLocation(
        wgsLat: Double,
        wgsLng: Double,
        mode: EngineMode = EngineMode.CUSTOM
    ): String? {
        for (p in geocodeProviders(mode)) {
            if (!p.supportsLocationRadar()) continue
            val resolved = suspendRunCatching { p.resolveCityByLocation(wgsLat, wgsLng) }.getOrNull()
            if (!resolved.isNullOrBlank()) return resolved
        }
        return null
    }

    /** 逆地理区县（未清洗），不支持或失败返回 null */
    suspend fun resolveDistrictByLocation(
        wgsLat: Double,
        wgsLng: Double,
        mode: EngineMode = EngineMode.CUSTOM
    ): String? {
        for (p in geocodeProviders(mode)) {
            if (!p.supportsLocationRadar()) continue
            val resolved = suspendRunCatching { p.resolveDistrictByLocation(wgsLat, wgsLng) }.getOrNull()
            if (!resolved.isNullOrBlank()) return resolved
        }
        return null
    }

    /** 一次逆地理同时返回 (地级市, 区县)，避免连发 2 次相同 geocode 请求 */
    suspend fun resolveLocationByCoords(
        wgsLat: Double,
        wgsLng: Double,
        mode: EngineMode = EngineMode.CUSTOM
    ): Pair<String?, String?> {
        var city: String? = null
        var district: String? = null
        for (p in geocodeProviders(mode)) {
            if (!p.supportsLocationRadar()) continue
            val (resolvedCity, resolvedDistrict) = suspendRunCatching {
                p.resolveLocationByCoords(wgsLat, wgsLng)
            }.getOrNull() ?: continue
            if (city == null && !resolvedCity.isNullOrBlank()) city = resolvedCity
            if (district == null && !resolvedDistrict.isNullOrBlank()) district = resolvedDistrict
            if (city != null && district != null) break
        }
        return city to district
    }

    /** 附近站点；数据源不支持或失败时返回空表 */
    suspend fun getNearbyStops(
        city: TransitCity,
        wgsLat: Double,
        wgsLng: Double,
        limit: Int = 4,
        mode: EngineMode = EngineMode.CUSTOM
    ): List<NearbyStop> {
        val p = preferredProvider(mode)?.takeIf { it.supportsLocationRadar() } ?: return emptyList()
        return suspendRunCatching { p.getNearbyStops(city, wgsLat, wgsLng, limit) }.getOrDefault(emptyList())
    }

    /**
     * 搜索：只查当前选中的那一家，去掉地铁线路和纯地铁站，线路按名字自然排序。
     */
    suspend fun search(
        city: TransitCity,
        keyword: String,
        userLat: Double? = null,
        userLng: Double? = null,
        mode: EngineMode = EngineMode.CUSTOM
    ): TransitSearchResult {
        val raw = when (mode) {
            EngineMode.NONE -> null
            EngineMode.CUSTOM -> requireProvider(mode, "search").search(city, keyword, userLat, userLng)
            EngineMode.CHELAILE, EngineMode.MYGOLBS -> preferredProvider(mode)?.let {
                suspendRunCatching { it.search(city, keyword, userLat, userLng) }.getOrNull()
            }
        }
        // 没有地铁的在途实时数据，地铁线路和纯地铁站不展示
        val lines = raw?.lines.orEmpty()
            .filterNot { it.isSubway || it.name.contains("地铁") }
            .sortedWith { a, b -> RouteProjectionMath.compareLineNames(a.name, b.name) }
        val stops = raw?.stops.orEmpty().filterNot { it.isPureSubwayStation }
        return TransitSearchResult(keyword = keyword, lines = lines, stops = stops)
    }

    /** 站点详情：自定义模式只问自建源；内置模式按旧版规则在车来了 / 掌上公交之间选源 */
    suspend fun getStopDetail(
        city: TransitCity,
        request: StopDetailRequest,
        mode: EngineMode = EngineMode.CUSTOM
    ): List<NearbyStop> {
        if (!isBuiltinMode(mode)) {
            return requireProvider(mode, "stop " + request.stopId).getStopDetail(city, request)
        }
        val chelaileProvider = providers[DataSourceType.CHELAILE]
        val mygolbsProvider = providers[DataSourceType.MYGOLBS]
        val isExplicitMygolbs = when {
            mygolbsProvider?.supportsStop(request) == true -> true
            chelaileProvider?.supportsStop(request) == false -> true
            else -> mode == EngineMode.MYGOLBS
        }
        return if (isExplicitMygolbs) {
            mygolbsProvider?.getStopDetail(city, request).orEmpty()
        } else {
            chelaileProvider?.getStopDetail(city, request).orEmpty()
        }
    }

    /** 线路详情：自定义模式只问自建源；内置模式按请求 source / lineId 在两家内置源之间路由 */
    suspend fun getLineDetail(
        city: TransitCity,
        request: LineDetailRequest,
        mode: EngineMode = EngineMode.CUSTOM
    ): BusLineDetail {
        if (!isBuiltinMode(mode)) {
            return requireProvider(mode, "lineId: " + request.lineId).getLineDetail(city, request)
        }
        val chelaileProvider = providers[DataSourceType.CHELAILE]
        val mygolbsProvider = providers[DataSourceType.MYGOLBS]
        val target = when {
            request.source == DataSourceType.CHELAILE -> chelaileProvider
            request.source == DataSourceType.MYGOLBS -> mygolbsProvider
            request.source == DataSourceType.CUSTOM -> preferredBuiltin(mode)
            mygolbsProvider?.supportsLine(request.lineId) == true -> mygolbsProvider
            chelaileProvider?.supportsLine(request.lineId) == true -> chelaileProvider
            else -> preferredBuiltin(mode) ?: listOfNotNull(chelaileProvider, mygolbsProvider).firstOrNull()
        } ?: throw IllegalStateException("No provider found for lineId: " + request.lineId)
        return target.getLineDetail(city, request)
    }

    /** 运营时刻表：自定义模式只问自建源；内置模式按线路 source / ID 在两家内置源之间路由 */
    suspend fun getTimetable(
        city: TransitCity,
        line: BusLineDirection,
        atTimeHHMM: String? = null,
        mode: EngineMode = EngineMode.CUSTOM
    ): LineTimetable {
        if (!isBuiltinMode(mode)) {
            return requireProvider(mode, "timetable: " + line.lineId).getTimetable(city, line, atTimeHHMM)
        }
        val chelaileProvider = providers[DataSourceType.CHELAILE]
        val mygolbsProvider = providers[DataSourceType.MYGOLBS]
        val target = when {
            line.source == DataSourceType.MYGOLBS -> mygolbsProvider
            line.source == DataSourceType.CHELAILE -> chelaileProvider
            line.source == DataSourceType.CUSTOM -> preferredBuiltin(mode)
            mygolbsProvider?.supportsLine(line.lineId) == true -> mygolbsProvider
            chelaileProvider?.supportsLine(line.lineId) == true -> chelaileProvider
            else -> preferredBuiltin(mode) ?: listOfNotNull(chelaileProvider, mygolbsProvider).firstOrNull()
        } ?: throw IllegalStateException("No provider found for timetable: " + line.lineId)
        return target.getTimetable(city, line, atTimeHHMM)
    }
}
