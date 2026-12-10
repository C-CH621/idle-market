package cn.edu.idle.trade.market;

import cn.edu.idle.common.ChatModeration.Decision;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

final class ChatSafety {
    private static final Pattern ACCOUNT = Pattern.compile(
        "(?:微信|微[信鑫]|薇[信芯]|威信|vx|wx|wechat|qq|v信|v号)[:：号为是@=\\p{Punct}]*[a-z0-9][a-z0-9_-]{4,23}");
    private static final Pattern CONTACT_LINK = Pattern.compile("https?://|www\\.|[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}");
    private static final Pattern LONG_NUMBER = Pattern.compile("(?<!\\d)(?:\\d[.\\-_·]*){12,}(?!\\d)");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9](?:[.\\-_·]*\\d){9}(?!\\d)");
    private static final Pattern EXTERNAL_PAYMENT = Pattern.compile(
        "(?:发|扫|要|给|付|转)(?:给我|给你|你的|我的|一下|个|这张)?(?:收款码|付款码|银行卡号)|(?:私下|站外|绕开平台)(?:转账|打款|付款|交易|下单|支付)"
        + "|(?:微信|支付宝|银行卡)(?:转给|打款给|转账给)");
    private static final Pattern EXTERNAL_CONTACT = Pattern.compile("(?:加|留|发|给|交换)(?:一下|下|我|你|个)?(?:微信|微[信鑫]|薇[信芯]|威信|vx|wx|wechat|qq|v信|v号)");

    private ChatSafety() {}

    static Decision ruleCheck(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        String dense = normalized.replaceAll("[\\p{Z}\\p{Cf}\\s]+", "");
        if (LONG_NUMBER.matcher(dense).find()) return Decision.PAYMENT;
        if (PHONE.matcher(dense).find() || CONTACT_LINK.matcher(dense).find() || ACCOUNT.matcher(dense).find()
            || EXTERNAL_CONTACT.matcher(dense).find()) return Decision.CONTACT;
        return EXTERNAL_PAYMENT.matcher(dense).find() ? Decision.OFF_PLATFORM : Decision.ALLOW;
    }

    static boolean hasQrCode(String jpeg) throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(jpeg)));
        if (image == null) throw new IOException("Invalid normalized image");
        int width = image.getWidth();
        int height = image.getHeight();
        var pixels = image.getRGB(0, 0, width, height, null, 0, width);
        var luminance = new RGBLuminanceSource(width, height, pixels);
        var hints = Map.of(DecodeHintType.TRY_HARDER, true);
        var reader = new QRCodeMultiReader();
        for (var source : new com.google.zxing.LuminanceSource[]{luminance, luminance.invert()}) {
            try {
                if (reader.decodeMultiple(new BinaryBitmap(new HybridBinarizer(source)), hints).length != 0) return true;
            } catch (NotFoundException noCode) {
                // The next pass handles light QR codes on dark backgrounds.
            }
        }
        return false;
    }
}
