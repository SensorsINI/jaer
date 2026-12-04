package net.sf.jaer.graphics;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

public class JumpMarkerHitTest {

    @Test
    public void clickOnTickSelectsIt() {
        int[] xs = {100, 400, 700};
        assertArrayEquals(new int[]{1},
                AePlayerAdvancedControlsPanel.jumpMarkerTickAt(408, xs, 16, 3));
    }

    @Test
    public void missDoesNotSelect() {
        int[] xs = {100, 400};
        assertArrayEquals(new int[0],
                AePlayerAdvancedControlsPanel.jumpMarkerTickAt(440, xs, 16, 3));
    }

    @Test
    public void samePixelTickClearsEveryCollapsedMarker() {
        int[] xs = {200, 201, 500};
        assertArrayEquals(new int[]{0, 1},
                AePlayerAdvancedControlsPanel.jumpMarkerTickAt(200, xs, 16, 3));
    }

    @Test
    public void emptyIsNone() {
        assertArrayEquals(new int[0],
                AePlayerAdvancedControlsPanel.jumpMarkerTickAt(10, new int[0], 16, 3));
    }
}
