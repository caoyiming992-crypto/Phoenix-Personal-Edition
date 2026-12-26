package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;

/** Colors by role for the Addon pages; camera overlays keep a dark surface over the live image. */
public final class PhoenixUi {
    public static final class Colors {
        public final int ink, secondary, accent, page, surface, line, selection, ripple;

        private Colors(int ink, int secondary, int accent, int page, int surface, int line, int selection, int ripple) {
            this.ink = ink;
            this.secondary = secondary;
            this.accent = accent;
            this.page = page;
            this.surface = surface;
            this.line = line;
            this.selection = selection;
            this.ripple = ripple;
        }
    }

    private static final Colors LIGHT = new Colors(0xff192820, 0xff526459, 0xff235943, 0xffeff3ef,
            0xfffcfefc, 0xffd7e2d9, 0xffdcece2, 0x21427558);
    private static final Colors DARK = new Colors(0xffeff5f1, 0xffb9c8bf, 0xffb0ddc8, 0xff131916,
            0xff202a24, 0xff3a4c41, 0xff263d32, 0x356fa48a);

    private PhoenixUi() {}

    public static boolean dark(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    public static Colors colors(Context context) { return dark(context) ? DARK : LIGHT; }

    public static GradientDrawable surface(Context context, int fill, int stroke, int radius) {
        GradientDrawable face = PaletteAppearance.rounded(context, fill, radius);
        if (stroke != Color.TRANSPARENT) face.setStroke(PaletteAppearance.dp(context, 1), stroke);
        return face;
    }

    public static RippleDrawable action(Context context, Colors colors, boolean primary) {
        return new RippleDrawable(ColorStateList.valueOf(colors.ripple),
                surface(context, primary ? colors.selection : colors.surface, colors.line, 12), null);
    }
}
