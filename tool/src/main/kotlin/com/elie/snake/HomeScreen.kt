package com.elie.snake

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

val PressStartFontFamily = FontFamily(
    Font(R.font.press_start_2p, FontWeight.Normal)
)

private fun pixelTextStyle(fontSize: TextUnit) = TextStyle(
    fontFamily = PressStartFontFamily,
    fontSize = fontSize,
    lineHeight = fontSize,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both
    )
)

class HomeScreenViewModel(
    dataStore: DataStore<Preferences>
) : LightViewModel<Unit>() {

    private val repository = HighScoreRepository(dataStore)

    private val _uiState = MutableStateFlow(SnakeUiState())
    val uiState: StateFlow<SnakeUiState> = _uiState.asStateFlow()

    private var currentDirection = Direction.RIGHT
    private val inputQueue = ArrayDeque<Direction>(2)
    private var gameLoopJob: Job? = null
    private var playTimerJob: Job? = null
    private var cooldownTickerJob: Job? = null

    private var cooldownEndEpochMillis: Long = 0L

    init {
        viewModelScope.launch {
            val savedBest = repository.bestScoreFlow.first()
            val savedKeypad = repository.keypadEnabledFlow.first()
            val savedWalls = repository.goThroughWallsFlow.first()
            val savedRemaining = repository.remainingPlayMillisFlow.first()
            cooldownEndEpochMillis = repository.cooldownEndEpochMillisFlow.first()

            _uiState.update {
                it.copy(
                    bestScore = savedBest,
                    isKeypadEnabled = savedKeypad,
                    isGoThroughWallsEnabled = savedWalls,
                    remainingPlayMillis = savedRemaining
                )
            }
            refreshTimerState()
        }
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        refreshTimerState()
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        super.onScreenHide(screen)
        pauseIfActive()
        persistTimerNow()
    }

    fun refreshTimerState() {
        val now = System.currentTimeMillis()
        if (cooldownEndEpochMillis > 0L) {
            val left = cooldownEndEpochMillis - now
            if (left > 0L) {
                _uiState.update {
                    it.copy(
                        remainingPlayMillis = 0L,
                        cooldownRemainingMillis = left
                    )
                }
                startCooldownTicker()
            } else {
                cooldownEndEpochMillis = 0L
                cooldownTickerJob?.cancel()
                _uiState.update {
                    it.copy(
                        remainingPlayMillis = MAX_PLAY_MILLIS,
                        cooldownRemainingMillis = 0L
                    )
                }
                persistTimerNow()
            }
        } else {
            cooldownTickerJob?.cancel()
            _uiState.update { it.copy(cooldownRemainingMillis = 0L) }
        }
    }

    private fun startCooldownTicker() {
        if (cooldownTickerJob?.isActive == true) return
        cooldownTickerJob = viewModelScope.launch {
            while (cooldownEndEpochMillis > 0L) {
                delay(15_000L)
                refreshTimerState()
            }
        }
    }

    private fun startPlayTimer() {
        playTimerJob?.cancel()
        playTimerJob = viewModelScope.launch {
            var lastTick = System.currentTimeMillis()
            var unsavedElapsed = 0L

            while (_uiState.value.status == GameStatus.PLAYING) {
                delay(1_000L)
                if (_uiState.value.status != GameStatus.PLAYING) break

                val now = System.currentTimeMillis()
                val delta = (now - lastTick).coerceAtLeast(0L)
                lastTick = now
                unsavedElapsed += delta

                val updatedRemaining = (_uiState.value.remainingPlayMillis - delta).coerceAtLeast(0L)
                if (updatedRemaining == 0L) {
                    gameLoopJob?.cancel()
                    inputQueue.clear()
                    cooldownEndEpochMillis = now + COOLDOWN_MILLIS
                    _uiState.update {
                        it.copy(
                            remainingPlayMillis = 0L,
                            cooldownRemainingMillis = COOLDOWN_MILLIS,
                            status = GameStatus.MENU
                        )
                    }
                    persistTimerNow()
                    startCooldownTicker()
                    break
                } else {
                    _uiState.update { it.copy(remainingPlayMillis = updatedRemaining) }
                    if (unsavedElapsed >= 5_000L) {
                        unsavedElapsed = 0L
                        persistTimerNow()
                    }
                }
            }
        }
    }

    private fun stopPlayTimerAndPersist() {
        playTimerJob?.cancel()
        persistTimerNow()
    }

    private fun persistTimerNow() {
        val rem = _uiState.value.remainingPlayMillis
        val cdEnd = cooldownEndEpochMillis
        viewModelScope.launch {
            repository.saveTimerState(rem, cdEnd)
        }
    }

    fun openSettings() = _uiState.update { it.copy(status = GameStatus.SETTINGS) }

    fun closeSettings() {
        refreshTimerState()
        _uiState.update { it.copy(status = GameStatus.MENU) }
    }

    fun returnToMenu() {
        gameLoopJob?.cancel()
        stopPlayTimerAndPersist()
        inputQueue.clear()
        refreshTimerState()
        _uiState.update { it.copy(status = GameStatus.MENU) }
    }

    fun toggleKeypad() {
        val next = !_uiState.value.isKeypadEnabled
        _uiState.update { it.copy(isKeypadEnabled = next) }
        viewModelScope.launch { repository.saveKeypadEnabled(next) }
    }

    fun toggleGoThroughWalls() {
        val next = !_uiState.value.isGoThroughWallsEnabled
        _uiState.update { it.copy(isGoThroughWallsEnabled = next) }
        viewModelScope.launch { repository.saveGoThroughWalls(next) }
    }

    fun updateGridDimensions(width: Int, height: Int) {
        val current = _uiState.value
        if (width <= 0 || height <= 0 || (current.gridWidth == width && current.gridHeight == height)) return

        val midX = width / 2
        val midY = height / 2
        val centeredSnake = listOf(GridPoint(midX, midY), GridPoint(midX - 1, midY), GridPoint(midX - 2, midY))

        if (current.status == GameStatus.MENU || current.status == GameStatus.SETTINGS || (current.score == 0 && current.digestedFood.isEmpty())) {
            _uiState.update {
                it.copy(
                    gridWidth = width,
                    gridHeight = height,
                    snake = centeredSnake,
                    food = spawnFood(centeredSnake, width, height),
                    digestedFood = emptySet()
                )
            }
        } else {
            _uiState.update { state ->
                val validFood = if (state.food.x in 0 until width && state.food.y in 0 until height) state.food
                else spawnFood(state.snake, width, height)
                state.copy(gridWidth = width, gridHeight = height, food = validFood)
            }
        }
    }

    fun startNewGame() {
        refreshTimerState()
        if (_uiState.value.isInCooldown || _uiState.value.remainingPlayMillis <= 0L) return

        gameLoopJob?.cancel()
        currentDirection = Direction.RIGHT
        inputQueue.clear()

        val width = _uiState.value.gridWidth
        val height = if (_uiState.value.isKeypadEnabled) 13 else _uiState.value.gridHeight
        val midX = width / 2
        val midY = height / 2
        val initialSnake = listOf(GridPoint(midX, midY), GridPoint(midX - 1, midY), GridPoint(midX - 2, midY))

        _uiState.update { current ->
            current.copy(
                gridWidth = width,
                gridHeight = height,
                snake = initialSnake,
                food = spawnFood(initialSnake, width, height),
                digestedFood = emptySet(),
                score = 0,
                status = GameStatus.PLAYING
            )
        }
        startLoop()
        startPlayTimer()
    }

    fun togglePause() {
        when (_uiState.value.status) {
            GameStatus.PLAYING -> pauseIfActive()
            GameStatus.PAUSED -> {
                refreshTimerState()
                if (_uiState.value.isInCooldown || _uiState.value.remainingPlayMillis <= 0L) {
                    returnToMenu()
                    return
                }
                _uiState.update { it.copy(status = GameStatus.PLAYING) }
                startLoop()
                startPlayTimer()
            }
            else -> Unit
        }
    }

    fun pauseIfActive() {
        if (_uiState.value.status == GameStatus.PLAYING) {
            gameLoopJob?.cancel()
            stopPlayTimerAndPersist()
            _uiState.update { it.copy(status = GameStatus.PAUSED) }
        }
    }

    private fun startLoop() {
        gameLoopJob?.cancel()
        gameLoopJob = viewModelScope.launch {
            while (_uiState.value.status == GameStatus.PLAYING) {
                delay(max(85L, 165L - (_uiState.value.score * 3L)))
                if (_uiState.value.status == GameStatus.PLAYING) step()
            }
        }
    }

    fun queueDirection(newDirection: Direction) {
        if (_uiState.value.status != GameStatus.PLAYING) return
        val lastPlanned = inputQueue.lastOrNull() ?: currentDirection
        if (newDirection != lastPlanned && !newDirection.isOpposite(lastPlanned) && inputQueue.size < 2) {
            inputQueue.addLast(newDirection)
        }
    }

    private fun step() {
        val state = _uiState.value
        if (state.status != GameStatus.PLAYING) return

        if (inputQueue.isNotEmpty()) {
            currentDirection = inputQueue.removeFirst()
        }

        val head = state.snake.first()
        var nextX = head.x + currentDirection.dx
        var nextY = head.y + currentDirection.dy

        if (state.isGoThroughWallsEnabled) {
            nextX = (nextX + state.gridWidth) % state.gridWidth
            nextY = (nextY + state.gridHeight) % state.gridHeight
        } else if (nextX !in 0 until state.gridWidth || nextY !in 0 until state.gridHeight) {
            stopPlayTimerAndPersist()
            _uiState.update { it.copy(status = GameStatus.GAME_OVER) }
            return
        }

        val nextHead = GridPoint(nextX, nextY)
        val tail = state.snake.last()
        val tailGrowing = tail in state.digestedFood

        val checkLimit = if (tailGrowing) state.snake.size else state.snake.size - 1
        for (i in 0 until checkLimit) {
            if (state.snake[i] == nextHead) {
                stopPlayTimerAndPersist()
                _uiState.update { it.copy(status = GameStatus.GAME_OVER) }
                return
            }
        }

        val nextSnake = ArrayList<GridPoint>(state.snake.size + if (tailGrowing) 1 else 0).apply {
            add(nextHead)
            addAll(if (tailGrowing) state.snake else state.snake.subList(0, state.snake.size - 1))
        }

        val ateFood = nextHead == state.food
        val nextDigested = if (tailGrowing || ateFood) {
            HashSet(state.digestedFood).apply {
                if (tailGrowing) remove(tail)
                if (ateFood) add(nextHead)
            }
        } else {
            state.digestedFood
        }

        val newScore = if (ateFood) state.score + 1 else state.score
        val newBest = max(state.bestScore, newScore)
        if (newBest > state.bestScore) {
            viewModelScope.launch { repository.saveBestScore(newBest) }
        }

        _uiState.update {
            it.copy(
                snake = nextSnake,
                food = if (ateFood) spawnFood(nextSnake, state.gridWidth, state.gridHeight) else state.food,
                digestedFood = nextDigested,
                score = newScore,
                bestScore = newBest
            )
        }
    }

    private fun spawnFood(snake: List<GridPoint>, width: Int, height: Int): GridPoint {
        val totalCells = width * height
        if (snake.size >= totalCells) return GridPoint(0, 0)

        if (snake.size < totalCells / 2) {
            repeat(16) {
                val candidate = GridPoint(Random.nextInt(width), Random.nextInt(height))
                if (candidate !in snake) return candidate
            }
        }

        val occupied = snake.toHashSet()
        val openCells = ArrayList<GridPoint>(totalCells - occupied.size)
        for (x in 0 until width) {
            for (y in 0 until height) {
                val candidate = GridPoint(x, y)
                if (candidate !in occupied) openCells.add(candidate)
            }
        }
        return if (openCells.isEmpty()) GridPoint(0, 0) else openCells[Random.nextInt(openCells.size)]
    }

    override fun onCleared() {
        gameLoopJob?.cancel()
        playTimerJob?.cancel()
        cooldownTickerJob?.cancel()
        super.onCleared()
    }
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) : LightScreen<Unit, HomeScreenViewModel>(sealedActivity) {

    override val viewModelClass: Class<HomeScreenViewModel>
        get() = HomeScreenViewModel::class.java

    override fun createViewModel(): HomeScreenViewModel {
        return HomeScreenViewModel(lightContext.dataStore)
    }

    @Composable
    override fun Content() {
        val state by viewModel.uiState.collectAsState()

        SnakeScreenContent(
            state = state,
            stateProvider = { viewModel.uiState.value },
            onStartNewGame = { viewModel.startNewGame() },
            onOpenSettings = { viewModel.openSettings() },
            onCloseSettings = { viewModel.closeSettings() },
            onToggleKeypad = { viewModel.toggleKeypad() },
            onToggleGoThroughWalls = { viewModel.toggleGoThroughWalls() },
            onTogglePause = { viewModel.togglePause() },
            onReturnToMenu = { viewModel.returnToMenu() },
            onExitTool = { goBack(Unit) },
            onQueueDirection = { viewModel.queueDirection(it) },
            onUpdateGridDimensions = { w, h -> viewModel.updateGridDimensions(w, h) }
        )
    }
}

