package com.hbcao.rcode.state

/**
 * Identity of one bottom action-bar button (T-0028, T-0033).
 *
 * The enum replaces the string literals that used to identify the 16 buttons, so a
 * hardware key can light "the same button" without duplicating a `row1_*` / `row2_*`
 * list in the editor (T-0033). [tag] is the stable `testTag` the instrumented tests
 * locate buttons by and must not be renamed.
 */
enum class ActionBarItemId(
    val tag: String,
) {
    Ctrl("row1_0"),
    Tab("row1_1"),
    Shift("row1_2"),
    Undo("row1_3"),
    Redo("row1_4"),
    Search("row1_5"),
    Save("row1_6"),
    More("row1_7"),
    MoveLeft("row2_0"),
    MoveRight("row2_1"),
    MoveUp("row2_2"),
    MoveDown("row2_3"),
    BraceOpen("row2_4"),
    BraceClose("row2_5"),
    BracketOpen("row2_6"),
    BracketClose("row2_7"),
}
