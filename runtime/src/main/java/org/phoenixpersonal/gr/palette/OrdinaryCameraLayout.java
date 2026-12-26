package org.phoenixpersonal.gr.palette;

import org.phoenixpersonal.gr.palette.PaletteLayout.Bounds;
import org.phoenixpersonal.gr.palette.PaletteLayout.PreviewFit;

/** Fit the complete native take without changing the OEM controls' drawing or hit coordinates. */
final class OrdinaryCameraLayout {
    private OrdinaryCameraLayout() {}

    static PreviewFit partition(Bounds source, Bounds safe, Bounds top, Bounds lens, Bounds strip,
                                Bounds shutter, Bounds auxiliary, float density) {
        if (source == null || safe == null || top == null || lens == null || strip == null || shutter == null
                || source.width() <= 0 || source.height() <= 0) return null;
        int gap = Math.max(1, Math.round(6 * density));
        int left = Math.max(source.left, safe.left + gap);
        int right = Math.min(source.right, safe.right - gap);
        int upper = Math.max(source.top, safe.top + gap);
        int lower = Math.min(source.bottom, safe.bottom - gap);
        if (safe.width() <= safe.height()) {
            upper = Math.max(upper, top.bottom + gap);
            int clearBottom = Math.min(lower, Math.min(shutter.top, Math.min(lens.top, strip.top)) - gap);
            if (auxiliary != null && auxiliary.top > upper) clearBottom = Math.min(clearBottom, auxiliary.top - gap);
            // Short 9:16 windows cannot fit all three lower control rows under the entire frame.
            // First keep the zoom/mode rows in their native overlay positions. Reserve the shutter
            // row whenever the full frame can still be shown at the selected style preview width.
            int captureBottom = Math.min(lower, shutter.top - gap);
            int minimumHeight = (int)Math.ceil(source.height() * PaletteLayout.STYLE_PARTITION_SCALE);
            if (clearBottom - upper >= minimumHeight) lower = clearBottom;
            else if (captureBottom - upper >= minimumHeight) lower = captureBottom;
        } else {
            // A landscape OEM may rotate its side rails or keep horizontal bars. Inspect each one.
            for (Bounds control : new Bounds[]{top, lens, strip, shutter, auxiliary}) {
                if (control == null) continue;
                int cx = (safe.left + safe.right) / 2, cy = (safe.top + safe.bottom) / 2;
                if (control.bottom < cy && control.width() > control.height() * 2) upper = Math.max(upper, control.bottom + gap);
                else if (control.top > cy && control.width() > control.height() * 2) lower = Math.min(lower, control.top - gap);
                else if (control.left >= cx) right = Math.min(right, control.left - gap);
                else if (control.right <= cx) left = Math.max(left, control.right + gap);
                else return null;
            }
        }
        float scale = Math.min(1f, Math.min((right - left) / (float)source.width(), (lower - upper) / (float)source.height()));
        if (scale < PaletteLayout.STYLE_PARTITION_SCALE) return null;
        PreviewFit fit = new PreviewFit();
        fit.set(source, (left + right - source.width() * scale) * .5f,
                (upper + lower - source.height() * scale) * .5f, scale);
        return fit;
    }

    static void blend(PreviewFit normal, PreviewFit style, float progress, PreviewFit destination) {
        float remaining = 1 - Math.max(0f, Math.min(1f, progress));
        destination.set(style.source, style.left + (normal.left - style.source.left) * remaining,
                style.top + (normal.top - style.source.top) * remaining, style.scale + (normal.scale - 1f) * remaining);
    }
}