@Composable
fun SnakeScreenContent(
    state: SnakeUiState,
    stateProvider: () -> SnakeUiState = { state },
    onStartNewGame: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onCloseSettings: () -> Unit = {},
    onToggleKeypad: () -> Unit = {},
    onToggleGoThroughWalls: () -> Unit = {},
    onTogglePause: () -> Unit = {},
    onReturnToMenu: () -> Unit = {},
    onExitTool: () -> Unit = {},
    onQueueDirection: (Direction) -> Unit = {},
    onUpdateGridDimensions: (Int, Int) -> Unit = { _, _ -> }
) {
    val themeColors by LightThemeController.colors.collectAsState()

    LightTheme(colors = themeColors) {
        val bg = LightThemeTokens.colors.background
        val fg = LightThemeTokens.colors.content

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bg)
        ) {
            when (state.status) {
                GameStatus.MENU -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(1f.gridUnitsAsDp()),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "BEST: ${state.bestScore.toString().padStart(3, '0')}",
                                color = fg,
                                style = pixelTextStyle(13.sp)
                            )

                            LightText(
                                text = state.timerStatusLabel,
                                variant = LightTextVariant.Detail,
                                align = TextAlign.Center,
                                lighten = true
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "SNAKE",
                                color = fg,
                                style = pixelTextStyle(34.sp)
                            )
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            LightMenuAction(
                                label = "New game",
                                enabled = !state.isInCooldown,
                                onClick = onStartNewGame
                            )
                            LightMenuAction("Settings", onOpenSettings)
                            LightMenuAction("Exit", onExitTool)
                        }
                    }
                }

                GameStatus.SETTINGS -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        LightTopBar(
                            leftButton = LightBarButton.LightIcon(
                                icon = LightIcons.BACK,
                                onClick = onCloseSettings,
                            ),
                            center = LightTopBarCenter.Text("Settings"),
                            modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(1f.gridUnitsAsDp()),
                                verticalArrangement = Arrangement.spacedBy(1f.gridUnitsAsDp())
                            ) {
                                LightOsToggleRow("Keypad", state.isKeypadEnabled, onToggleKeypad)
                                LightOsToggleRow(
                                    "Go through walls",
                                    state.isGoThroughWallsEnabled,
                                    onToggleGoThroughWalls
                                )
                            }
                        }
                    }
                }

                GameStatus.PLAYING, GameStatus.PAUSED, GameStatus.GAME_OVER -> {
                    val showKeypad = state.isKeypadEnabled && state.status == GameStatus.PLAYING

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 2.dp, end = 2.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.score.toString().padStart(3, '0'),
                                color = fg,
                                style = pixelTextStyle(13.sp)
                            )

                            if (state.status == GameStatus.PLAYING || state.status == GameStatus.PAUSED) {
                                Text(
                                    text = if (state.status == GameStatus.PLAYING) "PAUSE" else "PAUSED",
                                    color = fg,
                                    style = pixelTextStyle(13.sp),
                                    modifier = Modifier
                                        .lightClickable(onClick = onTogglePause)
                                        .padding(start = 12.dp)
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(if (showKeypad) 0.58f else 1f)
                                .onSizeChanged { size ->
                                    if (size.width > 0 && size.height > 0 && state.status == GameStatus.PLAYING) {
                                        val fixedCols = 20
                                        val computedRows = ((size.height.toFloat() / size.width.toFloat()) * fixedCols)
                                            .roundToInt()
                                            .coerceAtLeast(10)
                                        onUpdateGridDimensions(fixedCols, computedRows)
                                    }
                                }
                                .pointerInput(state.status, state.isKeypadEnabled) {
                                    if (state.status == GameStatus.PLAYING && !state.isKeypadEnabled) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            var totalDx = 0f
                                            var totalDy = 0f
                                            val threshold = 18.dp.toPx()

                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                if (!change.pressed) break

                                                val delta = change.positionChange()
                                                totalDx += delta.x
                                                totalDy += delta.y

                                                if (abs(totalDx) >= threshold || abs(totalDy) >= threshold) {
                                                    val dir = if (abs(totalDx) > abs(totalDy)) {
                                                        if (totalDx > 0) Direction.RIGHT else Direction.LEFT
                                                    } else {
                                                        if (totalDy > 0) Direction.DOWN else Direction.UP
                                                    }
                                                    onQueueDirection(dir)
                                                    change.consume()
                                                    totalDx = 0f
                                                    totalDy = 0f
                                                }
                                            }
                                        }
                                    }
                                }
                        ) {
                            val dashedEffect = remember {
                                PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f)
                            }
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val strokePx = 2.5.dp.toPx()
                                drawRect(
                                    color = fg,
                                    topLeft = Offset(strokePx / 2f, strokePx / 2f),
                                    size = Size(size.width - strokePx, size.height - strokePx),
                                    style = Stroke(
                                        width = strokePx,
                                        pathEffect = if (state.isGoThroughWallsEnabled) dashedEffect else null
                                    )
                                )
                            }

                            if (state.status == GameStatus.PLAYING) {
                                SnakeBoardCanvas(
                                    stateProvider = stateProvider,
                                    foregroundColor = fg,
                                    backgroundColor = bg
                                )
                            }

                            if (state.status == GameStatus.PAUSED) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 24.dp, vertical = 20.dp)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .offset(y = (-44).dp)
                                            .lightClickable(onClick = onTogglePause)
                                            .padding(16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Box(Modifier.width(9.dp).height(34.dp).background(fg))
                                            Box(Modifier.width(9.dp).height(34.dp).background(fg))
                                        }
                                        Spacer(modifier = Modifier.height(18.dp))
                                        Text(
                                            text = "PAUSED",
                                            color = fg,
                                            style = pixelTextStyle(20.sp)
                                        )
                                    }

                                    Column(
                                        modifier = Modifier.align(Alignment.BottomStart),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        LightMenuAction("Resume", onTogglePause)
                                        LightMenuAction("Return to menu", onReturnToMenu)
                                        LightMenuAction("Exit", onExitTool)
                                    }
                                }
                            }

                            if (state.status == GameStatus.GAME_OVER) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 24.dp, vertical = 20.dp)
                                ) {
                                    Text(
                                        text = "GAME OVER",
                                        color = fg,
                                        style = pixelTextStyle(20.sp),
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .offset(y = (-44).dp)
                                    )

                                    Column(
                                        modifier = Modifier.align(Alignment.BottomStart),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        LightMenuAction("Play again", onStartNewGame)
                                        LightMenuAction("Return to menu", onReturnToMenu)
                                        LightMenuAction("Exit", onExitTool)
                                    }
                                }
                            }
                        }

                        if (showKeypad) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(0.42f)
                                    .padding(bottom = 8.dp),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                val btnSize = 42.dp
                                val keyGap = 4.dp

                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(keyGap)
                                ) {
                                    KeypadSquareButton(btnSize, fg) { onQueueDirection(Direction.UP) }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .lightClickable { onQueueDirection(Direction.LEFT) },
                                            contentAlignment = Alignment.CenterEnd
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(btnSize)
                                                    .background(fg)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(btnSize + keyGap * 2))

                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .lightClickable { onQueueDirection(Direction.RIGHT) },
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(btnSize)
                                                    .background(fg)
                                            )
                                        }
                                    }

                                    KeypadSquareButton(btnSize, fg) { onQueueDirection(Direction.DOWN) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SnakeBoardCanvas(
    stateProvider: () -> SnakeUiState,
    foregroundColor: Color,
    backgroundColor: Color
) {
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .padding(3.dp)
    ) {
        val current = stateProvider()
        val cellSize = minOf(size.width / current.gridWidth, size.height / current.gridHeight)
        val boardWidth = cellSize * current.gridWidth
        val boardHeight = cellSize * current.gridHeight
        val offsetX = (size.width - boardWidth) / 2f
        val offsetY = (size.height - boardHeight) / 2f
        val gap = 1.5.dp.toPx()
        val segSize = cellSize - gap * 2

        current.snake.forEach { segment ->
            val segLeft = offsetX + segment.x * cellSize + gap
            val segTop = offsetY + segment.y * cellSize + gap

            drawRect(
                color = foregroundColor,
                topLeft = Offset(segLeft, segTop),
                size = Size(segSize, segSize)
            )

            if (segment in current.digestedFood) {
                drawPixelDiamond(
                    color = backgroundColor,
                    centerX = segLeft + segSize / 2f,
                    centerY = segTop + segSize / 2f,
                    dotSize = segSize / 3f
                )
            }
        }

        val foodLeft = offsetX + current.food.x * cellSize + gap
        val foodTop = offsetY + current.food.y * cellSize + gap
        drawPixelDiamond(
            color = foregroundColor,
            centerX = foodLeft + segSize / 2f,
            centerY = foodTop + segSize / 2f,
            dotSize = segSize / 3f
        )
    }
}

