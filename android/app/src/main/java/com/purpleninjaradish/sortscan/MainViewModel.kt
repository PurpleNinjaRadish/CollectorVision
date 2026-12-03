package com.purpleninjaradish.sortscan

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.purpleninjaradish.sortscan.catalog.Catalog
import com.purpleninjaradish.sortscan.catalog.CatalogMatch
import com.purpleninjaradish.sortscan.catalog.CatalogStore
import com.purpleninjaradish.sortscan.collection.CardEntry
import com.purpleninjaradish.sortscan.collection.CollectionStore
import com.purpleninjaradish.sortscan.collection.Condition
import com.purpleninjaradish.sortscan.collection.Finish
import com.purpleninjaradish.sortscan.collection.ScryfallClient
import com.purpleninjaradish.sortscan.export.ExportFormat
import com.purpleninjaradish.sortscan.export.Exporters
import com.purpleninjaradish.sortscan.sorter.BinTarget
import com.purpleninjaradish.sortscan.sorter.FoundSorter
import com.purpleninjaradish.sortscan.sorter.LinkState
import com.purpleninjaradish.sortscan.sorter.SortData
import com.purpleninjaradish.sortscan.sorter.SortFacts
import com.purpleninjaradish.sortscan.sorter.SortPreset
import com.purpleninjaradish.sortscan.sorter.SortRules
import com.purpleninjaradish.sortscan.sorter.SorterException
import com.purpleninjaradish.sortscan.sorter.SorterLink
import com.purpleninjaradish.sortscan.vision.CardRecognizer
import com.purpleninjaradish.sortscan.vision.ImageMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

sealed interface CatalogState {
    data object Missing : CatalogState
    data class Working(val message: String, val progress: Float?) : CatalogState
    data class Ready(val version: Int, val rows: Int, val updatedAt: String) : CatalogState
    data class Failed(val message: String) : CatalogState
}

enum class ScanStatus { STARTING, NO_CARD, MATCH, UNSURE }

data class ScanUi(
    val status: ScanStatus = ScanStatus.STARTING,
    val matches: List<CatalogMatch> = emptyList(),
    val crop: Bitmap? = null,
    val lastAdded: String? = null,
    val sessionCount: Int = 0,
    val millisPerFrame: Long = 0,
)

class FrameObservation(
    val at: Long,
    val cardPresent: Boolean,
    val best: CatalogMatch?,
    val confident: Boolean,
    val stableFrames: Int,
    val firstSeenAt: Long,
)

data class SortConfig(
    val preset: SortPreset = SortPreset.COLOR,
    val modules: Int = 3,
)

data class SortRunUi(
    val running: Boolean = false,
    val stopping: Boolean = false,
    val status: String = "Not running",
    val sorted: Int = 0,
    val review: Int = 0,
    val binCounts: Map<Int, Int> = emptyMap(),
    val lastCard: String? = null,
)

