import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Scanner;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** JDK-only renderer for Keel's single, solid-colour SVG path. */
final class RenderIcon {
    private static final int SIZE = 256;

    public static void main(String[] args) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var svg = factory.newDocumentBuilder().parse(new File(args[0])).getDocumentElement();
        var paths = svg.getElementsByTagName("path");
        if (paths.getLength() != 1) throw new IllegalArgumentException("Expected one logo path");
        var path = (Element) paths.item(0);
        var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try (var box = new Scanner(svg.getAttribute("viewBox")).useLocale(Locale.ROOT)) {
            double x = box.nextDouble(), y = box.nextDouble();
            g.scale(SIZE / box.nextDouble(), SIZE / box.nextDouble());
            g.translate(-x, -y);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.decode(path.getAttribute("fill")));
            g.fill(outline(path));
        } finally {
            g.dispose();
        }
        var output = Path.of(args[1]).toAbsolutePath();
        Files.createDirectories(output.getParent());
        ImageIO.write(image, "png", output.toFile());
    }

    private static Path2D outline(Element path) {
        var shape = new Path2D.Double("evenodd".equals(path.getAttribute("fill-rule"))
                ? Path2D.WIND_EVEN_ODD : Path2D.WIND_NON_ZERO);
        try (var data = new Scanner(path.getAttribute("d").replaceAll("([A-Za-z])", " $1 "))
                .useDelimiter("[,\\s]+").useLocale(Locale.ROOT)) {
            while (data.hasNext()) {
                switch (data.next()) {
                    case "M" -> shape.moveTo(data.nextDouble(), data.nextDouble());
                    case "C" -> shape.curveTo(data.nextDouble(), data.nextDouble(), data.nextDouble(),
                            data.nextDouble(), data.nextDouble(), data.nextDouble());
                    case "Z", "z" -> shape.closePath();
                    default -> throw new IllegalArgumentException("Expected absolute M, C and Z commands in the logo");
                }
            }
        }
        return shape;
    }
}
