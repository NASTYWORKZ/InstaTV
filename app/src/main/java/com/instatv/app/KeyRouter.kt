package com.instatv.app

enum class Panel { NONE, MENU, COMMENTS }          // MENU = left, COMMENTS = right

data class UiState(val panel: Panel = Panel.NONE, val pointer: Boolean = false)

enum class Key { LEFT, RIGHT, UP, DOWN, OK, OK_LONG, BACK, PLAY_PAUSE, REWIND, FAST_FORWARD, MENU }

enum class Action {
    NEXT_REEL, PREV_REEL, TOGGLE_PLAY,
    OPEN_COMMENTS, OPEN_MENU, CLOSE_PANEL,
    PANEL_NAV,            // let Android focus handling move within the open panel
    PANEL_NAV_OR_CLOSE,   // move focus within the panel; close it if focus cannot move that way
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
                // Pressing toward the video closes the panel.
                Key.RIGHT -> if (state.panel == Panel.MENU) Action.CLOSE_PANEL else Action.PANEL_NAV
                Key.LEFT -> if (state.panel == Panel.COMMENTS) Action.PANEL_NAV_OR_CLOSE else Action.PANEL_NAV
                Key.PLAY_PAUSE -> Action.TOGGLE_PLAY
                else -> Action.PANEL_NAV
            }
        }
        return when (key) {
            Key.DOWN, Key.FAST_FORWARD -> Action.NEXT_REEL
            Key.UP, Key.REWIND -> Action.PREV_REEL
            Key.RIGHT -> Action.OPEN_COMMENTS
            Key.LEFT -> Action.OPEN_MENU
            Key.OK, Key.PLAY_PAUSE -> Action.TOGGLE_PLAY
            Key.BACK -> Action.PAGE_BACK
            Key.OK_LONG, Key.MENU -> Action.TOGGLE_POINTER
        }
    }
}
