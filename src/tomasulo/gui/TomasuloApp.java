package tomasulo.gui;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

import tomasulo.api.SimulationEngine;
import tomasulo.engine.TomasuloEngine;
import tomasulo.pipeline.ModeEngine;

public final class TomasuloApp {
    private TomasuloApp() {
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        SwingUtilities.invokeLater(() -> new MainWindow(createEngine()).setVisible(true));
    }

    static SimulationEngine createEngine() {
        return new ModeEngine(createTomasuloEngine());
    }

    private static SimulationEngine createTomasuloEngine() {
        String className = System.getProperty("tomasulo.engine");
        if (className != null && !className.isEmpty()) {
            try {
                return (SimulationEngine) Class.forName(className).getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException | ClassCastException ex) {
                System.err.println("Could not create engine '" + className + "' (" + ex + "); using the Tomasulo engine.");
            }
        }
        return new TomasuloEngine();
    }
}
