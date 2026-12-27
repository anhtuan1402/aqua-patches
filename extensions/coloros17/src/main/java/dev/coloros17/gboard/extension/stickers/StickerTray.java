package dev.coloros17.gboard.extension.stickers;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.function.Consumer;

final class StickerTray extends LinearLayout {
    private final GridView grid;
    private final TextView empty;
    private final boolean vietnamese;
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(48);
    final TextView action;

    static int dp(Context c, int size) {
        return Math.round(c.getResources().getDisplayMetrics().density * size);
    }

    String label(String vi, String en) { return vietnamese ? vi : en; }

    StickerTray(Context c, boolean manager, Runnable close, Runnable add, Consumer<File> select) {
        super(c);
        vietnamese = "vi".equals(c.getResources().getConfiguration().getLocales().get(0).getLanguage());
        setOrientation(VERTICAL);
        setClickable(true);
        setBackgroundColor(0xff18212c);
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        addView(bar, new LayoutParams(-1, dp(c, 48)));
        TextView back = button("×", close);
        back.setTextSize(24);
        back.setContentDescription(label("Đóng", "Close"));
        bar.addView(back, new LayoutParams(dp(c, 48), -1));
        TextView title = button(manager ? label("Chạm để xóa", "Tap to delete") : "Aqua Stickers", null);
        title.setTextColor(0xffffffff);
        bar.addView(title, new LayoutParams(0, -1, 1));
        action = button(manager ? label("＋ Thêm", "＋ Add") : label("＋ Quản lý", "＋ Manage"), add);
        bar.addView(action, new LayoutParams(-2, -1));
        empty = button(label("Thêm ảnh từ thư viện", "Add images from gallery"), add);
        empty.setVisibility(GONE);
        addView(empty, new LayoutParams(-1, 0, 1));
        grid = new GridView(c);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(c, 76));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setOnItemClickListener((parent, view, position, id) ->
                select.accept((File) parent.getItemAtPosition(position)));
        addView(grid, new LayoutParams(-1, 0, 1));
    }

    private TextView button(String text, Runnable click) {
        TextView v = new TextView(getContext());
        v.setGravity(Gravity.CENTER);
        v.setTextSize(15);
        v.setTextColor(0xff83e5ef);
        v.setText(text);
        int inset = dp(getContext(), 10);
        v.setPadding(inset, 0, inset, 0);
        if (click != null) v.setOnClickListener(view -> click.run());
        return v;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refresh();
    }

    void refresh() {
        Context app = getContext().getApplicationContext();
        StickerStore.IO.execute(() -> {
            File[] files = StickerStore.list(app);
            StickerStore.MAIN.post(() -> {
                if (!isAttachedToWindow()) return;
                grid.setVisibility(files.length == 0 ? GONE : VISIBLE);
                empty.setVisibility(files.length == 0 ? VISIBLE : GONE);
                grid.setAdapter(new BaseAdapter() {
                    public int getCount() { return files.length; }
                    public File getItem(int i) { return files[i]; }
                    public long getItemId(int i) { return i; }
                    public View getView(int i, View old, ViewGroup parent) {
                        ImageView cell = (ImageView) old;
                        if (cell == null) {
                            cell = new ImageView(parent.getContext());
                            cell.setLayoutParams(new AbsListView.LayoutParams(-1, dp(getContext(), 76)));
                            int p = dp(getContext(), 6);
                            cell.setPadding(p, p, p, p);
                            cell.setScaleType(ImageView.ScaleType.FIT_CENTER);
                        }
                        cell.setContentDescription("Sticker " + (i + 1));
                        bind(cell, files[i].getPath());
                        return cell;
                    }
                });
            });
        });
    }

    private static void bind(ImageView cell, String path) {
        cell.setTag(path);
        Bitmap cached = CACHE.get(path);
        cell.setImageBitmap(cached);
        if (cached != null) return;
        StickerStore.IO.execute(() -> {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 4;
            Bitmap bitmap = BitmapFactory.decodeFile(path, options);
            if (bitmap == null) return;
            CACHE.put(path, bitmap);
            StickerStore.MAIN.post(() -> {
                if (path.equals(cell.getTag())) cell.setImageBitmap(bitmap);
            });
        });
    }
}
