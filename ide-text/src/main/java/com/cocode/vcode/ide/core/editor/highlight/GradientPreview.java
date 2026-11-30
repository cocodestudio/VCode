package com.cocode.vcode.ide.core.editor.highlight;

/**
 * Immutable representation of a CSS gradient color preview for drawing inside the code editor.
 * Supports linear, radial, and conic gradients with directional angles, stop colors, and positions.
 */
public final class GradientPreview {

    public static final int TYPE_LINEAR = 0;
    public static final int TYPE_RADIAL = 1;
    public static final int TYPE_CONIC = 2;

    public final int type;
    public final int[] colors;
    public final float[] positions;
    public final float angleDegrees;
    public final boolean repeating;

    public GradientPreview(int type, int[] colors, float[] positions, float angleDegrees, boolean repeating) {
        this.type = type;
        this.colors = (colors != null && colors.length >= 2)
                ? colors
                : (colors != null && colors.length == 1
                ? new int[]{colors[0], colors[0]}
                : new int[]{0xFF000000, 0xFFFFFFFF});
        this.positions = positions;
        this.angleDegrees = angleDegrees;
        this.repeating = repeating;
    }
}
