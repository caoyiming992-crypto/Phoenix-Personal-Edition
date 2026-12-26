package org.phoenixpersonal.gr.palette;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import org.phoenixpersonal.gr.color.ColorParams;
import org.phoenixpersonal.gr.palette.PaletteAppearance.Mark;

final class PaletteAdvanced extends LinearLayout {
    private static final String[] GROUPS = {"亮度", "色彩", "HSL", "分级", "曲线", "玻璃", "配方"};
    private static final String[] LIGHT = {"曝光外观", "高光", "阴影", "白位", "黑位", "影调"};
    private static final int[] LIGHT_KEYS = {ColorParams.EXPOSURE, ColorParams.HIGHLIGHTS, ColorParams.SHADOWS,
            ColorParams.WHITES, ColorParams.BLACKS, ColorParams.TONALITY};
    private static final String[] COLOR = {"色彩浓度", "色温", "色调", "自然饱和度"};
    private static final int[] COLOR_KEYS = {ColorParams.SATURATION, ColorParams.TEMPERATURE,
            ColorParams.TINT, ColorParams.VIBRANCE};
    private static final String[] HSL = {"红", "橙", "黄", "绿", "青", "蓝", "紫", "洋红"};
    private static final String[] HSL_PARTS = {"色相", "饱和度", "明度"};
    private static final String[] GRADE = {"阴影", "中间调", "高光"};
    private static final String[] GRADE_PARTS = {"冷暖", "色偏", "明度"};
    private static final String[] CURVE = {"亮度", "红", "绿", "蓝"};

    private static final int GROUP_CURVE = 4;
    private static final int GROUP_GLASS = 5;
    private static final int GROUP_RECIPES = 6;

    private final PaletteDock dock;
    private final Supplier<View> recipes;
    private final FrameLayout body;
    private final TextView[] groupTabs;
    private TextView[] choices;
    private String[] optionTitles;
    private int group, selection;
    private SeekBar slider;
    private TextView level;
    private PaletteCurve curve;

