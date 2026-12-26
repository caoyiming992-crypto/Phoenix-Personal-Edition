package org.phoenixpersonal.gr.capture;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputFilter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executor;
import org.phoenixpersonal.gr.color.ColorRecipe;
import org.phoenixpersonal.gr.color.ColorRecipeStore;

/** Organizes references in the library. Embedded and OEM LUT files remain intact. */
public final class CatalogOrganizer {
    private CatalogOrganizer() {}

    public static String label(ColorRecipeStore store, ColorRecipe r) {
        String group = store.groupOf(r.id);
        return (store.isFavorite(r.id) ? "★ " : "") + (group.isEmpty() ? "" : group + " · ") + r.name;
    }

    public static void open(Activity a, ColorRecipeStore store, Executor io, Runnable refresh) {
        List<ColorRecipe> all = store.recipes(true);
        String[] labels = new String[all.size()];
        for (int i=0; i<all.size(); i++) {
            ColorRecipe r = all.get(i);
            labels[i] = (store.hidden(r.id) ? "已隐藏 · " : "") + label(store,r);
        }
        new AlertDialog.Builder(a).setTitle("整理配方列表").setItems(labels, (d,index) -> {
            ColorRecipe r = all.get(index);
            LinearLayout column = new LinearLayout(a);
            column.setOrientation(LinearLayout.VERTICAL);
            int pad=Math.round(20*a.getResources().getDisplayMetrics().density);
            column.setPadding(pad,0,pad,0);
            EditText group=new EditText(a);
            group.setSingleLine();
            group.setHint("分组名称");
            group.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
            group.setText(store.groupOf(r.id));
            column.addView(group);
            CheckBox favorite=new CheckBox(a), hidden=new CheckBox(a);
            favorite.setText("收藏并排在列表前面");
            favorite.setChecked(store.isFavorite(r.id));
            hidden.setText("在配方列表隐藏");
            hidden.setChecked(store.hidden(r.id));
            column.addView(favorite);
            column.addView(hidden);
            new AlertDialog.Builder(a).setTitle(r.name).setView(column).setNegativeButton(android.R.string.cancel,null)
                    .setPositiveButton("保存",(dialog,which) -> {
                        String name=group.getText().toString();
                        boolean hide=hidden.isChecked(), star=favorite.isChecked();
                        io.execute(() -> {
                            try {
                                store.organize(r.id,name,hide,star);
                                a.runOnUiThread(() -> { if (!a.isDestroyed()) refresh.run(); });
                            } catch (IOException | IllegalArgumentException e) {
                                a.runOnUiThread(() -> Toast.makeText(a,e.toString(),Toast.LENGTH_LONG).show());
                            }
                        });
                    }).show();
        }).setNegativeButton(android.R.string.cancel,null).show();
    }
}
