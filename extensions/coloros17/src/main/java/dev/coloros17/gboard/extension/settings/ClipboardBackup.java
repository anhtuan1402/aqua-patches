package dev.coloros17.gboard.extension.settings;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import dev.coloros17.gboard.extension.settings.ClipArchive.Item;

final class ClipboardBackup {
    private static final int SAVE = 4101, RESTORE = 4102;
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    static void pick(Activity a, boolean save) {
        Intent intent = new Intent(save ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(save ? "application/octet-stream" : "*/*");
        if (save) intent.putExtra(Intent.EXTRA_TITLE, "Aqua-Clipboard.aqc");
        try {
            a.startActivityForResult(intent, save ? SAVE : RESTORE);
        } catch (ActivityNotFoundException e) {
            toast(a, "Không có trình chọn tệp");
        }
    }

    static void result(Activity a, int request, int result, Intent data) {
        if ((request != SAVE && request != RESTORE) || result != Activity.RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null || !"content".equals(uri.getScheme())) return;
        boolean save = request == SAVE;
        LinearLayout form = new LinearLayout(a);
        form.setOrientation(LinearLayout.VERTICAL);
        int inset = Math.round(20 * a.getResources().getDisplayMetrics().density);
        form.setPadding(inset, 0, inset, 0);
        EditText first = password(a, form, "Mật khẩu (ít nhất 8 ký tự)");
        EditText repeat = save ? password(a, form, "Nhập lại mật khẩu") : null;
        String title = save ? ("Sao lưu") : ("Khôi phục");
        String info = save
                ? ("Gồm văn bản đã ghim và lịch sử, kể cả mục bị ẩn. Bỏ qua ảnh và mục được đánh dấu nhạy cảm. Hãy giữ mật khẩu.")
                : ("Thêm nhãn dán và văn bản chưa có, giữ ngày gốc và trạng thái ghim. Mục cũ có thể hết hạn. Chọn ∞ trước nếu muốn giữ.");
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle(title).setMessage(info).setView(form)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(title, null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (first.length() < 8 || (save && !android.text.TextUtils.equals(first.getText(), repeat.getText()))) {
                first.setError("Kiểm tra lại mật khẩu");
                return;
            }
            char[] secret = new char[first.length()];
            first.getText().getChars(0, secret.length, secret, 0);
            first.setText("");
            if (save) repeat.setText("");
            dialog.dismiss();
            Context app = a.getApplicationContext();
            toast(app, "Đang xử lý…");
            WORKER.execute(() -> {
                try {
                    int count = save ? exportText(app, uri, secret) : restoreText(app, uri, secret);
                    toast(app, title + " · " + count + (" mục"));
                } catch (Exception failed) {
                    toast(app, save ? ("Không thể sao lưu. Kiểm tra tệp và dung lượng.")
                            : ("Không thể khôi phục. Kiểm tra tệp và mật khẩu."));
                } finally {
                    Arrays.fill(secret, '\0');
                }
            });
        });
    }

    static EditText password(Activity a, LinearLayout form, String hint) {
        EditText input = new EditText(a);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(hint);
        input.setSaveEnabled(false);
        form.addView(input);
        return input;
    }

    static void toast(Context c, String message) {
        new android.os.Handler(c.getMainLooper()).post(() -> Toast.makeText(c, message, Toast.LENGTH_LONG).show());
    }

    private static Uri clips(Context c) {
        return Uri.parse("content://" + c.getPackageName() + ".clipboard_content/clips");
    }

    private static int exportText(Context c, Uri file, char[] password) throws Exception {
        List<Item> items = collect(c);
        if (items.isEmpty()) return 0;
        try (OutputStream out = c.getContentResolver().openOutputStream(file, "wt")) {
            ClipArchive.write(out, items, password);
        }
        return items.size();
    }

    static List<Item> collect(Context c) throws Exception {
        List<Item> items = new ArrayList<>();
        int chars = 0;
        try (Cursor rows = c.getContentResolver().query(clips(c),
                new String[]{"text", "item_type", "timestamp"},
                "item_type IN (0,1) AND coalesce(sensitive,0)=0 AND coalesce(uri,'')='' AND length(text)>0",
                null, "timestamp DESC")) {
            if (rows == null) throw new IOException();
            while (rows.moveToNext()) {
                String text = rows.getString(0);
                if ((chars += text.length()) > 12000000 || items.size() >= 2000) throw new IOException();
                items.add(new Item(text, rows.getInt(1) == 1, rows.getLong(2)));
            }
        }
        return items;
    }

    private static int restoreText(Context c, Uri file, char[] password) throws Exception {
        List<Item> items;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(c.getContentResolver().openInputStream(file)))) {
            in.mark(4);
            int magic = in.readInt();
            in.reset();
            if (magic == AutoArchive.MAGIC) return AutoArchive.restore(c, in, password);
            items = ClipArchive.read(in, password);
        }
        return merge(c, items);
    }

    static int merge(Context c, List<Item> items) throws Exception {
        if (items.isEmpty()) return 0;
        // Let Gboard initialize its database first. Never create or migrate a database here.
        try (Cursor init = c.getContentResolver().query(clips(c), new String[]{"_id"}, "0", null, null)) {
            if (init == null) throw new IOException();
            init.getCount();
        }
        int added = 0;
        String path = c.getDatabasePath("gboard_clipboard.db").getPath();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE,
                corrupt -> { throw new android.database.sqlite.SQLiteException("Invalid clipboard database"); })) {
            if (db.getVersion() != 5) throw new IOException();
            db.beginTransaction();
            try {
                for (Item item : items) {
                    try (Cursor existing = db.rawQuery("SELECT 1 FROM clips WHERE text=? LIMIT 1",
                            new String[]{item.text})) {
                        if (existing.moveToFirst()) continue;
                    }
                    ContentValues values = new ContentValues();
                    values.put("text", item.text);
                    values.put("html_text", "");
                    values.put("item_type", item.pinned ? 1 : 0);
                    values.put("entity_type", 0);
                    values.put("timestamp", item.time);
                    values.put("sensitive", 0);
                    values.put("uri", "");
                    db.insertOrThrow("clips", null, values);
                    added++;
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        if (added > 0) c.getContentResolver().notifyChange(clips(c), null);
        if (added > 0) AutoBackup.changed(c, 1);
        return added;
    }
}
