package dev.coloros17.gboard.extension.stickers;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.LinkedHashSet;

/** User-initiated local editing only. Never save an image before explicit confirmation. */
public final class StickerActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            ArrayList<Uri> restored = state.getParcelableArrayList("queue");
            if (restored != null) {
                queue.addAll(restored);
                index = state.getInt("index");
                loadNext();
            }
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            try {
                startActivityForResult(new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
                        .setType("image/*").putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX,
                                Math.min(50, android.provider.MediaStore.getPickImagesMaxLimit())), 42);
                return;
            } catch (ActivityNotFoundException | SecurityException | IllegalArgumentException unavailable) {
                // Some system images ship without a compatible photo picker.
            }
        }
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 42);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, vietnamese() ? "Không có trình chọn ảnh" : "Image picker unavailable",
                    Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private final ArrayList<Uri> queue = new ArrayList<>();
    private int index;
    private StickerArt art;
    private int border = Color.WHITE, radius = 8, tool;
    private TextView keep, erase, size, save;
    private Preview preview;

    private boolean vietnamese() {
        return "vi".equals(getResources().getConfiguration().getLocales().get(0).getLanguage());
    }

    private String tr(String vi, String en) { return vietnamese() ? vi : en; }
    private int dp(int value) { return StickerTray.dp(this, value); }
    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (!queue.isEmpty()) {
            out.putParcelableArrayList("queue", queue);
            out.putInt("index", index);
        }
        super.onSaveInstanceState(out);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != 42 || result != RESULT_OK || data == null) { finish(); return; }
        LinkedHashSet<Uri> images = new LinkedHashSet<>();
        if (data.getData() != null) images.add(data.getData());
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i=0; i<clips.getItemCount(); i++) images.add(clips.getItemAt(i).getUri());
        }
        images.remove(null);
        queue.addAll(images);
        loadNext();
    }

    private void loadNext() {
        if (index >= queue.size()) { finish(); return; }
        Uri selected = queue.get(index);
        art = null;
        tool = 0;
        TextView wait = label(tr("Đang tách nền trên máy…", "Removing background on device…"), 16);
        setContentView(wait);
        StickerStore.IO.execute(() -> {
            Bitmap source = StickerStore.load(getApplicationContext(), selected);
            StickerArt loaded = source == null ? null : new StickerArt(getApplicationContext(),source);
            StickerStore.MAIN.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (loaded == null) {
                    message(tr("Không đọc được ảnh", "Could not read image"));
                    index++;
                    loadNext();
                    return;
                }
                art = loaded;
                buildEditor();
            });
        });
    }

    private void saveCurrent() {
        Bitmap result = art.crop();
        if (result == null) {
            message(tr("Ảnh đang trống", "The image is empty"));
            return;
        }
        setContentView(new ProgressBar(this), new FrameLayout.LayoutParams(dp(44),dp(44),Gravity.CENTER));
        StickerStore.IO.execute(() -> {
            boolean ok = StickerStore.save(getApplicationContext(), result);
            StickerStore.MAIN.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!ok) {
                    message(tr("Không lưu được ảnh", "Could not save sticker"));
                    buildEditor();
                    return;
                }
                StickerPanel.refresh();
                message(tr("Đã lưu sticker", "Sticker saved"));
                index++;
                loadNext();
            });
        });
    }

    private TextView label(String text, int sp) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(sp);
        v.setTextColor(0xffedf6fc);
        v.setGravity(Gravity.CENTER);
        return v;
    }

    private GradientDrawable shape(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(18));
        return d;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER);
        parent.addView(line, new LinearLayout.LayoutParams(-1,dp(52)));
        return line;
    }

    private TextView button(LinearLayout row, String title, Runnable tap) {
        TextView b = label(title, 14);
        b.setBackground(shape(0xff253643));
        b.setOnClickListener(v -> tap.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1);
        lp.setMargins(dp(3),0,dp(3),0);
        row.addView(b,lp);
        return b;
    }

    private void mode(int value) {
        tool = value == tool ? 0 : value;
        keep.setBackground(shape(tool == 1 ? 0xff006e63 : 0xff253643));
        erase.setBackground(shape(tool == 2 ? 0xffa73750 : 0xff253643));
        preview.invalidate();
    }

    private void buildEditor() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff101b25);
        root.setOnApplyWindowInsetsListener((v,insets) -> {
            v.setPadding(dp(12)+insets.getSystemWindowInsetLeft(),dp(6)+insets.getSystemWindowInsetTop(),
                    dp(12)+insets.getSystemWindowInsetRight(),dp(8)+insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout header = row(root);
        button(header, index+1 < queue.size() ? tr("Bỏ qua","Skip") : tr("Hủy","Cancel"),
                () -> { index++; loadNext(); });
        TextView title = label("Aqua  ·  "+(index+1)+"/"+queue.size(),16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title,new LinearLayout.LayoutParams(0,-1,1.5f));
        save = button(header,tr("Lưu","Save"),this::saveCurrent);
        save.setBackground(shape(0xff85e7d5));
        save.setTextColor(0xff09322e);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        ScrollView scroll = new ScrollView(this);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        preview = new Preview();
        int available = getResources().getDisplayMetrics().heightPixels - dp(380);
        content.addView(preview,new LinearLayout.LayoutParams(-1,Math.max(dp(200),Math.min(dp(420),available))));
        String info = art.transparent ? tr("Ảnh đã có nền trong suốt", "Transparency preserved")
                : art.automatic == null ? tr("Chưa nhận rõ chủ thể. Dùng cọ Xóa để sửa.", "Unclear subject. Use Erase to refine.")
                : art.neural ? tr("U²-NetP · Dùng cọ để chỉnh lại", "U²-NetP · Brush to refine")
                : tr("Tách theo màu · Dùng cọ để chỉnh lại", "Color fallback · Brush to refine");
        TextView status = label(info,13);
        status.setTextColor(0xffa7c8d5);
        content.addView(status,new LinearLayout.LayoutParams(-1,dp(35)));
        LinearLayout options = row(content);
        button(options,tr("Ảnh gốc","Original"),() -> { art.reset(false); mode(0); render(); });
        TextView cut = button(options,art.neural ? tr("Tách nền AI","AI cutout") : tr("Tách nền","Cutout"),() -> { art.reset(true); mode(0); render(); });
        cut.setEnabled(art.automatic != null);
        if (!cut.isEnabled()) cut.setAlpha(.4f);
        button(options,tr("Hoàn tác","Undo"),() -> { art.undo(); render(); });
        LinearLayout brushes = row(content);
        keep = button(brushes,tr("Cọ giữ","Keep"),() -> mode(1));
        erase = button(brushes,tr("Cọ xóa","Erase"),() -> mode(2));
        mode(0);
        LinearLayout colors = row(content);
        int[] palette = {Color.WHITE,0xff10141c,0xffff6489,0xffffc352,0xff71e4cb,0xff69a8ff,0xffbf94ff};
        String[] names = vietnamese() ? new String[]{"Trắng","Đen","Hồng","Vàng","Xanh ngọc","Xanh","Tím"}
                : new String[]{"White","Black","Pink","Gold","Mint","Blue","Purple"};
        for (int i=0; i<palette.length; i++) {
            int color = palette[i];
            TextView swatch = button(colors,"",() -> {
                border = color;
                for (int j=0; j<colors.getChildCount(); j++)
                    ((TextView)colors.getChildAt(j)).setText(palette[j] == color ? "✓" : "");
                render();
            });
            swatch.setContentDescription(names[i]);
            swatch.setTextColor(i == 1 ? Color.WHITE : 0xff10141c);
            swatch.setBackground(shape(color));
            swatch.setText(color == border ? "✓" : "");
        }
        LinearLayout slider = row(content);
        size = label("",14);
        slider.addView(size,new LinearLayout.LayoutParams(dp(90),-1));
        SeekBar thickness = new SeekBar(this);
        thickness.setMax(20);
        thickness.setProgress(radius);
        thickness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar,int value,boolean user) { radius=value; render(); }
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
        });
        slider.addView(thickness,new LinearLayout.LayoutParams(0,-1,1));
        setContentView(root);
        render();
    }

    private void render() {
        size.setText(tr("Viền ","Outline ")+radius+" px");
        art.render(border,radius);
        preview.invalidate();
    }

    private final class Preview extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF dst = new RectF();
        private final Path stroke = new Path();
        private final int brush = 10;
        private float scale;
        private int lastX, lastY;

        Preview() {
            super(StickerActivity.this);
            setContentDescription(tr("Xem trước sticker", "Sticker preview"));
        }

        @Override protected void onDraw(Canvas canvas) {
            if (art == null) return;
            int w = getWidth(), h = getHeight(), cell = dp(14);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawColor(0xff25313e);
            paint.setColor(0xff303e4d);
            for (int y=0; y<h; y+=cell)
                for (int x=(y/cell%2)*cell; x<w; x+=2*cell) canvas.drawRect(x,y,x+cell,y+cell,paint);
            Bitmap bitmap = art.preview;
            scale = Math.min((float)w/bitmap.getWidth(),(float)h/bitmap.getHeight());
            float x = (w-bitmap.getWidth()*scale)/2, y = (h-bitmap.getHeight()*scale)/2;
            dst.set(x,y,w-x,h-y);
            paint.setAlpha(255);
            if (tool == 1) {
                paint.setAlpha(70);
                canvas.drawBitmap(ghost,null,new RectF(x+scale*StickerArt.PAD,y+scale*StickerArt.PAD,
                        w-x-scale*StickerArt.PAD,h-y-scale*StickerArt.PAD),paint);
                paint.setAlpha(255);
            }
            canvas.drawBitmap(bitmap,null,dst,paint);
            paint.setColor(tool == 1 ? 0x9974efc8 : 0x99ff6489);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(brush*2*scale);
            canvas.drawPath(stroke,paint);
        }

        private final Bitmap ghost = Bitmap.createBitmap(art.pixels,art.width,art.height,Bitmap.Config.ARGB_8888);

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (tool == 0 || art == null || scale <= 0) return false;
            int action = event.getActionMasked();
            int x = Math.round((event.getX()-dst.left)/scale);
            int y = Math.round((event.getY()-dst.top)/scale);
            if (action == MotionEvent.ACTION_DOWN) {
                getParent().requestDisallowInterceptTouchEvent(true);
                art.beginStroke();
                lastX=x;
                lastY=y;
                stroke.moveTo(event.getX(),event.getY());
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                art.undo();
                stroke.reset();
                render();
                return true;
            }
            int steps = 1+Math.max(Math.abs(x-lastX),Math.abs(y-lastY))/3;
            for (int i=1; i<=steps; i++)
                art.dab(lastX+(x-lastX)*i/steps,lastY+(y-lastY)*i/steps,brush,tool==1);
            lastX=x;
            lastY=y;
            stroke.lineTo(event.getX(),event.getY());
            if (action == MotionEvent.ACTION_UP) {
                stroke.reset();
                getParent().requestDisallowInterceptTouchEvent(false);
                render();
            } else invalidate();
            return true;
        }
    }
}
