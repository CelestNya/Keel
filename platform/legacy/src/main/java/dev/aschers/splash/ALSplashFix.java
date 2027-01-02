//? if cpwfml {
package dev.aschers.splash;

/**
 * Runtime helper for the "main-thread single-context splash" patch (rev E).
 * Visuals are a LINE-BY-LINE port of Forge 1.7.10 SplashProgress (LGPL 2.1),
 * using the official geometry from the 1.7.10 branch source (verified via
 * WebFetch 2027-01-01), not approximations:
 *   - ortho(320-w/2, 320+w/2, 240+h/2, 240-h/2)  (center origin, y-down)
 *   - mojang logo centered, +/-256 quad, full texture UV
 *   - bars at (320-barWidth/2, 310), barWidth=400 barHeight=20 textHeight2=20
 *     barOffset=55, first/penult/last from ProgressManager.barIterator()
 *   - drawBar: title-message (scale2) / border / interior / slidy / progress
 *   - forge logo bottom-right, fw=fw_tex/2/2, frame=(angle/10)%frames
 *   - GIF frames packed into a 2^n atlas, GL_NEAREST, GL_BGRA + UINT_8_8_8_8_REV
 *   - ascii.png bitmap font (nearest, 8x8 cells, charWidth from column scan,
 *     advance=charWidth, space=4, posX+=(int)advance) per FontRenderer 1.7.10
 *
 * Deviations from vanilla (documented, unavoidable):
 *   - drawn on the MAIN thread from ProgressManager pumps, throttled to >=33ms
 *     per frame; vanilla redraws at 100fps (Display.sync). GIF frame advance
 *     uses angle+=3 per drawn frame (~9fps at 30 pumps vs vanilla 10fps) to
 *     keep the forge anvil animation speed close to vanilla.
 *   - resource lookup: the resolved resourcePackDir (directory or zip) first,
 *     then Launch.classLoader ("assets/<domain>/<path>") and this class's loader.
 *     Loader.getIndexedModList is not initialized this early.
 *   - font: reimplemented bitmap renderer (cannot subclass SRG-named
 *     FontRenderer); chars outside ASCII printable are skipped (advance 0).
 *
 * Failure policy: resource misses are not errors; a texture I/O, upload GL or
 * draw GL failure latches splash off for the rest of this JVM in memory only.
 * draw() saves and restores GL state via push/pop in finally, and finish()/
 * failure share one session cleanup that releases this module's own textures.
 * Never writes splash.properties or any config file.
 */
public class ALSplashFix {
    private static volatile boolean active = false;
    /** Once a session fails, refuse to start another one in the same JVM. */
    private static volatile boolean failed = false;
    private static volatile Thread mainThread = null;
    private static java.io.File configFile = null;
    private static java.io.File resourcePackDir = null;
    private static long lastFrame = 0;
    private static int frames = 0, glErr = 0, stepPumps = 0, angle = 0;
    private static String shotsDir = null;

    // splash.properties keys (same defaults as Forge SplashProgress.getHex)
    private static int backgroundColor = 0xFFFFFF;
    private static int fontColor = 0x000000;
    private static int barBorderColor = 0xC0C0C0;
    private static int barColor = 0xCB3D35;
    private static int barBackgroundColor = 0xFFFFFF;
    private static boolean rotate = false;
    private static int logoOffset = 0;
    private static String forgeTexRes = "fml:textures/gui/forge.gif";
    private static String logoTexRes = "minecraft:textures/gui/title/mojang.png";
    private static String fontTexRes = "minecraft:textures/font/ascii.png";

    // Forge run() constants, verbatim
    private static final int BAR_WIDTH = 400;
    private static final int BAR_HEIGHT = 20;
    private static final int TEXT_HEIGHT2 = 20;
    private static final int BAR_OFFSET = 55;

    private static boolean texInit = false;
    private static SplashTexture logoTexture = null;
    private static SplashTexture forgeTexture = null;
    private static SplashTexture fontTexture = null;
    private static int[] charWidth = null;   // per FontRenderer charWidth[256]