private fun DrawScope.drawPixelDiamond(
    color: Color,
    centerX: Float,
    centerY: Float,
    dotSize: Float
) {
    drawRect(color, Offset(centerX - dotSize / 2f, centerY - dotSize * 1.5f), Size(dotSize, dotSize))
    drawRect(color, Offset(centerX - dotSize / 2f, centerY + dotSize * 0.5f), Size(dotSize, dotSize))
    drawRect(color, Offset(centerX - dotSize * 1.5f, centerY - dotSize / 2f), Size(dotSize, dotSize))
    drawRect(color, Offset(centerX + dotSize * 0.5f, centerY - dotSize / 2f), Size(dotSize, dotSize))
}

@Composable
private fun KeypadSquareButton(size: Dp, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(size)
            .background(color)
            .lightClickable(onClick = onClick)
    )
}

@Composable
private fun LightOsToggleRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LightIcon(
            icon = if (checked) LightIcons.TOGGLE_STATE_ON else LightIcons.TOGGLE_STATE_OFF,
            modifier = Modifier.padding(end = 14.dp)
        )

        LightText(
            text = label,
            variant = LightTextVariant.Copy
        )
    }
}

@Composable
private fun LightMenuAction(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    LightText(
        text = label,
        variant = LightTextVariant.Copy,
        lighten = !enabled,
        modifier = Modifier
            .then(if (enabled) Modifier.lightClickable(onClick = onClick) else Modifier)
            .padding(vertical = 2.dp, horizontal = 2.dp)
    )
}

