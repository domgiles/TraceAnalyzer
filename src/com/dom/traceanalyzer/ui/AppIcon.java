package com.dom.traceanalyzer.ui;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/** The icon in the Mac's Dock, and on windows and the taskbar elsewhere. Its drawing is in SwingBench's docs/app-icons. */
final class AppIcon {
    /** How much of a Mac icon's width is the tile: the rest is space around it, as Apple's own have. */
    private static final double MAC_TILE=824/1024d;
    private AppIcon() { }

    /** The Dock shows Java's icon until this is called. Nothing depends on it, so a failure is let go. */
    static void putInDock() {
        try {
            if(Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE)) Taskbar.getTaskbar().setIconImage(withSpaceAround(image()));
        } catch(IOException | RuntimeException e) { /* Java's own icon stays. */ }
    }
    /** For a window. Without the picture, they're the mark that's used inside the windows. */
    static List<Image> images() {
        try {
            BufferedImage image=image(); List<Image> images=new ArrayList<>();
            for(int size:new int[]{16,20,24,32,40,48,64,128,256}) images.add(shrink(image,size));
            return images;
        } catch(IOException e) { return Ui.Mark.images(); }
    }
    static BufferedImage image() throws IOException {
        URL url=AppIcon.class.getResource("/images/appicon.png");
        if(url==null) throw new IOException("images/appicon.png is missing");
        return ImageIO.read(url);
    }
    static BufferedImage withSpaceAround(BufferedImage tile) {
        int size=(int)Math.round(tile.getWidth()/MAC_TILE),space=(size-tile.getWidth())/2;
        BufferedImage image=new BufferedImage(size,size,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g=image.createGraphics(); g.drawImage(tile,space,space,null); g.dispose();
        return image;
    }
    /** Halves it until it's nearly there, as going straight to a small size loses the thin lines. */
    private static BufferedImage shrink(BufferedImage image,int size) {
        while(image.getWidth()>size) {
            int to=Math.max(size,image.getWidth()/2); BufferedImage smaller=new BufferedImage(to,to,BufferedImage.TYPE_INT_ARGB);
            Graphics2D g=smaller.createGraphics(); g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image,0,0,to,to,null); g.dispose(); image=smaller;
        }
        return image;
    }
}
