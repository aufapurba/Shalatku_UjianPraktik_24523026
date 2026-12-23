package com.example.shalatku

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shalatku.data.LocationProvider
import com.example.shalatku.data.LocationSource
import com.example.shalatku.data.PrayerCalculationSettingsRepository
import com.example.shalatku.data.PrayerLogDao
import com.example.shalatku.data.PrayerLogEntry
import com.example.shalatku.data.PrayerRepository
import com.example.shalatku.data.RoundSizeRepository
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * @author      masjohncook
 * @status      Development
 *
 * Single source of truth for every screen: the UI only ever reads
 * [uiState] and sends an [ShalatkuEvent] through [onEvent] -- it never mutates state
 * directly and never talks to Room/DataStore/Retrofit/location itself.
 *
 * Every dependency is an interface ([PrayerLogDao], [RoundSizeRepository],
 * [PrayerCalculationSettingsRepository], [LocationSource]) rather than a concrete
 * Room/DataStore/Play-Services class, specifically so [ShalatkuViewModelTest] can
 * substitute plain in-memory fakes and run on the JVM with no device or emulator.
 */
class ShalatkuViewModel(
    private val dao: PrayerLogDao,
    private val settingsRepository: RoundSizeRepository,
    private val calculationSettingsRepository: PrayerCalculationSettingsRepository,
    private val locationProvider: LocationSource,
    private val repository: PrayerRepository = PrayerRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(ShalatkuUiState(reminder = dailyReminder()))
    val uiState: StateFlow<ShalatkuUiState> = _uiState.asStateFlow()

    private val today: String get() = LocalDate.now().toString()
    private val last7Days: List<String> get() = (0..6).map { LocalDate.now().minusDays(it.toLong()).toString() }

    init {

        viewModelScope.launch {
            dao.observeByDate(today)
                .catch { showError("Couldn't read today's prayer log.") }
                .collect { entries ->
                    val done = entries.filter { it.isDone }.map { it.prayerName }
                    _uiState.update { it.copy(donePrayers = done) }
                }
        }

        viewModelScope.launch {
            val dates = last7Days.reversed()
            dao.observeByDates(dates)
                .catch { showError("Couldn't read the weekly prayer log.") }
                .collect { entries ->
                    val doneSet = entries.filter { it.isDone }.map { it.prayerName to it.date }.toSet()
                    val cells = _uiState.value.prayers.flatMapIndexed { prayerIndex, prayer ->
                        dates.mapIndexed { dayIndex, date ->
                            LogCell(
                                id = prayerIndex * dates.size + dayIndex,
                                done = (prayer.name to date) in doneSet
                            )
                        }
                    }
                    _uiState.update { it.copy(weekLog = cells) }
                }
        }

        viewModelScope.launch {
            settingsRepository.roundSize.collect { size ->
                _uiState.update { it.copy(roundSize = size) }
            }
        }

        viewModelScope.launch {
            calculationSettingsRepository.madhab.collect { m -> _uiState.update { it.copy(madhab = m) } }
        }
        viewModelScope.launch {
            calculationSettingsRepository.calculationMethod.collect { c ->
                _uiState.update { it.copy(calculationMethod = c) }
            }
        }
        viewModelScope.launch {
            calculationSettingsRepository.adzanNotificationsEnabled.collect { e ->
                _uiState.update { it.copy(adzanNotificationsEnabled = e) }
            }
        }

        viewModelScope.launch {
            combine(calculationSettingsRepository.madhab, calculationSettingsRepository.calculationMethod) { m, c -> m to c }
                .drop(1)
                .collect { loadPrayers() }
        }
    }

    /**
     * The one public entry point for every UI event. Dispatches each [ShalatkuEvent]
     * to its private handler so the UI never needs to know which internal function
     * performs the work.
     * @param event the action triggered by the user or the UI layer.
     */
    fun onEvent(event: ShalatkuEvent) {
        when (event) {
            is ShalatkuEvent.PrayerToggled -> togglePrayer(event.name)
            ShalatkuEvent.PrayersCleared -> clearPrayers()
            is ShalatkuEvent.DaySelected -> selectDay(event.index)
            ShalatkuEvent.TasbihIncremented -> incrementTasbih()
            ShalatkuEvent.TasbihReset -> resetTasbih()
            is ShalatkuEvent.RoundSizeSelected -> setRoundSize(event.size)
            is ShalatkuEvent.DataLoadRequested -> loadPrayers()
            ShalatkuEvent.RefreshLocationRequested -> refreshLocation()
            ShalatkuEvent.QiblaLoadRequested -> loadQibla()
            is ShalatkuEvent.MadhabSelected -> setMadhab(event.madhab)
            is ShalatkuEvent.CalculationMethodSelected -> setCalculationMethod(event.method)
            is ShalatkuEvent.AdzanNotificationsToggled -> setAdzanNotificationsEnabled(event.enabled)
        }
    }

    /**
     * Flips a prayer's completed state for today by writing the opposite of its
     * current state to the DAO. [uiState] updates itself afterward via the
     * `observeByDate` collector in [init], not directly here.
     * @param name the prayer's name to toggle.
     */
    private fun togglePrayer(name: String) {
        val isCurrentlyDone = _uiState.value.donePrayers.contains(name)
        viewModelScope.launch {
            try {
                dao.upsert(PrayerLogEntry(prayerName = name, date = today, isDone = !isCurrentlyDone))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError("Couldn't save $name. Please try again.")
            }
        }
    }

    /** Clears every prayer's completed state for today in the DAO. */
    private fun clearPrayers() {
        viewModelScope.launch {
            try {
                dao.clearDate(today)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError("Couldn't clear today's log. Please try again.")
            }
        }
    }

    /**
     * Records which day is currently selected in the schedule UI.
     * @param index the index of the newly selected day.
     */
    private fun selectDay(index: Int) {
        _uiState.update { it.copy(selectedDay = index) }
    }

    /**
     * Advances the Tasbih counter by one tap. When the count reaches [ShalatkuUiState.roundSize]
     * it rolls over to zero and increments the completed-rounds total.
     */
    private fun incrementTasbih() {
        _uiState.update { state ->
            val next = state.tasbihCount + 1
            if (next == state.roundSize) {
                state.copy(tasbihCount = 0, completedRounds = state.completedRounds + 1)
            } else {
                state.copy(tasbihCount = next)
            }
        }
    }

    /** Resets both the current Tasbih count and the completed-rounds total to zero. */
    private fun resetTasbih() {
        _uiState.update { it.copy(tasbihCount = 0, completedRounds = 0) }
    }

    /**
     * Updates the Tasbih round target and persists it via DataStore so it survives
     * a restart. A new target resets the current count but keeps the completed rounds.
     * @param size the new round target.
     */
    private fun setRoundSize(size: Int) {
        _uiState.update { it.copy(roundSize = size, tasbihCount = 0) }
        viewModelScope.launch { settingsRepository.setRoundSize(size) }
    }

    /**
     * Persists the chosen madhab (affects Asr timing) via DataStore. The schedule is
     * re-fetched automatically by the `combine(...).drop(1)` collector in [init].
     * @param madhab the AlAdhan school code.
     */
    private fun setMadhab(madhab: Int) {
        viewModelScope.launch { calculationSettingsRepository.setMadhab(madhab) }
    }

    /**
     * Persists the chosen prayer-time calculation method via DataStore. The schedule
     * is re-fetched automatically by the `combine(...).drop(1)` collector in [init].
     * @param method the AlAdhan calculation method code.
     */
    private fun setCalculationMethod(method: Int) {
        viewModelScope.launch { calculationSettingsRepository.setCalculationMethod(method) }
    }

    /**
     * Persists whether adzan notifications are enabled via DataStore.
     * @param enabled the new toggle state.
     */
    private fun setAdzanNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { calculationSettingsRepository.setAdzanNotificationsEnabled(enabled) }
    }

    /**
     * Loads today's real prayer schedule for the device's last known (or fallback)
     * location. On failure, shows the sample schedule and an error message.
     */
    private fun loadPrayers() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                fetchSchedule()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showScheduleError()
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    /**
     * Triggered when the user taps the location card on Home: refreshes the location
     * and reloads the prayer times and Qibla direction for it.
     */
    private fun refreshLocation() {
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingLocation = true, errorMessage = null) }
            try {
                fetchSchedule()
                loadQibla()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showScheduleError()
            } finally {
                _uiState.update { it.copy(isUpdatingLocation = false) }
            }
        }
    }

    /** Fetches the Qibla bearing for the current (or fallback) location. */
    private fun loadQibla() {
        viewModelScope.launch {
            try {
                val location = locationProvider.getLastLocation() ?: LocationProvider.FALLBACK_LOCATION
                val direction = repository.getQiblaDirection(location.first, location.second)
                _uiState.update { it.copy(qiblaDirection = direction) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError("Couldn't load the Qibla direction. Check your internet connection.")
            }
        }
    }

    /**
     * Resolves the location and fetches its schedule. The location is published
     * first, so the card stays correct even if the network call fails afterwards.
     */
    private suspend fun fetchSchedule() {
        val deviceLocation = locationProvider.getLastLocation()
        val location = deviceLocation ?: LocationProvider.FALLBACK_LOCATION
        val name = if (deviceLocation != null) {
            locationProvider.getLocationName(location.first, location.second)
        } else {
            "Yogyakarta, Indonesia (default)"
        }
        _uiState.update { it.copy(locationCoords = location, locationName = name) }

        val prayers = repository.getPrayersFromApi(
            location.first, location.second,
            _uiState.value.calculationMethod, _uiState.value.madhab
        )
        _uiState.update { it.copy(prayers = prayers) }
    }

    private fun showScheduleError() {
        _uiState.update {
            it.copy(
                prayers = repository.getFallbackPrayers(),
                errorMessage = "Couldn't load the schedule. Showing a sample schedule; check your internet connection."
            )
        }
    }

    private fun showError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }
}
