package com.termux.terminal;

/** What this app adds to the terminal: links, whole frames, focus reports, Shift+Enter. */
public class ShellAppTest extends TerminalTestCase {

    private String link(int x, int y) {
        return mTerminal.getScreen().getLinkAt(x, y);
    }

    public void testLinks() {
        withTerminalSized(12, 3).enterString("a\033]8;;https://example.com/x;y\033\\bc\033]8;;\033\\d");
        assertLineIs(0, "abcd        ");
        assertNull(link(0, 0));
        assertEquals("https://example.com/x;y", link(1, 0));
        assertEquals("https://example.com/x;y", link(2, 0));
        assertNull(link(3, 0));
        enterString("\033[1;1H\033[1P"); // delete a character: the link moves with its text
        assertEquals("https://example.com/x;y", link(0, 0));
        assertNull(link(2, 0));
        enterString("\033[1;1HZ"); // written over
        assertNull(link(0, 0));
        enterString("\033[2J");
        assertNull(link(1, 0));
        assertNull(link(99, 0));
        assertNull(link(0, 99));
        assertNull(link(0, -99));
    }

    public void testLinkScrollsWithItsRow() {
        withTerminalSized(6, 3).enterString("\033]8;id=1;file:///a\007ab\033]8;;\007\r\n2\r\n3\r\n4");
        assertEquals("file:///a", link(0, -1));
        assertNull(link(0, 0));
    }

    public void testWholeFrames() {
        withTerminalSized(6, 3);
        assertFalse(mTerminal.isDrawingFrame());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;2$y");
        enterString("\033[?2026h");
        assertTrue(mTerminal.isDrawingFrame());
        enterString("x\033[?2026l");
        assertFalse(mTerminal.isDrawingFrame());
        assertLineIs(0, "x     ");
    }

    public void testFocus() {
        withTerminalSized(6, 3);
        mTerminal.reportFocus(true);
        assertEquals("", mOutput.getOutputAndClear());
        enterString("\033[?1004h");
        mTerminal.reportFocus(true);
        mTerminal.reportFocus(false);
        assertEquals("\033[I\033[O", mOutput.getOutputAndClear());
    }

    public void testShiftEnter() {
        assertEquals("\r", KeyHandler.getCode(android.view.KeyEvent.KEYCODE_ENTER, 0, false, false));
        assertEquals("\033\r", KeyHandler.getCode(android.view.KeyEvent.KEYCODE_ENTER, KeyHandler.KEYMOD_SHIFT, false, false));
    }
}
