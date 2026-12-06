package tomasulo.gui;

import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.File;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import tomasulo.demo.DemoEngine;

/**
 * Saves the screenshots used in the report (docs/report/M6-gui.md): the setup screen, the simulation screen in the
 * middle of the PDF example, and the finished run. Usage: {@code java tomasulo.gui.ScreenshotTool <output folder>}.
 */
public class ScreenshotTool {
    public static void main(String[] args) throws Exception {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("A display is needed to take screenshots.");
            System.exit(1);
        }
        File folder = new File(args.length > 0 ? args[0] : "docs/report/img");
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IllegalStateException("Cannot create " + folder);
        }
        final MainWindow[] holder = new MainWindow[1];
        SwingUtilities.invokeAndWait(() -> {
            holder[0] = new MainWindow(new DemoEngine());
            holder[0].setupPanel().setField("fpMulLatency", "6");
            holder[0].setupPanel().setFpRegister(4, "2.0");
            holder[0].setupPanel().setFpRegister(6, "1.0");
            holder[0].setVisible(true);
        });
        MainWindow w = holder[0];
        Thread.sleep(600);

        save(w, new File(folder, "m6-setup.png"));
        SwingUtilities.invokeAndWait(w::startSimulation);
        for (int i = 0; i < 14; i++) {
            SwingUtilities.invokeAndWait(w::stepForward);
        }
        Thread.sleep(400);
        save(w, new File(folder, "m6-simulation-cycle-14.png"));
        SwingUtilities.invokeAndWait(w::runToEnd);
        Thread.sleep(400);
        save(w, new File(folder, "m6-simulation-finished.png"));
        SwingUtilities.invokeAndWait(w::dispose);
        System.out.println("Screenshots saved in " + folder.getAbsolutePath());
    }

    private static void save(MainWindow w, File file) throws Exception {
        final BufferedImage[] image = new BufferedImage[1];
        SwingUtilities.invokeAndWait(() -> {
            Dimension size = w.getContentPane().getSize();
            image[0] = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
            w.getContentPane().paint(image[0].getGraphics());
        });
        ImageIO.write(image[0], "png", file);
    }
}
