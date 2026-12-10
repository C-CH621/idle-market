package cn.edu.idle.trade.market;

import cn.edu.idle.common.ApiException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

final class ListingPhotos {
    private static final int MAX_BASE64 = 327_680;
    private static final int MAX_EDGE = 1600;

    private ListingPhotos() {}

    static List<String> normalize(List<String> photos) {
        if (photos == null || photos.isEmpty()) return List.of();
        if (photos.size() > 4) throw new ApiException(400, "TOO_MANY_PHOTOS", "最多上传四张实拍图");
        var normalized = new ArrayList<String>();
        for (String photo : photos) normalized.add(normalizeJpeg(photo));
        return normalized;
    }

    private static String normalizeJpeg(String photo) {
        if (photo == null || photo.length() > MAX_BASE64) throw invalid();
        try {
            byte[] bytes = Base64.getDecoder().decode(photo);
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw invalid();
                var reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    if (!reader.getFormatName().equalsIgnoreCase("JPEG")
                        || reader.getWidth(0) > MAX_EDGE || reader.getHeight(0) > MAX_EDGE)
                        throw invalid();
                    var output = new ByteArrayOutputStream();
                    if (!ImageIO.write(reader.read(0), "jpeg", output)) throw invalid();
                    var result = Base64.getEncoder().encodeToString(output.toByteArray());
                    if (result.length() > MAX_BASE64) throw invalid();
                    return result;
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return new ApiException(400, "INVALID_PHOTO", "照片无法处理，请重新选择清晰的 JPEG、PNG 或 WebP 图片");
    }
}