    /** Invoked only from SplashProgress.start()'s enabled branch after Forge's own config gate. */
    public static void onSplashStart(java.io.File configFile, java.io.File resourcePackDir) {
        if (active) return;
        if (failed) {
            System.out.println("[ALSplash] start ignored: a previous splash session failed in this JVM");
            return;
        }
        ALSplashFix.configFile = configFile;
        ALSplashFix.resourcePackDir = resourcePackDir;
        mainThread = Thread.currentThread();
        try {
            shotsDir = System.getProperty("alsplash.shots", null);
        } catch (Throwable ignored) {
        }
        active = true;
        System.out.println("[ALSplash] main-thread splash active on thread=" + mainThread.getName()
                + " config=" + (configFile == null ? "none" : configFile.getPath())
                + " resources=" + (resourcePackDir == null ? "none" : resourcePackDir.getPath()));
    }

    public static void onSplashFinish() {
        if (active) {
            System.out.println("[ALSplash] finished: frames=" + frames + " glErr=" + glErr
                    + " stepPumps=" + stepPumps
                    + " logo=" + st(logoTexture) + " forge=" + st(forgeTexture)
                    + " font=" + st(fontTexture));
            endSession(false);
        }
    }

    /**
     * Shared end-of-session cleanup. A failure latches the session off for the rest
     * of this JVM; a normal finish may be followed by another startup in tests.
     */
    private static void endSession(boolean failure) {
        active = false;
        if (failure) failed = true;
        mainThread = null;
        configFile = null;
        resourcePackDir = null;
        releaseTextures();
        frames = 0;
        glErr = 0;
        stepPumps = 0;
        angle = 0;
        lastFrame = 0;
        shotsDir = null;
    }

    /** Delete this module's own GL textures exactly once and discard references/stats. */
    private static void releaseTextures() {
        SplashTexture[] all = {logoTexture, forgeTexture, fontTexture};
        for (SplashTexture tex : all) {
            if (tex != null) tex.dispose();
        }
        logoTexture = null;
        forgeTexture = null;
        fontTexture = null;
        charWidth = null;
        texInit = false;
    }

    private static String st(SplashTexture t) {
        return t == null ? "none" : t.width + "x" + t.height + "x" + t.frames;
    }

    /** Returns the first pending GL error while clearing the error queue; 0 means none. */
    private static int drainGlErrors() {
        int first = 0;
        try {
            for (int i = 0; i < 32; i++) {
                int e = org.lwjgl.opengl.GL11.glGetError();
                if (e == 0) break;
                if (first == 0) first = e;
            }
        } catch (Throwable ignored) {
        }
        return first;
    }

    /** Injected call: ProgressManager.push/pop and ProgressBar.step tail. */
    public static void pump() {
        if (!active || Thread.currentThread() != mainThread) return;
        stepPumps++;
        long now = System.currentTimeMillis();
        if (now - lastFrame < 33) return;   // main-thread throttle per frozen plan
        lastFrame = now;
        draw();
    }

    // ---------------------------------------------------------------- config

    private static void ensureTextures() {
        if (texInit) return;
        readConfig(configFile);
        SplashTexture logo = null, forge = null, font = null;
        try {
            logo = loadTexture(logoTexRes, resourcePackDir);
            forge = loadTexture(forgeTexRes, resourcePackDir);
            font = loadTexture(fontTexRes, resourcePackDir);
            int[] widths = font == null ? null : scanCharWidths(font.images[0]);
            logoTexture = logo;
            forgeTexture = forge;
            fontTexture = font;
            charWidth = widths;
            texInit = true;
        } catch (Throwable t) {
            logoTexture = logo;
            forgeTexture = forge;
            fontTexture = font;
            endSession(true);
            System.out.println("[ALSplash] texture init failed, session-disabled: " + t);
        }
    }