// ============================================================================
// ANDROID STUDIO COMPOSE PREVIEWS (Light Phone III 1080x1240 @ 3x: 360x413 dp)
// ============================================================================

private val SampleSnake = listOf(
    GridPoint(8, 6),
    GridPoint(8, 7),
    GridPoint(8, 8),
    GridPoint(9, 8),
    GridPoint(10, 8),
    GridPoint(10, 9)
)

@Preview(name = "1. Menu", widthDp = 1080 / 3, heightDp = 1240 / 3)
@Composable
private fun PreviewMenu() {
    SnakeScreenContent(
        state = SnakeUiState(status = GameStatus.MENU, bestScore = 27)
    )
}

@Preview(name = "1b. Menu (Cooldown)", widthDp = 1080 / 3, heightDp = 1240 / 3)
@Composable
private fun PreviewMenuCooldown() {
    SnakeScreenContent(
        state = SnakeUiState(
            status = GameStatus.MENU,
            bestScore = 27,
            remainingPlayMillis = 0L,
            cooldownRemainingMillis = COOLDOWN_MILLIS
        )
    )
}

@Preview(name = "2. Settings", widthDp = 1080 / 3, heightDp = 1240 / 3)
@Composable
private fun PreviewSettings() {
    SnakeScreenContent(
        state = SnakeUiState(
            status = GameStatus.SETTINGS,
            isKeypadEnabled = false,
            isGoThroughWallsEnabled = true
        )
    )
}

