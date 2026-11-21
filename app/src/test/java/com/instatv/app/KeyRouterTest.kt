package com.instatv.app

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyRouterTest {
    private val none = UiState()
    private val menu = UiState(panel = Panel.MENU)
    private val comments = UiState(panel = Panel.COMMENTS)
    private val panels = listOf(menu, comments)
    private val pointerStates = listOf(
        UiState(pointer = true),
        UiState(panel = Panel.MENU, pointer = true),
        UiState(panel = Panel.COMMENTS, pointer = true),
    )

    private fun check(state: UiState, key: Key, expected: Action) =
        assertEquals("$state + $key", expected, KeyRouter.route(state, key))

    @Test fun noneDownIsNextReel() = check(none, Key.DOWN, Action.NEXT_REEL)
    @Test fun noneFastForwardIsNextReel() = check(none, Key.FAST_FORWARD, Action.NEXT_REEL)
    @Test fun noneUpIsPrevReel() = check(none, Key.UP, Action.PREV_REEL)
    @Test fun noneRewindIsPrevReel() = check(none, Key.REWIND, Action.PREV_REEL)
    @Test fun noneRightOpensComments() = check(none, Key.RIGHT, Action.OPEN_COMMENTS)
    @Test fun noneLeftOpensMenu() = check(none, Key.LEFT, Action.OPEN_MENU)
    @Test fun noneOkTogglesPlay() = check(none, Key.OK, Action.TOGGLE_PLAY)
    @Test fun nonePlayPauseTogglesPlay() = check(none, Key.PLAY_PAUSE, Action.TOGGLE_PLAY)
    @Test fun noneBackIsPageBack() = check(none, Key.BACK, Action.PAGE_BACK)

    @Test fun panelUpDownOkArePanelNav() {
        for (s in panels) for (k in listOf(Key.UP, Key.DOWN, Key.OK)) {
            check(s, k, Action.PANEL_NAV)
        }
    }

    @Test fun towardTheVideoClosesOrNavigates() {
        check(menu, Key.RIGHT, Action.CLOSE_PANEL)
        check(menu, Key.LEFT, Action.PANEL_NAV)
        check(comments, Key.LEFT, Action.PANEL_NAV_OR_CLOSE)
        check(comments, Key.RIGHT, Action.PANEL_NAV)
    }

    @Test fun panelBackClosesPanel() {
        for (s in panels) check(s, Key.BACK, Action.CLOSE_PANEL)
    }

    @Test fun panelPlayPauseTogglesPlay() {
        for (s in panels) check(s, Key.PLAY_PAUSE, Action.TOGGLE_PLAY)
    }

    @Test fun panelRewindFastForwardNeverChangeReel() {
        for (s in panels) {
            check(s, Key.REWIND, Action.PANEL_NAV)
            check(s, Key.FAST_FORWARD, Action.PANEL_NAV)
        }
    }

    @Test fun anyStateWithoutPointerOkLongAndMenuTogglePointer() {
        for (s in listOf(none, menu, comments)) {
            check(s, Key.OK_LONG, Action.TOGGLE_POINTER)
            check(s, Key.MENU, Action.TOGGLE_POINTER)
        }
    }

    @Test fun pointerDpadMovesPointer() {
        for (s in pointerStates) for (k in listOf(Key.LEFT, Key.RIGHT, Key.UP, Key.DOWN)) {
            check(s, k, Action.POINTER_MOVE)
        }
    }

    @Test fun pointerOkClicks() {
        for (s in pointerStates) check(s, Key.OK, Action.POINTER_CLICK)
    }

    @Test fun pointerBackOkLongMenuTogglePointer() {
        for (s in pointerStates) for (k in listOf(Key.BACK, Key.OK_LONG, Key.MENU)) {
            check(s, k, Action.TOGGLE_POINTER)
        }
    }

    @Test fun noKeyInAPanelChangesTheReel() {
        for (s in panels) for (k in Key.values()) {
            val a = KeyRouter.route(s, k)
            assert(a != Action.NEXT_REEL && a != Action.PREV_REEL) { "$s + $k -> $a" }
        }
    }
}
