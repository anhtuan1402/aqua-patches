package dev.coloros17.gboard.extension.stickers;

import android.graphics.*;
import java.util.Arrays;

final class StickerArt {
    static final int PAD = 24;
    final int width, height;
    final int[] pixels;
    final byte[] automatic;
    final boolean transparent, neural;
    final Bitmap preview;
    private final int[] output, distance;
    private final byte[] original;
    private byte[] mask, undo;
    private boolean dirty = true;

    StickerArt(android.content.Context context, Bitmap source) {
        width = source.getWidth();
        height = source.getHeight();
        pixels = new int[width * height];
        source.getPixels(pixels, 0, width, 0, 0, width, height);
        original = new byte[pixels.length];
        Arrays.fill(original, (byte)255);
        int empty = 0;
        for (int p : pixels) if ((p >>> 24) < 32) empty++;
        transparent = empty > pixels.length / 100;
        byte[] learned = transparent ? null : NeuralCutout.predict(context,source);
        neural = learned != null;
        automatic = neural || transparent ? learned : segment(source);
        mask = (automatic != null ? automatic : original).clone();
        preview = Bitmap.createBitmap(width + PAD*2, height + PAD*2, Bitmap.Config.ARGB_8888);
        output = new int[preview.getWidth()*preview.getHeight()];
        distance = new int[output.length];
    }

    private byte[] segment(Bitmap image) {
        float scale = Math.min(1f, 192f/Math.max(width,height));
        int w = Math.max(1, Math.round(width*scale)), h = Math.max(1, Math.round(height*scale));
        Bitmap small = Bitmap.createScaledBitmap(image, w, h, true);
        int[] rgb = new int[w*h];
        small.getPixels(rgb, 0, w, 0, 0, w, h);
        byte[] labels = SubjectMask.classify(rgb, w, h);
        if (labels == null) return null;
        for (int i=0; i<labels.length; i++) rgb[i] = labels[i] == 0 ? Color.BLACK : Color.WHITE;
        Bitmap matte = Bitmap.createBitmap(rgb, w, h, Bitmap.Config.ARGB_8888);
        Bitmap full = Bitmap.createScaledBitmap(matte, width, height, true);
        int[] values = new int[pixels.length];
        full.getPixels(values, 0, width, 0, 0, width, height);
        byte[] result = new byte[values.length];
        for (int i=0; i<values.length; i++) result[i] = (byte)values[i];
        return result;
    }

    void reset(boolean cut) {
        undo = mask;
        mask = (cut && automatic != null ? automatic : original).clone();
        dirty = true;
    }

    void undo() {
        if (undo != null) {
            byte[] old = mask;
            mask = undo;
            undo = old;
            dirty = true;
        }
    }

    void beginStroke() { undo = mask.clone(); }

    void dab(int x, int y, int radius, boolean keep) {
        x -= PAD;
        y -= PAD;
        for (int j=Math.max(0,y-radius); j<=Math.min(height-1,y+radius); j++)
            for (int i=Math.max(0,x-radius); i<=Math.min(width-1,x+radius); i++)
                if ((i-x)*(i-x)+(j-y)*(j-y) <= radius*radius) mask[j*width+i] = keep ? (byte)255 : 0;
        dirty = true;
    }

    // Two-pass chamfer transform. Only rebuild when the subject silhouette changes.
    static void distances(int[] d, int w, int h) {
        for (int i=w+1; i<d.length-w-1; i++)
            d[i] = Math.min(d[i], Math.min(3+Math.min(d[i-1],d[i-w]),4+Math.min(d[i-w-1],d[i-w+1])));
        for (int i=d.length-w-2; i>=w+1; i--)
            d[i] = Math.min(d[i], Math.min(3+Math.min(d[i+1],d[i+w]),4+Math.min(d[i+w-1],d[i+w+1])));
    }

    Bitmap render(int color, int radius) {
        int stride = preview.getWidth();
        if (dirty) {
            Arrays.fill(distance, 9999);
            for (int i=0; i<pixels.length; i++) {
                if ((pixels[i]>>>24)*(mask[i]&255) >= 128*255)
                    distance[(i/width+PAD)*stride + i%width+PAD] = 0;
            }
            distances(distance,stride,preview.getHeight());
            dirty = false;
        }
        for (int i=0; i<output.length; i++) {
            int a = radius == 0 ? 0 : Math.min(255, Math.max(0, (radius*3+2-distance[i])*85));
            output[i] = a == 0 ? 0 : (a<<24) | (color&0xffffff);
        }
        for (int i=0; i<pixels.length; i++) {
            int a = (pixels[i]>>>24)*(mask[i]&255)/255;
            if (a == 0) continue;
            int index = (i/width+PAD)*stride + i%width+PAD;
            int b = (output[index]>>>24)*(255-a)/255;
            int mixed = (a+b)<<24;
            for (int shift=0; shift<=16; shift+=8)
                mixed |= ((((pixels[i]>>>shift)&255)*a + ((color>>>shift)&255)*b)/(a+b))<<shift;
            output[index] = mixed;
        }
        preview.setPixels(output,0,stride,0,0,stride,preview.getHeight());
        return preview;
    }

    Bitmap crop() {
        int w = preview.getWidth(), left=w, top=preview.getHeight(), right=-1, bottom=-1;
        for (int i=0; i<output.length; i++) {
            if ((output[i]>>>24)==0) continue;
            left=Math.min(left,i%w); right=Math.max(right,i%w);
            top=Math.min(top,i/w); bottom=Math.max(bottom,i/w);
        }
        if (right < left) return null;
        return Bitmap.createBitmap(preview,left,top,right-left+1,bottom-top+1);
    }
}