data class ScanSettings(
    val autoAdd: Boolean = true,
    val threshold: Float = 0.75f,
    val finish: Finish = Finish.NONFOIL,
    val condition: Condition = Condition.NEAR_MINT,
    val language: String = "en",
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val catalogStore = CatalogStore(application)
    private val preferences = application.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val collection = CollectionStore(application)

    private val catalogState = MutableStateFlow<CatalogState>(CatalogState.Missing)
    val catalog: StateFlow<CatalogState> = catalogState.asStateFlow()

    private val scanState = MutableStateFlow(ScanUi())
    val scan: StateFlow<ScanUi> = scanState.asStateFlow()

    private val settingsState = MutableStateFlow(readSettings())
    val settings: StateFlow<ScanSettings> = settingsState.asStateFlow()

    private val messageState = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = messageState.asStateFlow()

    val sorterLink = SorterLink(application)
    val sorterState: StateFlow<LinkState> get() = sorterLink.state
    val sortersFound: StateFlow<List<FoundSorter>> get() = sorterLink.found
    val sortData = SortData(application)

    private val sortDataStatus = MutableStateFlow(if (sortData.isInstalled) "Loading card data..." else "Not downloaded")
    val sortDataText: StateFlow<String> = sortDataStatus.asStateFlow()
    private val sortDataReady = MutableStateFlow(false)
    val sortDataLoaded: StateFlow<Boolean> = sortDataReady.asStateFlow()
    private val sortDataCosts = MutableStateFlow(false)
    val sortDataHasManaCosts: StateFlow<Boolean> = sortDataCosts.asStateFlow()

    private val sortConfigState = MutableStateFlow(readSortConfig())
    val sortConfig: StateFlow<SortConfig> = sortConfigState.asStateFlow()

    private val sortRunState = MutableStateFlow(SortRunUi())
    val sortRun: StateFlow<SortRunUi> = sortRunState.asStateFlow()

    @Volatile private var observation: FrameObservation? = null
    @Volatile private var sorting = false
    @Volatile private var lastFedEmpty = false
    @Volatile private var lastFedFailed = false
    private var sortJob: Job? = null
    private val priceCache = ConcurrentHashMap<String, Double>()
    private var firstSeenAt = 0L

    @Volatile private var loadedCatalog: Catalog? = null
    @Volatile private var recognizer: CardRecognizer? = null

    private var lastBestId: String? = null
    private var stableFrames = 0
    private var framesWithoutCard = 0
    private var armed = true
    private var lastAddedId: String? = null

    init {
        if (catalogStore.installedVersion() != null) loadCatalog() else catalogState.value = CatalogState.Missing
        if (sortData.isInstalled) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { sortData.load() }
                    .onSuccess {
                        sortDataReady.value = true
                        sortDataCosts.value = sortData.hasManaCosts
                        sortDataStatus.value = "Card data from ${sortData.updatedAt().take(10)}"
                    }
                    .onFailure { sortDataStatus.value = "Card data is damaged. Download it again." }
            }
        }
        sorterLink.onEvent = { event ->
            if (event.optString("event") == "fed") {
                lastFedEmpty = event.optBoolean("empty", false)
                lastFedFailed = event.has("error") && !lastFedEmpty
            }
            if (event.optString("error") == "jam") {
                messageState.value = "Jam reported at module ${event.optInt("module")}. Clear it, then press Start."
            }
        }
    }

    fun downloadCatalog() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                catalogState.value = CatalogState.Working("Checking the card catalog", null)
                val entry = catalogStore.fetchFeedEntry()
                catalogStore.install(entry) { text, progress -> catalogState.value = CatalogState.Working(text, progress) }
                loadCatalogNow()
            } catch (error: Throwable) {
                catalogState.value = CatalogState.Failed(error.message ?: error.toString())
            }
        }
    }

    fun checkForCatalogUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val entry = catalogStore.fetchFeedEntry()
                val installed = catalogStore.installedVersion() ?: 0
                if (entry.version <= installed) {
                    messageState.value = "Card catalog is up to date (version $installed)."
                    return@launch
                }
                catalogStore.install(entry) { text, progress -> catalogState.value = CatalogState.Working(text, progress) }
                loadCatalogNow()
                messageState.value = "Card catalog updated to version ${entry.version}."
            } catch (error: Throwable) {
                messageState.value = "Catalog update failed: ${error.message}"
                if (loadedCatalog != null) markReady(loadedCatalog!!)
            }
        }
    }

    private fun loadCatalog() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                loadCatalogNow()
            } catch (error: Throwable) {
                catalogState.value = CatalogState.Failed(error.message ?: error.toString())
            }
        }
    }

    private fun loadCatalogNow() {
        catalogState.value = CatalogState.Working("Loading the card catalog", null)
        val catalog = catalogStore.load()
        if (recognizer == null) recognizer = CardRecognizer(getApplication())
        loadedCatalog = catalog
        markReady(catalog)
    }

    private fun markReady(catalog: Catalog) {
        catalogState.value = CatalogState.Ready(catalog.version, catalog.rows, catalog.sourceUpdatedAt)
    }

    /** Called on the camera analysis thread with an upright frame. */
    fun processFrame(frame: Bitmap) {
        val catalog = loadedCatalog ?: return
        val recognizer = recognizer ?: return
        val started = System.currentTimeMillis()
        val width = frame.width
        val height = frame.height
        val pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, 0, 0, width, height)

        val detection = recognizer.detect(pixels, width, height)
        if (!detection.cardPresent) {
            observation = FrameObservation(System.currentTimeMillis(), false, null, false, 0, 0L)
            framesWithoutCard++
            stableFrames = 0
            lastBestId = null
            if (framesWithoutCard >= FRAMES_TO_REARM) armed = true
            scanState.value = scanState.value.copy(
                status = ScanStatus.NO_CARD,
                matches = emptyList(),
                millisPerFrame = System.currentTimeMillis() - started,
            )
            return
        }
        framesWithoutCard = 0

        val crop = recognizer.crop(pixels, width, height, detection)
        var matches = catalog.search(recognizer.embed(crop, rotate180 = false), TOP_K, upsideDown = false)
        if ((matches.firstOrNull()?.score ?: 0f) < UPRIGHT_GOOD_ENOUGH) {
            val flipped = catalog.search(recognizer.embed(crop, rotate180 = true), TOP_K, upsideDown = true)
            if ((flipped.firstOrNull()?.score ?: 0f) > (matches.firstOrNull()?.score ?: 0f)) matches = flipped
        }
        val best = matches.firstOrNull() ?: return
        val bestId = best.card.scryfallId
        if (bestId == lastBestId) stableFrames++ else {
            stableFrames = 1
            lastBestId = bestId
            firstSeenAt = System.currentTimeMillis()
        }
        if (bestId != lastAddedId && stableFrames >= STABLE_FRAMES) armed = true

        val current = settingsState.value
        val confident = best.score >= current.threshold
        var lastAdded = scanState.value.lastAdded
        var count = scanState.value.sessionCount
        observation = FrameObservation(System.currentTimeMillis(), true, best, confident, stableFrames, firstSeenAt)
        if (!sorting && current.autoAdd && armed && confident && stableFrames >= STABLE_FRAMES) {
            addMatch(best)
            armed = false
            lastAddedId = bestId
            lastAdded = best.card.name
            count++
        }

        val cropBitmap = Bitmap.createBitmap(crop, ImageMath.CROP_SIZE, ImageMath.CROP_SIZE, Bitmap.Config.ARGB_8888)
        scanState.value = ScanUi(
            status = if (confident) ScanStatus.MATCH else ScanStatus.UNSURE,
            matches = matches,
            crop = cropBitmap,
            lastAdded = lastAdded,
            sessionCount = count,
            millisPerFrame = System.currentTimeMillis() - started,
        )
    }

    /** Adds a candidate the person tapped, whatever its score. */
    fun addManually(match: CatalogMatch) {
        addMatch(match)
        lastAddedId = match.card.scryfallId
        armed = false
        val state = scanState.value
        scanState.value = state.copy(lastAdded = match.card.name, sessionCount = state.sessionCount + 1)
    }

    private fun addMatch(match: CatalogMatch) {
        val current = settingsState.value
        val card = match.card
        val entry = CardEntry(
            key = CollectionStore.newKey(),
            scryfallId = card.scryfallId,
            name = card.name,
            setCode = card.setCode,
            setName = card.setName,
            collectorNumber = card.collectorNumber,
            rarity = card.rarity,
            finish = resolveFinish(current.finish, card.finishes),
            condition = current.condition,
            language = current.language,
            quantity = 1,
            tcgplayerId = "",
            priceUsd = "",
            addedAt = System.currentTimeMillis(),
            matchScore = match.score,
        )
        collection.add(entry)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { ScryfallClient.fetch(listOf(card.scryfallId)) }
                .onSuccess { collection.applyDetails(it) }
        }
    }

    fun scanForSorters() = sorterLink.startScan()

    fun stopSorterScan() = sorterLink.stopScan()

    fun connectSorter(sorter: FoundSorter) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { sorterLink.connect(sorter) }
        }
    }

    fun disconnectSorter() {
        stopSort()
        sorterLink.disconnect()
    }

    fun downloadSortData() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                sortData.install { sortDataStatus.value = it }
                sortDataReady.value = true
                sortDataCosts.value = sortData.hasManaCosts
                sortDataStatus.value = "Card data from ${sortData.updatedAt().take(10)}"
            } catch (error: Throwable) {
                sortDataStatus.value = "Download failed: ${error.message}"
            }
        }
    }

    fun updateSortConfig(change: (SortConfig) -> SortConfig) {
        val updated = change(sortConfigState.value)
        sortConfigState.value = updated
        preferences.edit()
            .putString("sortPreset", updated.preset.name)
            .putInt("sortModules", updated.modules)
            .apply()
    }

    fun startSort() {
        if (sortJob?.isActive == true) return
        if (sorterLink.state.value !is LinkState.Ready) {
            messageState.value = "Connect the sorter first."
            return
        }
        val config = sortConfigState.value
        if (config.preset.needsCardData && !sortDataReady.value) {
            messageState.value = "Download the card data first: ${config.preset.label} sorting needs it."
            return
        }
        if (config.preset.needsManaCosts && !sortDataCosts.value) {
            messageState.value = "Tap Update card data first: ${config.preset.label} sorting needs mana costs."
            return
        }
        sortJob = viewModelScope.launch(Dispatchers.IO) { runSort(config) }
    }

    fun stopSort() {
        if (sortJob?.isActive == true) {
            sortRunState.value = sortRunState.value.copy(stopping = true, status = "Finishing the current card...")
        }
        sorting = false
    }

    fun emergencyStop() {
        sorting = false
        sortJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) { runCatching { sorterLink.emergencyStop() } }
        sortRunState.value = sortRunState.value.copy(running = false, stopping = false, status = "Stopped. Clear any stuck card, then press Start.")
    }

    private suspend fun runSort(config: SortConfig) {
        sorting = true
        lastFedEmpty = false
        lastFedFailed = false
        sortRunState.value = SortRunUi(running = true, status = "Getting the sorter ready...")
        try {
            sorterLink.request(JSONObject().put("neutral", true), 15_000)
            sorterLink.request(JSONObject().put("setChannelOffset", 0), 15_000)
            if (!feedCard()) return
            while (sorting) {
                val settledAt = System.currentTimeMillis() + SETTLE_MS
                delay(SETTLE_MS)
                resetStability()
                updateRun { it.copy(status = "Reading the card...") }
                val seen = awaitCard(settledAt)
                val confident = seen?.best != null && seen.confident
                val match = seen?.best
                val target: BinTarget = if (confident && match != null) {
                    SortRules.binFor(SortRules.group(config.preset, factsFor(match, config.preset)), config.modules)
                } else {
                    SortRules.catchAll(config.modules)
                }
                val name = if (confident && match != null) match.card.name else "Unrecognized card"
                updateRun { it.copy(status = "$name → ${target.place}") }

                lastFedEmpty = false
                lastFedFailed = false
                val route = JSONObject()
                    .put("module", target.module)
                    .put("direction", target.direction)
                    .put("requireLoaded", true)
                    .put("feedNext", true)
                try {
                    sorterLink.request(JSONObject().put("route", route), ROUTE_TIMEOUT_MS)
                } catch (error: SorterException) {
                    if (error.reply?.optBoolean("noLoadedCard") == true) {
                        if (!feedCard()) return
                        continue
                    }
                    throw error
                }
                if (confident && match != null) addMatch(match)
                updateRun {
                    val counts = it.binCounts.toMutableMap()
                    counts[target.index] = (counts[target.index] ?: 0) + 1
                    it.copy(
                        sorted = it.sorted + if (confident) 1 else 0,
                        review = it.review + if (confident) 0 else 1,
                        binCounts = counts,
                        lastCard = "$name → ${target.place}",
                    )
                }
                if (lastFedEmpty) {
                    updateRun { it.copy(status = "Hopper is empty. Sorted ${it.sorted}, ${it.review} sent to review.") }
                    return
                }
                if (lastFedFailed && !feedCard()) return
            }
            updateRun { it.copy(status = "Paused after ${it.sorted + it.review} cards.") }
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            updateRun { it.copy(status = "Sorter stopped: ${error.message}") }
            messageState.value = "Sorter stopped: ${error.message}"
        } finally {
            sorting = false
            sortRunState.value = sortRunState.value.copy(running = false, stopping = false)
        }
    }

    private suspend fun feedCard(): Boolean {
        try {
            sorterLink.request(JSONObject().put("feeder", true), FEED_TIMEOUT_MS)
            return true
        } catch (error: SorterException) {
            val empty = error.reply?.optBoolean("empty") == true
            updateRun {
                it.copy(status = if (empty) "Hopper is empty. Load cards and press Start." else "Feeder problem: ${error.message}")
            }
            return false
        }
    }

    private suspend fun awaitCard(since: Long): FrameObservation? {
        var fallback: FrameObservation? = null
        var result: FrameObservation? = null
        withTimeoutOrNull(READ_TIMEOUT_MS) {
            while (result == null) {
                val current = observation
                if (current != null && current.at > since && current.cardPresent && current.best != null) {
                    fallback = current
                    if (current.firstSeenAt >= since && current.stableFrames >= SORT_STABLE_FRAMES) {
                        result = current
                        continue
                    }
                }
                delay(40)
            }
        }
        return result ?: fallback?.let { FrameObservation(it.at, it.cardPresent, it.best, false, it.stableFrames, it.firstSeenAt) }
    }

    private fun resetStability() {
        lastBestId = null
        stableFrames = 0
    }

    private suspend fun factsFor(match: CatalogMatch, preset: SortPreset): SortFacts {
        val card = match.card
        val traits = sortData.lookup(card.oracleId, card.name)
        val rarity = card.rarity.ifEmpty { traits?.canonicalRarity.orEmpty() }
        val price = if (preset.needsPrices) priceFor(card.scryfallId) else null
        return SortFacts(traits, rarity, price)
    }

    private suspend fun priceFor(scryfallId: String): Double? {
        val finish = settingsState.value.finish
        val key = "$scryfallId:${finish.name}"
        priceCache[key]?.let { return it }
        val price = withContext(Dispatchers.IO) {
            withTimeoutOrNull(PRICE_TIMEOUT_MS) {
                runCatching { ScryfallClient.fetch(listOf(scryfallId))[scryfallId]?.priceFor(finish)?.toDoubleOrNull() }.getOrNull()
            }
        }
        if (price != null) priceCache[key] = price
        return price
    }

    private fun updateRun(change: (SortRunUi) -> SortRunUi) {
        sortRunState.value = change(sortRunState.value)
    }

    private fun readSortConfig() = SortConfig(
        preset = runCatching { SortPreset.valueOf(preferences.getString("sortPreset", null) ?: "") }.getOrDefault(SortPreset.COLOR),
        modules = preferences.getInt("sortModules", 3).coerceIn(1, 5),
    )

    fun fillMissingDetails() {
        viewModelScope.launch(Dispatchers.IO) {
            val ids = collection.entries.value.map { it.scryfallId }
            if (ids.isEmpty()) return@launch
            messageState.value = "Looking up ${ids.distinct().size} cards on Scryfall..."
            runCatching { ScryfallClient.fetch(ids) }
                .onSuccess {
                    collection.applyDetails(it)
                    messageState.value = "Updated set names, numbers and prices for ${it.size} cards."
                }
                .onFailure { messageState.value = "Couldn't reach Scryfall: ${it.message}" }
        }
    }

    fun exportText(format: ExportFormat): String = Exporters.build(format, collection.entries.value)

    fun updateSettings(change: (ScanSettings) -> ScanSettings) {
        val updated = change(settingsState.value)
        settingsState.value = updated
        preferences.edit()
            .putBoolean("autoAdd", updated.autoAdd)
            .putFloat("threshold", updated.threshold)
            .putString("finish", updated.finish.name)
            .putString("condition", updated.condition.name)
            .putString("language", updated.language)
            .apply()
    }

    fun clearMessage() {
        messageState.value = null
    }

    fun showMessage(text: String) {
        messageState.value = text
    }

    private fun readSettings() = ScanSettings(
        autoAdd = preferences.getBoolean("autoAdd", true),
        threshold = preferences.getFloat("threshold", 0.75f),
        finish = runCatching { Finish.valueOf(preferences.getString("finish", null) ?: "") }.getOrDefault(Finish.NONFOIL),
        condition = runCatching { Condition.valueOf(preferences.getString("condition", null) ?: "") }.getOrDefault(Condition.NEAR_MINT),
        language = preferences.getString("language", "en") ?: "en",
    )

    private fun resolveFinish(wanted: Finish, available: List<String>): Finish {
        if (available.isEmpty()) return wanted
        val wantedKey = when (wanted) {
            Finish.NONFOIL -> "nonfoil"
            Finish.FOIL -> "foil"
            Finish.ETCHED -> "etched"
        }
        if (available.contains(wantedKey)) return wanted
        return when (available.first()) {
            "foil" -> Finish.FOIL
            "etched" -> Finish.ETCHED
            else -> Finish.NONFOIL
        }
    }

    override fun onCleared() {
        sorting = false
        sorterLink.disconnect()
        recognizer?.close()
        super.onCleared()
    }

    companion object {
        const val TOP_K = 5
        const val STABLE_FRAMES = 2
        const val FRAMES_TO_REARM = 3
        const val UPRIGHT_GOOD_ENOUGH = 0.8f
        const val SETTLE_MS = 300L
        const val SORT_STABLE_FRAMES = 3
        const val READ_TIMEOUT_MS = 6_000L
        const val ROUTE_TIMEOUT_MS = 30_000L
        const val FEED_TIMEOUT_MS = 20_000L
        const val PRICE_TIMEOUT_MS = 4_000L
    }
}
