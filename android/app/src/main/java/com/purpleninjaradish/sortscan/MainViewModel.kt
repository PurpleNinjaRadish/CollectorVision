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
import com.purpleninjaradish.sortscan.vision.CardRecognizer
import com.purpleninjaradish.sortscan.vision.ImageMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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

    @Volatile private var loadedCatalog: Catalog? = null
    @Volatile private var recognizer: CardRecognizer? = null

    private var lastBestId: String? = null
    private var stableFrames = 0
    private var framesWithoutCard = 0
    private var armed = true
    private var lastAddedId: String? = null

    init {
        if (catalogStore.installedVersion() != null) loadCatalog() else catalogState.value = CatalogState.Missing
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
        }
        if (bestId != lastAddedId && stableFrames >= STABLE_FRAMES) armed = true

        val current = settingsState.value
        val confident = best.score >= current.threshold
        var lastAdded = scanState.value.lastAdded
        var count = scanState.value.sessionCount
        if (current.autoAdd && armed && confident && stableFrames >= STABLE_FRAMES) {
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
        recognizer?.close()
        super.onCleared()
    }

    companion object {
        const val TOP_K = 5
        const val STABLE_FRAMES = 2
        const val FRAMES_TO_REARM = 3
        const val UPRIGHT_GOOD_ENOUGH = 0.8f
    }
}
