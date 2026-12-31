package keel

import com.github.weisj.jsvg.parser.SVGLoader
import com.github.weisj.jsvg.view.ViewBox
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

fun renderIcon(svg: File, output: File) {
    val document = requireNotNull(SVGLoader().load(svg.toURI().toURL())) { "Invalid icon: $svg" }
    val image = BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        document.render(null, graphics, ViewBox(0f, 0f, image.width.toFloat(), image.height.toFloat()))
    } finally {
        graphics.dispose()
    }
    output.parentFile.mkdirs()
    check(ImageIO.write(image, "png", output)) { "Cannot write $output" }
}
