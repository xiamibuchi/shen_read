import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

/** Procedural test pages: no downloaded manga, fonts, account or network required. */
public final class ComicFixture {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Usage: ComicFixture.java output.cbz run-id");
        Path output = Path.of(args[0]);
        Files.createDirectories(output.toAbsolutePath().getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(output))) {
            page(zip, "001-cover.png", 720, 1080, 0xeee4cf, "COVER 1 / 7", args[1], false);
            page(zip, "002-spread.png", 1440, 1000, 0xd64c4c, "PAGE 2 LEFT", "PAGE 2 RIGHT", true);
            page(zip, "003-green.png", 720, 1080, 0x40a86b, "PAGE 3 / 7", "TINY EDGE MARK", false);
            page(zip, "004-gold.png", 720, 1080, 0xd6a536, "PAGE 4 / 7", "PORTRAIT", false);
            page(zip, "005-purple.png", 720, 1080, 0x9b65bd, "PAGE 5 / 7", "PORTRAIT", false);
            page(zip, "006-cyan.png", 720, 1080, 0x37a7b5, "PAGE 6 / 7", "PORTRAIT", false);
            page(zip, "007-strip.png", 720, 24000, 0xe6a65b, "PAGE 7 LONG STRIP", "BOTTOM OF STRIP", false);
        }
        System.out.println("Fixture: " + output.toAbsolutePath() + " (7 source pages)");
    }

    private static void page(ZipOutputStream zip, String name, int width, int height, int rgb,
                             String title, String detail, boolean spread) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.setColor(new Color(rgb));
        graphics.fillRect(40, 40, width - 80, height - 80);
        if (spread) {
            graphics.setColor(new Color(0x356bce));
            graphics.fillRect(width / 2, 40, width / 2 - 40, height - 80);
            graphics.setColor(Color.BLACK);
            graphics.fillRect(width / 2 - 12, height / 3, 24, height / 3);
        }
        graphics.setColor(Color.BLACK);
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 36));
        graphics.drawString(title, 65, 110);
        graphics.drawString(detail, spread ? width / 2 + 65 : 65, spread ? 110 : height - 90);
        if (name.startsWith("003")) graphics.fillRect(5, 5, 3, 3);
        if (height > 2000) {
            for (int y = 1400; y < height - 300; y += 1400) {
                graphics.setColor(new Color(y % 2800 == 0 ? 0x70b9b0 : 0xb1a1cf));
                graphics.fillRect(40, y, width - 80, 300);
                graphics.setColor(Color.BLACK);
                graphics.drawString("STRIP OFFSET " + y, 65, y + 90);
            }
        }
        graphics.dispose();
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        ImageIO.write(image, "png", encoded);
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0);
        zip.putNextEntry(entry);
        zip.write(encoded.toByteArray());
        zip.closeEntry();
    }
}