    /** Reads and applies the resolved game-dir splash.properties; returns the parsed properties. */
    static java.util.Properties readConfig(java.io.File f) {
        java.util.Properties p = new java.util.Properties();
        try {
            if (f != null && f.isFile()) {
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                try {
                    p.load(in);
                } finally {
                    in.close();
                }
            }
            backgroundColor = parseHex(p.getProperty("background"), backgroundColor);
            fontColor = parseHex(p.getProperty("font"), fontColor);
            barBorderColor = parseHex(p.getProperty("barBorder"), barBorderColor);
            barColor = parseHex(p.getProperty("bar"), barColor);
            barBackgroundColor = parseHex(p.getProperty("barBackground"), barBackgroundColor);
            rotate = parseBool(p.getProperty("rotate"), rotate);
            logoOffset = parseInt(p.getProperty("logoOffset"), logoOffset);
            forgeTexRes = p.getProperty("forgeTexture", forgeTexRes).replace("\\:", ":");
            logoTexRes = p.getProperty("logoTexture", logoTexRes).replace("\\:", ":");
            fontTexRes = p.getProperty("fontTexture", fontTexRes).replace("\\:", ":");
            System.out.println("[ALSplash] splash.properties loaded: bg=" + hex(backgroundColor)
                    + " bar=" + hex(barColor) + " forge=" + forgeTexRes + " logo=" + logoTexRes);
        } catch (Throwable t) {
            System.out.println("[ALSplash] splash.properties parse failed, using defaults: " + t);
        }
        return p;
    }

    private static String hex(int v) {
        return "0x" + Integer.toHexString(v).toUpperCase();
    }

