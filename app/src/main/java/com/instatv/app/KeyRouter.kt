package com.instatv.app

enum class Panel { NONE, MENU, COMMENTS }          // MENU = left, COMMENTS = right

data class UiState(val panel: Panel = Panel.NONE, val pointer: Boolean = false)

enum class Key { LEFT, RIGHT, UP, DOWN, OK, OK_LONG, BACK, PLAY_PAUSE, REWIND, FAST_FORWARD, MENU }

enum class Action {
    NEXT_REEL, PREV_REEL, TOGGLE_PLAY,
    OPEN_COMMENTS, OPEN_MENU, CLOSE_PANEL,
    PANEL_NAV,            // let Android focus handling move within the open panel
    POINTER_MOVE, POINTER_CLICK, TOGGLE_POINTER,
    PAGE_BACK             // WebView back, or exit if it cannot go back
}

object KeyRouter {
    fun route(state: UiState, key: Key): Action {
        if (key == Key.OK_LONG || key == Key.MENU) return Action.TOGGLE_POINTER
        if (state.pointer) {
            when (key) {
                Key.LEFT, Key.RIGHT, Key.UP, Key.DOWN -> return Action.POINTER_MOVE
                Key.OK -> return Action.POINTER_CLICK
                Key.BACK -> return Action.TOGGLE_POINTER
                else -> Unit  // media keys fall through to normal routing
            }
        }
        if (state.panel != Panel.NONE) {
            return when (key) {
                Key.BACK -> Action.CLOSE_PANEL
                Key.PLAY_PAUSE -> Action.TOGGLE_PLAY
                else -> Action.PANEL_NAV
            }
        }
        return when (key) {
            Key.RIGHT, Key.FAST_FORWARD -> Action.NEXT_REEL
            Key.LEFT, Key.REWIND -> Action.PREV_REEL
            Key.DOWN -> Action.OPEN_COMMENTS
            Key.UP -> Action.OPEN_MENU
            Key.OK, Key.PLAY_PAUSE -> Action.TOGGLE_PLAY
            Key.BACK -> Action.PAGE_BACK
            Key.OK_LONG, Key.MENU -> Action.TOGGLE_POINTER
        }
    }
}