@Preview(name = "3. Playing (Swipe + Digestion)", widthDp = 1080 / 3, heightDp = 1240 / 3)
@Composable
private fun PreviewPlayingSwipe() {
    SnakeScreenContent(
        state = SnakeUiState(
            status = GameStatus.PLAYING,
            gridWidth = 20,
            gridHeight = 20,
            snake = SampleSnake,
            food = GridPoint(8, 4),
            digestedFood = setOf(GridPoint(9, 8)),
            score = 14,
            isKeypadEnabled = false,
            isGoThroughWallsEnabled = false
        )
    )
}

@Preview(name = "4. Playing (Keypad + Through Walls)", widthDp = 1080 / 3, heightDp = 1240 / 3)
@Composable
private fun PreviewPlayingKeypad() {
    SnakeScreenContent(
        state = SnakeUiState(
            status = GameStatus.PLAYING,
            gridWidth = 20,
            gridHeight = 13,
            snake = listOf(
                GridPoint(8, 5),
                GridPoint(8, 6),
                GridPoint(8, 7),
                GridPoint(9, 7),
                GridPoint(10, 7),
                GridPoint(10, 8)
            ),
            food = GridPoint(8, 3),
            digestedFood = setOf(GridPoint(9, 7)),
            score = 14,
            isKeypadEnabled = true,
            isGoThroughWallsEnabled = true
        )
    )
}

@Preview(name = "5. Paused", widthDp = 1080 / 3, heightDp = 1240 / 3)
@Composable
private fun PreviewPaused() {
    SnakeScreenContent(
        state = SnakeUiState(
            status = GameStatus.PAUSED,
            score = 14,
            isKeypadEnabled = true
        )
    )
}

@Preview(name = "6. Game Over", widthDp = 1080 / 3, heightDp = 1240 / 3)
@Composable
private fun PreviewGameOver() {
    SnakeScreenContent(
        state = SnakeUiState(
            status = GameStatus.GAME_OVER,
            score = 14,
            isKeypadEnabled = true
        )
    )
}