    private static int parseHex(String s, int def) {
        try {
            return (int) (Long.decode(s.trim()) & 0xFFFFFF);
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean parseBool(String s, boolean def) {
        return s == null ? def : Boolean.parseBoolean(s.trim());
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    // ---------------------------------------------------------------- textures

    /**
     * Port of SplashProgress.Texture: ImageIO reader over all GIF frames,
     * packed into a size x size (2^n) atlas uploaded GL_NEAREST with
     * GL_BGRA + GL_UNSIGNED_INT_8_8_8_8_REV (same format/type as vanilla).
     */
    private static SplashTexture loadTexture(String domainPath, java.io.File resourceDir) throws java.io.IOException {
        int c = domainPath.indexOf(':');
        String domain = c < 0 ? "minecraft" : domainPath.substring(0, c);
        String path = c < 0 ? domainPath : domainPath.substring(c + 1);
        java.io.InputStream in = openResource(domain, path, resourceDir);
        if (in == null) {
            System.out.println("[ALSplash] texture not found: " + domainPath);
            return null;
        }
        java.awt.image.BufferedImage[] images;
        try {
            javax.imageio.stream.ImageInputStream stream =
                    javax.imageio.ImageIO.createImageInputStream(in);
            if (stream == null) {
                throw new java.io.IOException("ImageIO.createImageInputStream returned null for " + domainPath);
            }
            try {
                java.util.Iterator<javax.imageio.ImageReader> readers =
                        javax.imageio.ImageIO.getImageReaders(stream);
                if (!readers.hasNext()) {
                    System.out.println("[ALSplash] no reader for: " + domainPath);
                    return null;
                }
                javax.imageio.ImageReader reader = readers.next();
                try {
                    reader.setInput(stream);
                    int n = reader.getNumImages(true);
                    images = new java.awt.image.BufferedImage[n];
                    for (int i = 0; i < n; i++) {
                        images[i] = reader.read(i);
                    }
                } finally {
                    reader.dispose();
                }
            } finally {
                stream.close();
            }
        } finally {
            in.close();
        }
        SplashTexture tex = new SplashTexture(images);
        tex.upload();
        try {
            System.out.println("[ALSplash] texture loaded " + domainPath
                    + " " + tex.width + "x" + tex.height + "x" + tex.frames
                    + " atlas=" + tex.size + " texId=" + tex.name);
        } catch (Throwable ignored) {
        }
        return tex;
    }

    static java.io.InputStream openResource(String domain, String path, java.io.File resourceDir)
            throws java.io.IOException {
        String[] candidates = {"assets/" + domain + "/" + path, path};
        if (resourceDir != null) {
            if (resourceDir.isDirectory()) {
                for (String cand : candidates) {
                    java.io.File f = new java.io.File(resourceDir, cand);
                    if (f.isFile()) return new java.io.FileInputStream(f);
                }
            } else if (resourceDir.isFile()) {
                java.util.zip.ZipFile zip = new java.util.zip.ZipFile(resourceDir);
                try {
                    for (String cand : candidates) {
                        java.util.zip.ZipEntry e = zip.getEntry(cand);
                        if (e == null) continue;
                        java.io.InputStream in = zip.getInputStream(e);
                        try {
                            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                            byte[] chunk = new byte[8192];
                            int n;
                            while ((n = in.read(chunk)) >= 0) buf.write(chunk, 0, n);
                            return new java.io.ByteArrayInputStream(buf.toByteArray());
                        } finally {
                            in.close();
                        }
                    }
                } finally {
                    zip.close();
                }
            }
        }
        // 1.7.10 resource rule: domain:path -> assets/<domain>/<path> inside the
        // owning jar (forge universal, client jar). Loader.getIndexedModList is
        // not initialized during early splash (verified NPE), so use the
        // launchwrapper classloader which holds the full launch classpath.
        for (String cand : candidates) {
            try {
                ClassLoader cl = net.minecraft.launchwrapper.Launch.classLoader;
                if (cl != null) {
                    java.io.InputStream in = cl.getResourceAsStream(cand);
                    if (in != null) return in;
                }
            } catch (Throwable t) {
                System.out.println("[ALSplash] Launch.classLoader lookup failed: " + t);
            }
            try {
                java.io.InputStream in = ALSplashFix.class.getClassLoader().getResourceAsStream(cand);
                if (in != null) return in;
            } catch (Throwable ignored) {
            }
        }
        System.out.println("[ALSplash] resource miss: " + domain + ":" + path
                + " cl=" + ALSplashFix.class.getClassLoader());
        return null;
    }

    /**
     * charWidth per FontRenderer.readFontTexture: for each 8x8 glyph cell scan
     * columns right-to-left for the first non-transparent pixel; width=j+2.
     * Space (32) is special-cased to 4 by renderCharAtPos, width 0 => skipped.
     */
    private static int[] scanCharWidths(java.awt.image.BufferedImage img) {
        int[] cw = new int[256];
        for (int i = 32; i < 256 && i < cw.length; i++) {
            int px = (i % 16) * 8;
            int py = (i / 16) * 8;
            int w = 0;
            for (int j = 7; j >= 0; j--) {
                boolean has = false;
                for (int k = 0; k < 8; k++) {
                    if ((img.getRGB(px + j, py + k) & 0xFF000000) != 0) {
                        has = true;
                        break;
                    }
                }
                if (has) {
                    w = j + 2;
                    break;
                }
            }
            cw[i] = w;
        }
        return cw;
    }

    // ---------------------------------------------------------------- draw

    private static void draw() {
        try {
            boolean projPushed = false, modelPushed = false, attribPushed = false;
            int entryMatrixMode = org.lwjgl.opengl.GL11.GL_MODELVIEW;
            try {
                entryMatrixMode = org.lwjgl.opengl.GL11.glGetInteger(
                        org.lwjgl.opengl.GL11.GL_MATRIX_MODE);
                org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
                org.lwjgl.opengl.GL11.glPushMatrix();
                projPushed = true;
                org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
                org.lwjgl.opengl.GL11.glPushMatrix();
                modelPushed = true;
                org.lwjgl.opengl.GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ENABLE_BIT
                        | org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT
                        | org.lwjgl.opengl.GL11.GL_CURRENT_BIT
                        | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT
                        | org.lwjgl.opengl.GL11.GL_TEXTURE_BIT
                        | org.lwjgl.opengl.GL11.GL_VIEWPORT_BIT
                        | org.lwjgl.opengl.GL11.GL_TRANSFORM_BIT);
                attribPushed = true;
                ensureTextures();
                if (!active || failed) return;
                int w = org.lwjgl.opengl.Display.getWidth();
            int h = org.lwjgl.opengl.Display.getHeight();
            if (w <= 0 || h <= 0) return;

            // GL state per SplashProgress.setGL
            org.lwjgl.opengl.GL11.glClearColor(
                    (backgroundColor >> 16 & 0xFF) / 255f,
                    (backgroundColor >> 8 & 0xFF) / 255f,
                    (backgroundColor & 0xFF) / 255f, 1f);
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_LIGHTING);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
            org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA,
                    org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);

            // matrix per vanilla run(): center origin, y-down
            org.lwjgl.opengl.GL11.glViewport(0, 0, w, h);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glOrtho(320 - w / 2, 320 + w / 2,
                    240 + h / 2, 240 - h / 2, -1, 1);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
            org.lwjgl.opengl.GL11.glLoadIdentity();

            // bar pick per vanilla: first, penult, last
            Object first = null, penult = null, last = null;
            java.util.Iterator<?> it = cpw.mods.fml.common.ProgressManager.barIterator();
            while (it.hasNext()) {
                Object b = it.next();
                if (first == null) {
                    first = b;
                } else {
                    penult = last;
                    last = b;
                }
            }

            // mojang logo: centered +/-256 quad, full atlas UV of frame 0
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            if (logoTexture != null) {
                setColor(backgroundColor);
                logoTexture.bind();
                org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
                logoTexture.texCoord(0, 0, 0);
                org.lwjgl.opengl.GL11.glVertex2f(320 - 256, 240 - 256);
                logoTexture.texCoord(0, 0, 1);
                org.lwjgl.opengl.GL11.glVertex2f(320 - 256, 240 + 256);
                logoTexture.texCoord(0, 1, 1);
                org.lwjgl.opengl.GL11.glVertex2f(320 + 256, 240 + 256);
                logoTexture.texCoord(0, 1, 0);
                org.lwjgl.opengl.GL11.glVertex2f(320 + 256, 240 - 256);
                org.lwjgl.opengl.GL11.glEnd();
            }
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);

            // bars per vanilla
            if (first != null) {
                org.lwjgl.opengl.GL11.glPushMatrix();
                try {
                    org.lwjgl.opengl.GL11.glTranslatef(320 - (float) BAR_WIDTH / 2, 310, 0);
                    drawBar(first);
                    if (penult != null) {
                        org.lwjgl.opengl.GL11.glTranslatef(0, BAR_OFFSET, 0);
                        drawBar(penult);
                    }
                    if (last != null) {
                        org.lwjgl.opengl.GL11.glTranslatef(0, BAR_OFFSET, 0);
                        drawBar(last);
                    }
                } finally {
                    org.lwjgl.opengl.GL11.glPopMatrix();
                }
            }

            angle += 3;   // ~vanilla GIF frame pace at 33ms throttle (see class doc)

            // forge logo: bottom-right, half of half tex size, (angle/10)%frames
            if (forgeTexture != null) {
                setColor(backgroundColor);
                float fw = (float) forgeTexture.width / 2 / 2;
                float fh = (float) forgeTexture.height / 2 / 2;
                if (rotate) {
                    float sh = Math.max(fw, fh);
                    org.lwjgl.opengl.GL11.glTranslatef(
                            320 + w / 2 - sh - logoOffset, 240 + h / 2 - sh - logoOffset, 0);
                    org.lwjgl.opengl.GL11.glRotatef(angle, 0, 0, 1);
                } else {
                    org.lwjgl.opengl.GL11.glTranslatef(
                            320 + w / 2 - fw - logoOffset, 240 + h / 2 - fh - logoOffset, 0);
                }
                int f = (angle / 10) % Math.max(1, forgeTexture.frames);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                forgeTexture.bind();
                org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
                forgeTexture.texCoord(f, 0, 0);
                org.lwjgl.opengl.GL11.glVertex2f(-fw, -fh);
                forgeTexture.texCoord(f, 0, 1);
                org.lwjgl.opengl.GL11.glVertex2f(-fw, fh);
                forgeTexture.texCoord(f, 1, 1);
                org.lwjgl.opengl.GL11.glVertex2f(fw, fh);
                forgeTexture.texCoord(f, 1, 0);
                org.lwjgl.opengl.GL11.glVertex2f(fw, -fh);
                org.lwjgl.opengl.GL11.glEnd();
                org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            }

            int e = org.lwjgl.opengl.GL11.glGetError();
            if (e != 0) {
                glErr++;
                throw new IllegalStateException("draw failed with glErr=0x" + Integer.toHexString(e));
            }
            frames++;
            org.lwjgl.opengl.Display.update();
            saveShot();
            } finally {
                if (modelPushed) {
                    try {
                        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
                        org.lwjgl.opengl.GL11.glPopMatrix();
                    } catch (Throwable t) {
                        System.out.println("[ALSplash] modelview restore failed: " + t);
                    }
                }
                if (projPushed) {
                    try {
                        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
                        org.lwjgl.opengl.GL11.glPopMatrix();
                    } catch (Throwable t) {
                        System.out.println("[ALSplash] projection restore failed: " + t);
                    }
                }
                if (attribPushed) {
                    try {
                        org.lwjgl.opengl.GL11.glPopAttrib();
                    } catch (Throwable t) {
                        System.out.println("[ALSplash] attrib restore failed: " + t);
                    }
                }
                try {
                    org.lwjgl.opengl.GL11.glMatrixMode(entryMatrixMode);
                } catch (Throwable t) {
                    System.out.println("[ALSplash] matrix-mode restore failed: " + t);
                }
            }
        } catch (Throwable t) {
            System.out.println("[ALSplash] draw failed, session-disabled: " + t);
            try {
                endSession(true);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Port of SplashProgress.drawBar (verbatim geometry and ordering). */
    private static void drawBar(Object b) {
        try {
            String title = String.valueOf(reflect(b, "getTitle"));
            String message = String.valueOf(reflect(b, "getMessage"));
            int steps = ((Number) reflect(b, "getSteps")).intValue();
            int step = ((Number) reflect(b, "getStep")).intValue();

            org.lwjgl.opengl.GL11.glPushMatrix();
            try {
                // title - message
                setColor(fontColor);
                org.lwjgl.opengl.GL11.glScalef(2, 2, 1);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                drawString(title + " - " + message, 0, 0);
            } finally {
                org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                org.lwjgl.opengl.GL11.glPopMatrix();
            }

            org.lwjgl.opengl.GL11.glPushMatrix();
            try {
                // border
                org.lwjgl.opengl.GL11.glTranslatef(0, TEXT_HEIGHT2, 0);
                setColor(barBorderColor);
                drawBox(BAR_WIDTH, BAR_HEIGHT);
                // interior
                setColor(barBackgroundColor);
                org.lwjgl.opengl.GL11.glTranslatef(1, 1, 0);
                drawBox(BAR_WIDTH - 2, BAR_HEIGHT - 2);
                // slidy part
                setColor(barColor);
                drawBox((BAR_WIDTH - 2) * (step + 1) / (steps + 1), BAR_HEIGHT - 2);
                // progress text
                String progress = "" + step + "/" + steps;
                org.lwjgl.opengl.GL11.glTranslatef(
                        ((float) BAR_WIDTH - 2) / 2 - getStringWidth(progress), 2, 0);
                setColor(fontColor);
                org.lwjgl.opengl.GL11.glScalef(2, 2, 1);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                drawString(progress, 0, 0);
            } finally {
                org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                org.lwjgl.opengl.GL11.glPopMatrix();
            }
        } catch (Throwable t) {
            System.out.println("[ALSplash] drawBar failed: " + t);
        }
    }

    private static Object reflect(Object o, String m) throws Exception {
        return o.getClass().getMethod(m).invoke(o);
    }

    /** Port of SplashProgress.setColor(int). */
    private static void setColor(int color) {
        org.lwjgl.opengl.GL11.glColor3ub((byte) ((color >> 16) & 0xFF),
                (byte) ((color >> 8) & 0xFF), (byte) (color & 0xFF));
    }

    /** Port of SplashProgress.drawBox(int,int). */
    private static void drawBox(int w, int h) {
        if (w <= 0 || h <= 0) return;
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        org.lwjgl.opengl.GL11.glVertex2f(0, 0);
        org.lwjgl.opengl.GL11.glVertex2f(0, h);
        org.lwjgl.opengl.GL11.glVertex2f(w, h);
        org.lwjgl.opengl.GL11.glVertex2f(w, 0);
        org.lwjgl.opengl.GL11.glEnd();
    }

    // ---------------------------------------------------------------- font

    /** sum of per-char advances, per FontRenderer.getStringWidth. */
    private static int getStringWidth(String s) {
        if (charWidth == null) return s.length() * 6;
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            w += charAdvance(s.charAt(i));
        }
        return w;
    }

    private static int charAdvance(char c) {
        if (c == ' ') return 4;
        if (c < 32 || c > 255 || charWidth == null) return 0;
        return charWidth[c];
    }

    /**
     * Bitmap port of FontRenderer.drawString(color=0x000000 -> black, alpha 1):
     * 8x8 cells of ascii.png, TRIANGLE_STRIP quad (posX+off,posY) ...
     * width=charWidth-0.01, advance=charWidth, posX+=(int)advance, space=4.
     * Chars without an ASCII glyph are skipped (no unicode glyphs here).
     */
    private static void drawString(String text, float x, float y) {
        if (fontTexture == null || charWidth == null) return;
        fontTexture.bind();
        org.lwjgl.opengl.GL11.glColor4f(0f, 0f, 0f, 1f);
        float posX = x, posY = y;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 167 && i + 1 < text.length()) {   // skip color codes
                i++;
                continue;
            }
            if (c == 32) {
                posX += 4;
                continue;
            }
            if (c < 32 || c > 255 || charWidth[c] <= 0) continue;
            float pixelX = (c % 16) * 8f;
            float pixelY = (c / 16) * 8f;
            float width = charWidth[c] - 0.01f;
            org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP);
            org.lwjgl.opengl.GL11.glTexCoord2f(pixelX / 128f, pixelY / 128f);
            org.lwjgl.opengl.GL11.glVertex3f(posX, posY, 0);
            org.lwjgl.opengl.GL11.glTexCoord2f(pixelX / 128f, (pixelY + 7.99f) / 128f);
            org.lwjgl.opengl.GL11.glVertex3f(posX, posY + 7.99f, 0);
            org.lwjgl.opengl.GL11.glTexCoord2f((pixelX + width) / 128f, pixelY / 128f);
            org.lwjgl.opengl.GL11.glVertex3f(posX + width, posY, 0);
            org.lwjgl.opengl.GL11.glTexCoord2f((pixelX + width) / 128f, (pixelY + 7.99f) / 128f);
            org.lwjgl.opengl.GL11.glVertex3f(posX + width, posY + 7.99f, 0);
            org.lwjgl.opengl.GL11.glEnd();
            posX += (int) charWidth[c];
        }
    }

    // ---------------------------------------------------------------- shots

    private static void saveShot() {
        if (shotsDir == null) return;
        if (frames != 15 && frames != 60) return;
        try {
            int w = org.lwjgl.opengl.Display.getWidth();
            int h = org.lwjgl.opengl.Display.getHeight();
            int[] px = new int[w * h];
            java.nio.IntBuffer ib = java.nio.ByteBuffer.allocateDirect(w * h * 4)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, w, h,
                    org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, ib);
            ib.get(px);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h,
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int p = px[(h - 1 - y) * w + x]; // flip vertical
                    img.setRGB(x, y, (p & 0xFF) << 16 | (p & 0xFF00) | (p & 0xFF0000) >> 16);
                }
            }
            java.io.File f = new java.io.File(shotsDir, "alsplash_frame_" + frames + "_gif" + gframe() + ".png");
            javax.imageio.ImageIO.write(img, "png", f);
            System.out.println("[ALSplash] shot saved: " + f.getAbsolutePath());
        } catch (Throwable t) {
            System.out.println("[ALSplash] shot failed: " + t);
        }
    }

    private static int gframe() {
        return forgeTexture == null ? -1 : (angle / 10) % Math.max(1, forgeTexture.frames);
    }

    /** GIF/frames atlas texture, port of SplashProgress.Texture. */
    private static final class SplashTexture {
        final java.awt.image.BufferedImage[] images;
        final int width, height, frames, size;
        int name = 0;

        SplashTexture(java.awt.image.BufferedImage[] imgs) {
            images = imgs;
            frames = imgs.length;
            width = imgs[0].getWidth();
            height = imgs[0].getHeight();
            int s = 1;
            while ((s / width) * (s / height) < frames) s *= 2;
            size = s;
        }

        void bind() {
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, name);
        }

        float getU(int frame, float u) {
            return width * (frame % (size / width) + u) / (float) size;
        }

        float getV(int frame, float v) {
            return height * (frame / (size / width) + v) / (float) size;
        }

        void texCoord(int frame, float u, float v) {
            org.lwjgl.opengl.GL11.glTexCoord2f(getU(frame, u), getV(frame, v));
        }

        void upload() throws java.io.IOException {
            drainGlErrors();
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            name = org.lwjgl.opengl.GL11.glGenTextures();
            try {
                uploadBody();
                int glError = drainGlErrors();
                if (glError != 0) {
                    throw new java.io.IOException("GL error uploading splash texture: 0x"
                            + Integer.toHexString(glError));
                }
            } catch (Throwable t) {
                int failedName = name;
                name = 0;
                if (failedName != 0) {
                    try {
                        org.lwjgl.opengl.GL11.glDeleteTextures(failedName);
                    } catch (Throwable ignored) {
                    }
                }
                throw t;
            }
        }

        /** Deletes the GL texture name once and makes this instance unusable. */
        void dispose() {
            int n = name;
            name = 0;
            if (n != 0) {
                try {
                    org.lwjgl.opengl.GL11.glDeleteTextures(n);
                } catch (Throwable ignored) {
                }
            }
        }

        private void uploadBody() {
            bind();
            // Filter/format verified from the local forge universal jar bytecode:
            // GL_NEAREST both filters, GL_RGBA internal, GL_BGRA + UINT_8_8_8_8_REV.
            org.lwjgl.opengl.GL11.glTexParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER, org.lwjgl.opengl.GL11.GL_NEAREST);
            org.lwjgl.opengl.GL11.glTexParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D,
                    org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER, org.lwjgl.opengl.GL11.GL_NEAREST);
            org.lwjgl.opengl.GL11.glTexImage2D(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_RGBA, size, size, 0,
                    org.lwjgl.opengl.GL12.GL_BGRA,
                    org.lwjgl.opengl.GL12.GL_UNSIGNED_INT_8_8_8_8_REV,
                    (java.nio.ByteBuffer) null);
            int colsPerRow = Math.max(1, size / width);
            for (int i = 0; i * colsPerRow < frames; i++) {
                for (int j = 0; i * colsPerRow + j < frames && j < colsPerRow; j++) {
                    java.awt.image.BufferedImage image = images[i * colsPerRow + j];
                    java.nio.ByteBuffer bb = java.nio.ByteBuffer
                            .allocateDirect(width * height * 4)
                            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    java.nio.IntBuffer ib = bb.asIntBuffer();
                    for (int k = 0; k < height; k++) {
                        for (int l = 0; l < width; l++) {
                            ib.put(image.getRGB(l, k));   // ARGB ints, same as vanilla
                        }
                    }
                    bb.position(0).limit(width * height * 4);
                    org.lwjgl.opengl.GL11.glTexSubImage2D(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                            j * width, i * height, width, height,
                            org.lwjgl.opengl.GL12.GL_BGRA,
                            org.lwjgl.opengl.GL12.GL_UNSIGNED_INT_8_8_8_8_REV, bb);
                }
            }
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        }
    }
}
//?}
