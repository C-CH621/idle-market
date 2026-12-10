package cn.edu.idle.trade.market;

import cn.edu.idle.common.ChatModeration.Decision;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatSafetyTest {
    @Test void blocksContactAndPaymentButAllowsOrdinaryNegotiation() {
        assertEquals(Decision.CONTACT, ChatSafety.ruleCheck("加 微 信：trade_user88"));
        assertEquals(Decision.CONTACT, ChatSafety.ruleCheck("手机号１３８ ００１３ ８０００"));
        assertEquals(Decision.PAYMENT, ChatSafety.ruleCheck("测试 １２３４-５６７８ ９０１２ ３４５６"));
        assertEquals(Decision.OFF_PLATFORM, ChatSafety.ruleCheck("我们站外转账"));
        assertEquals(Decision.ALLOW, ChatSafety.ruleCheck("能 3500 元出吗？周六在图书馆门口面交，平台确认成交。"));
    }

    @Test void detectsQrCodeInReencodedJpeg() throws Exception {
        var code = new QRCodeWriter().encode("https://example.invalid/qr-test", BarcodeFormat.QR_CODE, 300, 300);
        var image = new BufferedImage(480, 360, BufferedImage.TYPE_INT_RGB);
        var canvas = image.createGraphics();
        try {
            canvas.setColor(java.awt.Color.WHITE);
            canvas.fillRect(0, 0, image.getWidth(), image.getHeight());
        } finally { canvas.dispose(); }
        for (int y = 0; y < code.getHeight(); y++)
            for (int x = 0; x < code.getWidth(); x++)
                if (code.get(x, y)) image.setRGB(x + 90, y + 30, 0);
        assertTrue(ChatSafety.hasQrCode(jpeg(image)));
        assertFalse(ChatSafety.hasQrCode(jpeg(new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB))));
    }

    private static String jpeg(BufferedImage image) throws Exception {
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpeg", output));
        return Base64.getEncoder().encodeToString(output.toByteArray());
    }
}
