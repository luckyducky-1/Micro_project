package tomasulo.gui;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

import tomasulo.api.SimulationEngine;
import tomasulo.demo.DemoEngine;
import tomasulo.pipeline.ModeEngine;

/**
 * Starts the simulator window.
 *
 * <p>The GUI runs against any {@link SimulationEngine}. Until M3's cycle engine is integrated this uses the
 * stand-in {@link DemoEngine}. To run another engine without editing this file, pass its class name:
 * {@code java -Dtomasulo.engine=tomasulo.engine.TomasuloEngine tomasulo.gui.TomasuloApp}
 * (the class needs a public no-argument constructor).
 */
public final class TomasuloApp {
    private TomasuloApp() {
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // The default look and feel is fine.
        }
        SwingUtilities.invokeLater(() -> new MainWindow(createEngine()).setVisible(true));
    }

    /** The engine for the window: the regular pipeline (M1) for that mode, the chosen engine for Tomasulo mode. */
    static SimulationEngine createEngine() {
        return new ModeEngine(createTomasuloEngine());
    }

    private static SimulationEngine createTomasuloEngine() {
        String className = System.getProperty("tomasulo.engine");
        if (className != null && !className.isEmpty()) {
            try {
                return (SimulationEngine) Class.forName(className).getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException | ClassCastException ex) {
                System.err.println("Could not create engine '" + className + "' (" + ex + "); using the demo engine.");
            }
        }
        return new DemoEngine();
    }
}
