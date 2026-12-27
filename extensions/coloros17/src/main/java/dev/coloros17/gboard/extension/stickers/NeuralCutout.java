package dev.coloros17.gboard.extension.stickers;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Process;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/** Runs the pretrained U²-NetP saliency model off the IME thread. No photo leaves the device. */
final class NeuralCutout {
    private static final int SIDE = 320, N = SIDE * SIDE;
    private static final float[] MEAN = {.485f, .456f, .406f};
    private static final float[] STD = {.229f, .224f, .225f};

    static byte[] predict(Context context, Bitmap source) {
        if (!Process.is64Bit() || Build.SUPPORTED_64_BIT_ABIS.length == 0 ||
                !"arm64-v8a".equals(Build.SUPPORTED_64_BIT_ABIS[0])) return null;
        try {
            byte[] model;
            try (InputStream input = context.getAssets().open("aqua/u2netp.onnx");
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream(4600000)) {
                byte[] buffer = new byte[32768];
                for (int n; (n=input.read(buffer)) != -1;) bytes.write(buffer,0,n);
                model = bytes.toByteArray();
            }
            OrtEnvironment env = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                options.setIntraOpNumThreads(2);
                options.setInterOpNumThreads(1);
                try (OrtSession session = env.createSession(model,options);
                     OnnxTensor input = OnnxTensor.createTensor(env, prepare(source),new long[]{1,3,SIDE,SIDE});
                     OrtSession.Result output = session.run(Collections.singletonMap(
                             session.getInputNames().iterator().next(), input))) {
                    FloatBuffer values = ((OnnxTensor)output.get(0)).getFloatBuffer();
                    if (values.remaining() != N) return null;
                    float[] mask = new float[N];
                    values.get(mask);
                    return resize(mask, source.getWidth(), source.getHeight());
                }
            }
        } catch (Exception | LinkageError unavailable) {
            Log.w("AquaStickers","U2NetP unavailable: " + unavailable.getClass().getSimpleName());
            return null;
        }
    }

    private static FloatBuffer prepare(Bitmap image) {
        Bitmap scaled = Bitmap.createScaledBitmap(image,SIDE,SIDE,true);
        int[] rgb = new int[N];
        scaled.getPixels(rgb,0,SIDE,0,0,SIDE,SIDE);
        if (scaled != image) scaled.recycle();
        int peak = 1;
        for (int color : rgb) for (int shift=0; shift<=16; shift+=8)
            peak = Math.max(peak, (color >>> shift) & 255);
        FloatBuffer input = ByteBuffer.allocateDirect(3*N*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int c=0; c<3; c++) {
            int shift = 16-8*c;
            for (int color : rgb) input.put(((((color >>> shift)&255)/(float)peak)-MEAN[c])/STD[c]);
        }
        input.rewind();
        return input;
    }

    // Preserve intermediate probabilities around fur and hair instead of using a hard threshold.
    static byte[] resize(float[] mask, int width, int height) {
        float low=Float.MAX_VALUE, high=-Float.MAX_VALUE;
        for (float value : mask) {
            if (!Float.isFinite(value)) return null;
            low=Math.min(low,value);
            high=Math.max(high,value);
        }
        if (high-low < .08f) return null;
        byte[] result = new byte[width*height];
        int kept = 0;
        for (int y=0; y<height; y++) {
            float sy = Math.max(0,(y+.5f)*SIDE/height-.5f);
            int top = (int)sy, bottom = Math.min(SIDE-1,top+1);
            float dy = sy-top;
            for (int x=0; x<width; x++) {
                float sx = Math.max(0,(x+.5f)*SIDE/width-.5f);
                int left = (int)sx, right = Math.min(SIDE-1,left+1);
                float dx = sx-left;
                float a = mask[top*SIDE+left]*(1-dx)+mask[top*SIDE+right]*dx;
                float b = mask[bottom*SIDE+left]*(1-dx)+mask[bottom*SIDE+right]*dx;
                float p = ((a*(1-dy)+b*dy-low)/(high-low)-.035f)/.93f;
                p = Math.max(0,Math.min(1,p));
                result[y*width+x] = (byte)Math.round(255*p);
                if (p >= .5f) kept++;
            }
        }
        return kept < result.length*.002 || kept > result.length*.998 ? null : result;
    }
}