    PaletteAdvanced(PaletteDock dock, Runnable quick, Runnable close, Runnable quality, Supplier<View> recipes) {
        super(dock.getContext());
        this.dock = dock;
        this.recipes = recipes;
        setOrientation(VERTICAL);
        setPadding(dp(4), 0, dp(4), dp(4));

        LinearLayout controls = new LinearLayout(getContext());
        controls.setGravity(Gravity.CENTER_VERTICAL);
        addView(controls, new LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
        controls.addView(icon(Mark.BACK, "返回快速调色", quick), target());
        HorizontalScrollView groupRail = rail(getContext());
        controls.addView(groupRail, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        groupTabs = tabs(groupRail, GROUPS, dock.temporarySession() ? GROUP_GLASS :
                recipes == null ? GROUP_RECIPES : GROUPS.length, this::chooseGroup);
        if (quality != null) {
            TextView label = PaletteAppearance.label(getContext(), 12);
            label.setText("画质");
            View button = PaletteElasticPress.wrap(label);
            button.setContentDescription("高级画质");
            button.setOnClickListener(view -> quality.run());
            controls.addView(button, target());
        }
        controls.addView(icon(Mark.FOLD, "收起调色盘", close), target());

        body = new FrameLayout(getContext());
        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        chooseGroup(0);
    }

    private void chooseGroup(int next) {
        group = next;
        selection = 0;
        select(groupTabs, next);
        body.removeAllViews();
        slider = null;
        level = null;
        curve = null;
        if (group == GROUP_GLASS) {
            LinearLayout controls = new LinearLayout(getContext());
            controls.setOrientation(VERTICAL);
            android.widget.Button settings = new android.widget.Button(getContext());
            settings.setText("相机界面设置");
            settings.setOnClickListener(v -> dock.openSettings());
            controls.addView(settings, new LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
            ScrollView scroller = new ScrollView(getContext());
            scroller.addView(controls);
            body.addView(scroller, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            return;
        }
        if (group == GROUP_RECIPES) {
            View recipePane = recipes.get();
            if (recipePane != null) {
                body.addView(recipePane, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            } else {
                TextView unavailable = PaletteAppearance.label(getContext(), 12);
                unavailable.setText("当前拍摄模式无法读取配方");
                body.addView(unavailable, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            }
            return;
        }

        LinearLayout area = new LinearLayout(getContext());
        area.setOrientation(VERTICAL);
        ScrollView scroll = new ScrollView(getContext());
        scroll.setFillViewport(true);
        area.setMinimumHeight(dp(96));
        scroll.addView(area, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        body.addView(scroll, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        HorizontalScrollView optionRail = rail(getContext());
        area.addView(optionRail, new LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
        optionTitles = options();
        choices = tabs(optionRail, optionTitles, optionTitles.length, this::chooseOption);

        if (group == GROUP_CURVE) {
            curve = new PaletteCurve(getContext(), dock);
            area.addView(curve, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        } else {
            LinearLayout editor = new LinearLayout(getContext());
            editor.setGravity(Gravity.CENTER_VERTICAL);
            area.addView(editor, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
            level = PaletteAppearance.label(getContext(), 12);
            editor.addView(level, new LayoutParams(dp(47), LayoutParams.MATCH_PARENT));
            slider = PaletteAppearance.slider(getContext());
            slider.setMax(200);
            editor.addView(slider, new LayoutParams(0, dp(48), 1));
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser) dock.submit(dock.current().with(key(), (progress - 100) / 100f));
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) {}
            });
            editor.addView(icon(Mark.RESET, "清除所有调色增量，保留滤镜与强度", dock::resetAdjustments), target());
        }
        chooseOption(0);
    }

    private void chooseOption(int index) {
        selection = index;
        select(choices, index);
        if (slider != null) slider.setContentDescription(optionTitles[index]);
        syncValues();
    }

    void syncValues() {
        ColorParams params = dock.current();
        if (slider != null) {
            float value = params.get(key());
            slider.setProgress(Math.round((value + 1) * 100));
            level.setText(PaletteDock.signed(value));
        }
        if (curve != null) curve.sync(selection, params);
    }

    private int key() {
        switch (group) {
            case 0: return LIGHT_KEYS[selection];
            case 1: return COLOR_KEYS[selection];
            case 2: return ColorParams.hsl(selection / 3, selection % 3);
            case 3: return ColorParams.grading(selection / 3, selection % 3);
            default: throw new IllegalStateException("Group does not have a slider");
        }
    }

    private String[] options() {
        switch (group) {
            case 0: return LIGHT;
            case 1: return COLOR;
            case 2: return combined(HSL, HSL_PARTS);
            case 3: return combined(GRADE, GRADE_PARTS);
            case GROUP_CURVE: return CURVE;
            default: throw new IllegalStateException("Group does not have options");
        }
    }

    private static String[] combined(String[] zones, String[] parts) {
        String[] labels = new String[zones.length * parts.length];
        int i = 0;
        for (String zone : zones) for (String part : parts) labels[i++] = zone + " · " + part;
        return labels;
    }

    private static HorizontalScrollView rail(Context context) {
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(false);
        scroll.setClipToPadding(true);
        return scroll;
    }

    private TextView[] tabs(HorizontalScrollView rail, String[] titles, int count, IntConsumer action) {
        LinearLayout tabs = new LinearLayout(getContext());
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        rail.addView(tabs, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        TextView[] views = new TextView[count];
        for (int i = 0; i < count; i++) {
            int index = i;
            TextView tab = PaletteAppearance.label(getContext(), 12);
            tab.setText(titles[i]);
            tab.setMaxWidth(dp(118));
            tab.setEllipsize(TextUtils.TruncateAt.END);
            tab.setMinWidth(dp(48));
            tab.setPadding(dp(8), 0, dp(8), 0);
            tab.setFocusable(true);
            tab.setOnClickListener(view -> action.accept(index));
            tabs.addView(tab, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
            views[i] = tab;
        }
        return views;
    }

    private void select(TextView[] tabs, int index) {
        for (int i = 0; i < tabs.length; i++) {
            TextView view = tabs[i];
            boolean active = i == index;
            view.setSelected(active);
            view.setTextColor(active ? PaletteAppearance.ACCENT : PaletteAppearance.MUTED);
            view.setBackground(PaletteAppearance.touch(getContext(), active ? PaletteAppearance.SURFACE : 0, 15));
        }
    }

    private View icon(Mark mark, String text, Runnable action) {
        return PaletteDock.icon(getContext(), mark, text, action);
    }

    private LayoutParams target() { return new LayoutParams(dp(48), dp(48)); }
    private int dp(int value) { return PaletteAppearance.dp(getContext(), value); }
}
