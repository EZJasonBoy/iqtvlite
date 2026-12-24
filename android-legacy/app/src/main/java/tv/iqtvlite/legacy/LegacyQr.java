package tv.iqtvlite.legacy;

import android.graphics.Bitmap;
import android.graphics.Color;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.Collections;

public final class LegacyQr {
    private LegacyQr() {}

    private static final int MAX_QR_SIZE_PX = 280;

    public static Bitmap generate(String content, int sizePx) {
        if (content == null || content.isEmpty()) return null;
        int effectiveSize = Math.max(96, Math.min(sizePx, MAX_QR_SIZE_PX));
        try {
            BitMatrix matrix = new QRCodeWriter().encode(
                content,
                BarcodeFormat.QR_CODE,
                effectiveSize,
                effectiveSize,
                Collections.singletonMap(EncodeHintType.MARGIN, 1)
            );
            int w = matrix.getWidth();
            int h = matrix.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    pixels[row + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            // RGB_565 仅占 ARGB_8888 一半内存，黑白二维码显示完全一致，适配 512MB 老盒子。
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            bmp.setPixels(pixels, 0, w, 0, 0, w, h);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
