package tomasulo.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;

/**
 * The input screen: the program, every latency and size, the cache settings and the register values.
 * It only holds text. {@link #readConfig()} turns it into a {@code SimConfig} through {@link ConfigModel}.
 */
final class SetupPanel extends JPanel {
    /** The example from the project description. */
    static final String PDF_EXAMPLE = String.join("\n",
            "ADDI R1, R0, #0",
            "ADDI R2, R0, #32",
            "LOOP:",
            "L.D F0, 0(R1)",
            "MUL.D F2, F0, F4",
            "ADD.D F2, F2, F6",
            "S.D F2, 0(R1)",
            "ADDI R1, R1, #8",
            "BNE R1, R2, LOOP",
            "");

    private final JTextArea codeArea = new JTextArea(24, 30);
    private final Map<String, JTextField> boxes = new LinkedHashMap<>();
    private final RegisterTableModel intRegisters = new RegisterTableModel('R');
    private final RegisterTableModel fpRegisters = new RegisterTableModel('F');
    private File lastDirectory;

    SetupPanel() {
        super(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        add(codePanel(), BorderLayout.WEST);
        add(settingsPanel(), BorderLayout.CENTER);
        add(registerPanel(), BorderLayout.EAST);
        codeArea.setText(PDF_EXAMPLE);
    }

    // ---------------------------------------------------------------- what the rest of the GUI uses

    String programText() {
        return codeArea.getText();
    }

    void setProgramText(String text) {
        codeArea.setText(text);
        codeArea.setCaretPosition(0);
    }

    /** Sets one field by its {@link ConfigModel.Field#key}. */
    void setField(String key, String value) {
        boxes.get(key).setText(value);
    }

    void setIntRegister(int index, String value) {
        intRegisters.setValueAt(value, index, 1);
    }

    void setFpRegister(int index, String value) {
        fpRegisters.setValueAt(value, index, 1);
    }

    /** Reads every field. Check {@link ConfigModel.Result#isValid()} before using the config. */
    ConfigModel.Result readConfig() {
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, JTextField> entry : boxes.entrySet()) {
            values.put(entry.getKey(), entry.getValue().getText());
        }
        return ConfigModel.build(values, intRegisters.values(), fpRegisters.values());
    }

    void restoreDefaults() {
        for (Map.Entry<String, String> entry : ConfigModel.defaultValues().entrySet()) {
            boxes.get(entry.getKey()).setText(entry.getValue());
        }
        intRegisters.clear();
        fpRegisters.clear();
    }

    // ---------------------------------------------------------------- building the screen

    private JPanel codePanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.setBorder(BorderFactory.createTitledBorder("Program (MIPS assembly)"));
        codeArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        codeArea.setTabSize(4);
        panel.add(new JScrollPane(codeArea), BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton open = new JButton("Open file...");
        open.addActionListener(e -> openFile());
        JButton example = new JButton("PDF example");
        example.addActionListener(e -> setProgramText(PDF_EXAMPLE));
        JButton clear = new JButton("Clear");
        clear.addActionListener(e -> setProgramText(""));
        buttons.add(open);
        buttons.add(example);
        buttons.add(clear);
        panel.add(buttons, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel settingsPanel() {
        JPanel column = new JPanel();
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));

        Map<String, String> defaults = ConfigModel.defaultValues();
        String currentGroup = null;
        JPanel grid = null;
        for (ConfigModel.Field field : ConfigModel.FIELDS) {
            if (!field.group.equals(currentGroup)) {
                currentGroup = field.group;
                grid = new JPanel(new GridLayout(0, 2, 8, 4));
                grid.setBorder(BorderFactory.createTitledBorder(currentGroup));
                column.add(grid);
            }
            JTextField box = new JTextField(defaults.get(field.key), 6);
            box.setHorizontalAlignment(JTextField.RIGHT);
            boxes.put(field.key, box);
            grid.add(new JLabel(field.label));
            grid.add(box);
        }
        JButton restore = new JButton("Restore defaults");
        restore.addActionListener(e -> restoreDefaults());
        JPanel restoreRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 6));
        restoreRow.add(restore);
        column.add(restoreRow);
        column.add(Box.createVerticalGlue());

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.add(column, BorderLayout.NORTH);
        return wrapper;
    }

    private JTabbedPane registerPanel() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Integer registers", registerTable(intRegisters));
        tabs.addTab("FP registers", registerTable(fpRegisters));
        tabs.setPreferredSize(new Dimension(230, 400));
        tabs.setBorder(BorderFactory.createTitledBorder("Register values (double-click to edit)"));
        return tabs;
    }

    private static JScrollPane registerTable(RegisterTableModel model) {
        JTable table = new JTable(model);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.getColumnModel().getColumn(0).setMaxWidth(50);
        return new JScrollPane(table);
    }

    private void openFile() {
        JFileChooser chooser = new JFileChooser(lastDirectory);
        chooser.setDialogTitle("Open MIPS code file");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        lastDirectory = file.getParentFile();
        try {
            setProgramText(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Could not read " + file.getName() + ":\n" + ex.getMessage(),
                    "Open file", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** 32 rows of (name, editable value). R0 is fixed at 0 and cannot be edited. */
    private static final class RegisterTableModel extends AbstractTableModel {
        private final char prefix;
        private final String[] values = new String[32];

        RegisterTableModel(char prefix) {
            this.prefix = prefix;
            clear();
        }

        void clear() {
            Arrays.fill(values, "0");
            fireTableDataChanged();
        }

        String[] values() {
            return values.clone();
        }

        @Override
        public int getRowCount() {
            return values.length;
        }

        @Override
        public int getColumnCount() {
            return 2;
        }

        @Override
        public String getColumnName(int column) {
            return column == 0 ? "Reg" : "Value";
        }

        @Override
        public Object getValueAt(int row, int column) {
            return column == 0 ? prefix + String.valueOf(row) : values[row];
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 1 && !(prefix == 'R' && row == 0);
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            if (column == 1) {
                values[row] = String.valueOf(value).trim();
                fireTableCellUpdated(row, column);
            }
        }
    }
}
