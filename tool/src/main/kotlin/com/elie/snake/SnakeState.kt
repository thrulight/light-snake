package com.elie.snake

import kotlin.math.ceil

const val MAX_PLAY_MILLIS = 15 * 60 * 1000L       // 15 minutes
const val COOLDOWN_MILLIS = 4 * 60 * 60 * 1000L   // 4 hours

enum class Direction(val dx: Int, val dy: Int) {
    UP(0, -1),
    DOWN(0, 1),
    LEFT(-1, 0),
    RIGHT(1, 0);

    fun isOpposite(other: Direction): Boolean = dx == -other.dx && dy == -other.dy
}

enum class GameStatus {
    MENU,
    SETTINGS,
    PLAYING,
    PAUSED,
    GAME_OVER
}

data class GridPoint(val x: Int, val y: Int)

data class SnakeUiState(
    val gridWidth: Int = 20,
    val gridHeight: Int = 20,
    val snake: List<GridPoint> = listOf(GridPoint(10, 10), GridPoint(9, 10), GridPoint(8, 10)),
    val food: GridPoint = GridPoint(14, 10),
    val digestedFood: Set<GridPoint> = emptySet(),
    val score: Int = 0,
    val bestScore: Int = 0,
    val status: GameStatus = GameStatus.MENU,
    val isKeypadEnabled: Boolean = false,
    val isGoThroughWallsEnabled: Boolean = false,
    val remainingPlayMillis: Long = MAX_PLAY_MILLIS,
    val cooldownRemainingMillis: Long = 0L
) {
    val isInCooldown: Boolean
        get() = cooldownRemainingMillis > 0L

    val timerStatusLabel: String
        get() = if (isInCooldown) {
            val totalMinutes = ceil(cooldownRemainingMillis / 60_000.0).toLong().coerceAtLeast(1L)
            val hours = totalMinutes / 60L
            val mins = totalMinutes % 60L
            val timeStr = when {
                hours > 0 && mins > 0 -> "${hours}h ${mins}m"
                hours > 0 -> "${hours}h"
                else -> "${mins}m"
            }
            "$timeStr left before playing again"
        } else {
            val minsLeft = ceil(remainingPlayMillis / 60_000.0).toLong().coerceIn(1L, 15L)
            "${minsLeft}m left"
        }
}