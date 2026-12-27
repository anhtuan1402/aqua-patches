package dev.coloros17.gboard.extension.stickers;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.function.Consumer;

final class StickerTray extends LinearLayout {
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(48);
    private final GridView grid;
    private final LinearLayout empty;
    private final TextView title, action, hint;
    private final boolean vietnamese;
    private final int ink, muted, surface, accent, onAccent;
    private File pending;

    static int dp(Context c, int size) {
        return Math.round(c.getResources().getDisplayMetrics().density * size);
    }

    private int px(int n) { return dp(getContext(), n); }
    private String label(String vi, String en) { return vietnamese ? vi : en; }

    StickerTray(Context c, Runnable close, Runnable add, Consumer<File> select) {
        super(c);
        Configuration config = getResources().getConfiguration();
        vietnamese = "vi".equals(config.getLocales().get(0).getLanguage());
        boolean dark = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        ink = dark ? 0xfff0f6fc : 0xff142d3e;
        muted = dark ? 0xffb0c3d2 : 0xff506573;
        surface = dark ? 0xff263441 : 0xffffffff;
        accent = dark ? 0xff87e3d5 : 0xff006e68;
        onAccent = dark ? 0xff062c2e : 0xffffffff;
        setOrientation(VERTICAL);
        setClickable(true);
        setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, dark
                ? new int[]{0xff132b31, 0xff151925} : new int[]{0xffe3f4f2, 0xffeff0fc}));
        setPadding(px(10), 0, px(10), px(4));

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        addView(bar, new LayoutParams(-1, px(54)));
        TextView back = text("‹", 32, ink);
        back.setContentDescription(label("Quay lại bàn phím", "Back to keyboard"));
        back.setBackground(tile(surface, 22));
        back.setOnClickListener(v -> {
            if (pending == null) close.run();
            else confirm(null);
        });
        bar.addView(back, new LayoutParams(px(42), px(42)));
        LinearLayout captions = new LinearLayout(c);
        captions.setOrientation(VERTICAL);
        captions.setPadding(px(10), 0, px(4), 0);
        title = text("Aqua Stickers", 16, ink);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        hint = text("", 11, muted);
        for (TextView line : new TextView[]{title, hint}) {
            line.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            line.setSingleLine();
            line.setEllipsize(android.text.TextUtils.TruncateAt.END);
            captions.addView(line, new LayoutParams(-1, -2));
        }
        bar.addView(captions, new LayoutParams(0, -2, 1));
        action = text("", 14, onAccent);
        action.setTypeface(Typeface.DEFAULT_BOLD);
        action.setPadding(px(14), 0, px(14), 0);
        action.setOnClickListener(v -> {
            File file = pending;
            if (file == null) add.run();
            else removeSticker(file);
        });
        bar.addView(action, new LayoutParams(-2, px(42)));

        empty = new LinearLayout(c);
        empty.setOrientation(VERTICAL);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(GONE);
        empty.setBackground(tile(surface, 22));
        empty.setOnClickListener(v -> add.run());
        ImageView mark = new ImageView(c);
        mark.setImageBitmap(StickerMark.draw(accent, dark ? 0xffaca5ff : 0xff6361c7));
        empty.addView(mark, new LayoutParams(px(54), px(54)));
        TextView start = text(label("Thêm sticker đầu tiên", "Add your first sticker"), 17, ink);
        start.setPadding(0, px(10), 0, px(3));
        start.setTypeface(Typeface.DEFAULT_BOLD);
        empty.addView(start);
        empty.addView(text(label("Chạm để chọn ảnh từ thư viện", "Tap to pick images from your gallery"), 13, muted));
        addView(empty, new LayoutParams(-1, 0, 1));

        grid = new GridView(c);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(px(68));
        grid.setHorizontalSpacing(px(7));
        grid.setVerticalSpacing(px(7));
        grid.setPadding(0, px(3), 0, px(6));
        grid.setClipToPadding(false);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        grid.setOnItemClickListener((parent, view, index, id) -> {
            if (pending != null) confirm(null);
            else select.accept((File) parent.getItemAtPosition(index));
        });
        grid.setOnItemLongClickListener((parent, view, index, id) -> {
            confirm((File) parent.getItemAtPosition(index));
            return true;
        });
        addView(grid, new LayoutParams(-1, 0, 1));
        confirm(null);
    }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(getContext());
        v.setGravity(Gravity.CENTER);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setText(value);
        v.setIncludeFontPadding(false);
        return v;
    }

    private Drawable tile(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(px(radius));
        return new RippleDrawable(ColorStateList.valueOf(0x4438afa8), bg, null);
    }

    private void confirm(File file) {
        pending = file;
        boolean normal = file == null;
        title.setText(normal ? "Aqua Stickers" : label("Xóa sticker này?", "Delete sticker?"));
        hint.setText(normal ? (grid.getCount() == 0 ? label("Bộ sưu tập", "My collection")
                : grid.getCount() + label(" ảnh · Giữ để xóa", " saved · Hold to delete"))
                : label("Chạm ảnh để hủy", "Tap a sticker to cancel"));
        action.setText(normal ? label("＋ Thêm", "＋ Add") : label("Xóa", "Delete"));
        action.setBackground(tile(normal ? accent : 0xffba3047, 24));
        action.setTextColor(normal ? onAccent : Color.WHITE);
        grid.invalidateViews();
    }

    private void removeSticker(File file) {
        confirm(null);
        StickerStore.IO.execute(() -> {
            boolean deleted = file.delete();
            CACHE.remove(file.getPath());
            StickerStore.MAIN.post(() -> {
                if (!isAttachedToWindow()) return;
                if (!deleted) Toast.makeText(getContext(), label("Không xóa được", "Delete failed"),
                        Toast.LENGTH_SHORT).show();
                refresh();
            });
        });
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
                        cell.setBackground(tile(files[i].equals(pending) ? 0xffffa5ad : surface, 17));
                        cell.setContentDescription("Sticker " + (i + 1));
                        bind(cell, files[i].getPath());
                        return cell;
                    }
                });
                confirm(null);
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
