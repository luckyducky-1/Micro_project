package tomasulo.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationEngine;
import tomasulo.api.SimulationException;
import tomasulo.memory.SimConfig;

/**
 * The simulator window: a Setup tab for the inputs, a Simulation tab for the machine state, and a control bar
 * (start, previous cycle, next cycle, run to end, reset, mode switch) that is always visible.
 */
public final class MainWindow extends JFrame {
    private final SimulationController controller;
    private final SetupPanel setup = new SetupPanel();
    private final SimulationPanel simulation = new SimulationPanel();
    private final JTabbedPane tabs = new JTabbedPane();
    private final JComboBox<SimMode> modeBox = new JComboBox<>(SimMode.values());
    private final JButton startButton = new JButton("Start");
    private final JButton previousButton = new JButton("◀ Previous cycle");
    private final JButton nextButton = new JButton("Next cycle ▶");
    private final JButton runButton = new JButton("Run to end");
    private final JButton resetButton = new JButton("Reset");
    private final JLabel statusLabel = new JLabel();
    private boolean switchingMode;

    public MainWindow(SimulationEngine engine) {
        super("Tomasulo Simulator - CSEN 702");
        this.controller = new SimulationController(engine);

        tabs.addTab("Setup", setup);
        tabs.addTab("Simulation", simulation);

        getContentPane().add(controlBar(), BorderLayout.NORTH);
        getContentPane().add(tabs, BorderLayout.CENTER);
        getContentPane().add(statusBar(), BorderLayout.SOUTH);

        startButton.addActionListener(e -> startSimulation());
        previousButton.addActionListener(e -> stepBackward());
        nextButton.addActionListener(e -> stepForward());
        runButton.addActionListener(e -> runToEnd());
        resetButton.addActionListener(e -> reset());
        modeBox.addActionListener(e -> modeChanged());
        bindKeys();

        refresh();
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(1000, 640));
        // Fit small laptop screens: never open taller or wider than the usable desktop area.
        java.awt.Rectangle usable = java.awt.GraphicsEnvironment.isHeadless()
                ? new java.awt.Rectangle(0, 0, 1300, 880)
                : java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1300, usable.width), Math.min(880, usable.height));
        setLocationRelativeTo(null);
    }

    // ---------------------------------------------------------------- actions (package-private so tests can call them)

    SetupPanel setupPanel() { return setup; }
    SimulationPanel simulationPanel() { return simulation; }
    JTabbedPane tabs() { return tabs; }
    SimulationController controller() { return controller; }

    /** Reads the setup screen, loads the program and shows cycle 0. Problems are shown in a dialog. */
    void startSimulation() {
        ConfigModel.Result result = setup.readConfig();
        if (!result.isValid()) {
            showProblems("Please fix these inputs:", result.getErrors());
            return;
        }
        SimConfig config = result.getConfig();
        try {
            controller.load(config, setup.programText(), (SimMode) modeBox.getSelectedItem());
        } catch (SimulationException ex) {
            refresh();
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Cannot start", JOptionPane.ERROR_MESSAGE);
            return;
        }
        tabs.setSelectedComponent(simulation);
        refresh();
    }

    void stepForward() {
        runSafely(() -> controller.next());
    }

    void stepBackward() {
        controller.previous();
        refresh();
    }

    void runToEnd() {
        runSafely(() -> {
            if (!controller.runToEnd(SimulationController.DEFAULT_MAX_CYCLES)) {
                JOptionPane.showMessageDialog(this, "Stopped after " + SimulationController.DEFAULT_MAX_CYCLES
                        + " cycles without the program finishing. Check for a loop that never ends.",
                        "Run to end", JOptionPane.WARNING_MESSAGE);
            }
        });
    }

    void reset() {
        runSafely(() -> controller.reset());
    }

    private void modeChanged() {
        if (switchingMode) {
            return;
        }
        SimMode mode = (SimMode) modeBox.getSelectedItem();
        runSafely(() -> controller.setMode(mode));
    }

    private void runSafely(Runnable action) {
        try {
            action.run();
        } catch (SimulationException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Simulation error", JOptionPane.ERROR_MESSAGE);
        }
        refresh();
    }

    // ---------------------------------------------------------------- drawing

    private void refresh() {
        boolean loaded = controller.isLoaded();
        simulation.showSnapshot(loaded ? controller.current() : null);
        previousButton.setEnabled(controller.canGoBack());
        nextButton.setEnabled(controller.canGoForward());
        runButton.setEnabled(controller.canGoForward());
        resetButton.setEnabled(loaded);
        statusLabel.setText(loaded ? SnapshotViews.statusLine(controller.current())
                : "Enter a program on the Setup tab, then press Start.");

        switchingMode = true;
        modeBox.setSelectedItem(controller.getMode());
        switchingMode = false;
    }

    private JPanel controlBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, java.awt.Color.LIGHT_GRAY));
        bar.add(new JLabel("Mode:"));
        bar.add(modeBox);
        bar.add(startButton);
        bar.add(previousButton);
        bar.add(nextButton);
        bar.add(runButton);
        bar.add(resetButton);
        bar.add(new JLabel("   Ctrl+Right = next cycle, Ctrl+Left = previous cycle"));
        return bar;
    }

    private JPanel statusBar() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        bar.add(statusLabel, BorderLayout.WEST);
        return bar;
    }

    private void bindKeys() {
        JComponent root = getRootPane();
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, InputEvent.CTRL_DOWN_MASK), "next");
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, InputEvent.CTRL_DOWN_MASK), "previous");
        root.getActionMap().put("next", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (nextButton.isEnabled()) {
                    stepForward();
                }
            }
        });
        root.getActionMap().put("previous", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (previousButton.isEnabled()) {
                    stepBackward();
                }
            }
        });
    }

    private void showProblems(String heading, java.util.List<String> problems) {
        StringBuilder text = new StringBuilder(heading);
        for (String problem : problems) {
            text.append("\n  • ").append(problem);
        }
        JOptionPane.showMessageDialog(this, text.toString(), "Invalid input", JOptionPane.WARNING_MESSAGE);
    }
}
