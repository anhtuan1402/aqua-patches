package dev.coloros17.gboard.extension.stickers;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import java.io.File;
import java.util.LinkedHashSet;

public final class StickerActivity extends Activity {
    private StickerTray tray;
    private boolean importing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        tray = new StickerTray(this, true, this::finish, this::pick, this::confirmDelete);
        tray.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(tray);
    }

    private void pick() {
        if (importing) return;
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 42);
        } catch (ActivityNotFoundException e) {
            message(tray.label("Không có trình chọn ảnh", "Image picker unavailable"));
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != 42 || result != RESULT_OK || data == null) return;
        LinkedHashSet<Uri> images = new LinkedHashSet<>();
        if (data.getData() != null) images.add(data.getData());
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) images.add(clips.getItemAt(i).getUri());
        }
        importing = true;
        tray.action.setText(tray.label("Đang lưu…", "Saving…"));
        Context app = getApplicationContext();
        StickerStore.IO.execute(() -> {
            int saved = 0;
            for (Uri uri : images) if (StickerStore.add(app, uri)) saved++;
            String count = saved + "/" + images.size();
            StickerStore.MAIN.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                importing = false;
                tray.action.setText(tray.label("＋ Thêm", "＋ Add"));
                message(tray.label("Đã lưu ", "Saved ") + count);
                tray.refresh();
            });
        });
    }

    private void confirmDelete(File file) {
        new AlertDialog.Builder(this).setMessage(tray.label("Xóa sticker này?", "Delete this sticker?"))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(tray.label("Xóa", "Delete"), (dialog, which) ->
                        StickerStore.IO.execute(() -> {
                            boolean deleted = file.delete();
                            StickerStore.MAIN.post(() -> {
                                if (isDestroyed() || isFinishing()) return;
                                if (!deleted) message(tray.label("Không xóa được", "Could not delete"));
                                tray.refresh();
                            });
                        })).show();
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
