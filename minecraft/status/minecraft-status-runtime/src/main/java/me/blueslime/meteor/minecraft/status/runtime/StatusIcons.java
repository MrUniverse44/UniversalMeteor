package me.blueslime.meteor.minecraft.status.runtime;

import me.blueslime.meteor.minecraft.status.api.StatusSnapshot;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Base64;

/** Decode validated 64x64 icon outside native ping callbacks. */
public final class StatusIcons {
    private StatusIcons() {}

    public static BufferedImage decode(StatusSnapshot.Icon icon) throws IOException {
        byte[] bytes = Base64.getDecoder()
            .decode(icon.dataUri().substring("data:image/png;base64,".length()));
        try (var input = new ByteArrayInputStream(bytes)) {
            var image = ImageIO.read(input);
            if (image == null || image.getWidth() != 64 || image.getHeight() != 64) {
                throw new IOException("Invalid 64x64 PNG");
            }
            return image;
        }
    }
}
