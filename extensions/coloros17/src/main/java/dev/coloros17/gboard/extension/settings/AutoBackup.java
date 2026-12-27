package dev.coloros17.gboard.extension.settings;

import android.app.job.*;
import android.content.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.security.keystore.*;
import android.util.Base64;
import java.io.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;

/** Opt-in, change-driven snapshots. All storage operations run on the restore executor. */
public final class AutoBackup extends JobService {
    private static final int JOB = 0x41514302;
    private static final String ALIAS = "aqua.backup.wrap.v2";
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static Runnable timer;
    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("aqua_auto_v2", MODE_PRIVATE);
    }

    public static void clipboard(ContentProvider provider) {
        changed(provider.getContext(), 1);
    }

    public static synchronized void changed(Context context, int kind) {
        try {
            Context c = context.getApplicationContext();
            SharedPreferences p = prefs(c);
            if ((p.getInt("scope", 0) & kind) == 0) return;
            p.edit().putLong("dirty", System.currentTimeMillis()).apply();
            if (timer != null) MAIN.removeCallbacks(timer);
            timer = () -> ClipboardBackup.WORKER.execute(() -> runBackup(c, false));
            MAIN.postDelayed(timer, 30000);
            JobScheduler jobs = c.getSystemService(JobScheduler.class);
            if (jobs.getPendingJob(JOB) == null)
                jobs.schedule(new JobInfo.Builder(JOB, new ComponentName(c, AutoBackup.class))
                        .setMinimumLatency(30000).setOverrideDeadline(90000).build());
        } catch (RuntimeException ignored) { /* Never interrupt the keyboard. */ }
    }

    @Override public boolean onStartJob(JobParameters params) {
        ClipboardBackup.WORKER.execute(() -> {
            Context c = getApplicationContext();
            runBackup(c, false);
            jobFinished(params, prefs(c).contains("dirty") && !prefs(c).contains("error"));
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return true; }

    private static SecretKey wrappingKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey)store.getKey(ALIAS, null);
        KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }

    private static String encode(byte[] bytes) { return Base64.encodeToString(bytes, Base64.NO_WRAP); }
    private static byte[] value(SharedPreferences p, String name) {
        return Base64.decode(p.getString(name, ""), Base64.NO_WRAP);
    }

    static void configure(Context c, Uri folder, int scope, char[] password) {
        ClipboardBackup.WORKER.execute(() -> {
            byte[] key = null;
            try {
                byte[] salt = AutoArchive.random(16);
                key = ClipArchive.derive(password, salt);
                Cipher wrap = Cipher.getInstance("AES/GCM/NoPadding");
                wrap.init(Cipher.ENCRYPT_MODE, wrappingKey());
                byte[] secret = wrap.doFinal(key);
                c.getContentResolver().takePersistableUriPermission(folder,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                SharedPreferences p = prefs(c);
                String history = p.getString("folder", "").equals(folder.toString()) ?
                        p.getString("files", "[]") : "[]";
                if (!p.edit().clear().putString("folder", folder.toString()).putString("files", history)
                        .putString("salt", encode(salt)).putString("iv", encode(wrap.getIV()))
                        .putString("key", encode(secret)).putInt("scope", scope).commit()) throw new IOException();
                runBackup(c, true);
            } catch (Exception e) {
                ClipboardBackup.toast(c, "Không thể bật sao lưu. Hãy chọn lại thư mục có quyền ghi.");
            } finally {
                Arrays.fill(password, (char)0);
                if (key != null) Arrays.fill(key, (byte)0);
            }
        });
    }

    static void disable(Context c) {
        ClipboardBackup.WORKER.execute(() -> {
            SharedPreferences p = prefs(c);
            p.edit().remove("scope").remove("dirty").remove("key").remove("iv").remove("salt").apply();
            c.getSystemService(JobScheduler.class).cancel(JOB);
            ClipboardBackup.toast(c, "Đã tắt tự động sao lưu. Các bản đã tạo vẫn được giữ.");
        });
    }

    static void runBackup(Context c, boolean manual) {
        SharedPreferences p = prefs(c);
        int scope = p.getInt("scope", 0);
        long dirty = p.getLong("dirty", 0);
        if (scope == 0 || (!manual && (dirty == 0 || System.currentTimeMillis() - dirty < 29900))) return;
        byte[] key = null;
        try {
            Cipher wrap = Cipher.getInstance("AES/GCM/NoPadding");
            wrap.init(Cipher.DECRYPT_MODE, wrappingKey(), new GCMParameterSpec(128, value(p,"iv")));
            key = wrap.doFinal(value(p,"key"));
            List<ClipArchive.Item> clips = (scope & 1) == 0 ? Collections.emptyList() : ClipboardBackup.collect(c);
            File[] images = (scope & 2) == 0 ? new File[0] : AutoArchive.images(c);
            boolean empty = clips.isEmpty() && images.length == 0;
            if (!empty) save(c.getContentResolver(), p, key, clips, images);
            synchronized (AutoBackup.class) {
                SharedPreferences.Editor edit = p.edit().remove("error");
                if (dirty == p.getLong("dirty", 0)) edit.remove("dirty");
                edit.apply();
            }
            if (manual) ClipboardBackup.toast(c, empty ? "Đã bật sao lưu. Chưa có dữ liệu phù hợp." :
                    "Đã sao lưu " + clips.size() + " mục văn bản và " + images.length + " nhãn dán.");
        } catch (Exception failed) {
            String error = "Sao lưu thất bại. Kiểm tra dung lượng và quyền truy cập thư mục.";
            p.edit().putString("error", error).apply();
            if (manual) ClipboardBackup.toast(c, error);
        } finally {
            if (key != null) Arrays.fill(key, (byte)0);
        }
    }

    private static String digest(ContentResolver resolver, Uri file) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (InputStream in = resolver.openInputStream(file)) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) != -1;) hash.update(buf, 0, n);
        }
        return encode(hash.digest());
    }

    private static void save(ContentResolver resolver, SharedPreferences p, byte[] key,
                             List<ClipArchive.Item> clips, File[] images) throws Exception {
        Uri tree = Uri.parse(p.getString("folder", ""));
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri file = DocumentsContract.createDocument(resolver, parent, "application/octet-stream",
                "Aqua-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date())
                + "-" + UUID.randomUUID().toString().substring(0,8) + ".aqc");
        if (file == null) throw new IOException();
        JSONArray files = new JSONArray(p.getString("files", "[]"));
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (OutputStream out = new DigestOutputStream(resolver.openOutputStream(file), hash)) {
                AutoArchive.write(out, key, value(p,"salt"), clips, images);
            }
            String expected = encode(hash.digest());
            if (!expected.equals(digest(resolver, file))) throw new IOException();
            files.put(new JSONArray().put(file.toString()).put(expected));
        } catch (Exception e) {
            try { DocumentsContract.deleteDocument(resolver, file); } catch (Exception ignored) {}
            throw e;
        }
        while (files.length() > 3) {
            JSONArray old = files.getJSONArray(0);
            files.remove(0);
            try {
                Uri prior = Uri.parse(old.getString(0));
                if (!file.equals(prior) && old.getString(1).equals(digest(resolver, prior)))
                    DocumentsContract.deleteDocument(resolver, prior);
            } catch (Exception ignored) { /* Moved or unavailable documents are left alone. */ }
        }
        p.edit().putString("files", files.toString()).putLong("last", System.currentTimeMillis()).apply();
    }
}
