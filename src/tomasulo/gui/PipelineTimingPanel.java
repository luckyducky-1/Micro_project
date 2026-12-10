package tomasulo.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.Collections;
import java.util.List;
import java.util.function.IntPredicate;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.TimingRow;
import tomasulo.parser.IsaTable;

final class PipelineTimingPanel extends JPanel {
    private static final int PAGE_SIZE = 12;
    private static final Color STALL_COLOR = new Color(255, 244, 200);

    private final TimingModel model = new TimingModel();
    private final JTable table = new JTable(model);
    private final JButton earlier = new JButton("Earlier cycles");
    private final JButton later = new JButton("Later cycles");

    PipelineTimingPanel() {
        super(new BorderLayout());
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
        controls.add(earlier);
        controls.add(later);
        controls.add(new JLabel("IS Issue   EX Execute   WB Write back   ST Stall"));
        add(controls, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);

        earlier.addActionListener(e -> showPage(model.firstCycle - PAGE_SIZE));
        later.addActionListener(e -> showPage(model.firstCycle + PAGE_SIZE));
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        showPage(1);
    }

    void showSnapshot(SimulationSnapshot snapshot, IntPredicate issueStalled) {
        model.issueStalled = issueStalled;
        model.rows = snapshot == null ? Collections.emptyList() : snapshot.getTiming();
        model.cycle = snapshot == null ? 0 : snapshot.getCycle();
        showPage(Math.max(0, model.cycle - 1) / PAGE_SIZE * PAGE_SIZE + 1);
        if (table.getRowCount() > 0) {
            table.scrollRectToVisible(table.getCellRect(table.getRowCount() - 1, 0, true));
        }
    }

    private void showPage(int firstCycle) {
        boolean changedPage = model.firstCycle != firstCycle;
        model.firstCycle = firstCycle;
        earlier.setEnabled(firstCycle > 1);
        later.setEnabled(firstCycle + PAGE_SIZE <= model.cycle);
        if (!changedPage) {
            model.fireTableDataChanged();
            return;
        }
        model.fireTableStructureChanged();
        table.getColumnModel().getColumn(0).setPreferredWidth(235);
        table.getColumnModel().getColumn(1).setPreferredWidth(40);
        DefaultTableCellRenderer stageRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable source, Object value,
                    boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(source, value, selected, focus, row, column);
                if (!selected) {
                    setBackground(value.toString().startsWith("ST") ? STALL_COLOR : source.getBackground());
                }
                return this;
            }
        };
        stageRenderer.setHorizontalAlignment(SwingConstants.CENTER);
        for (int column = 2; column < table.getColumnCount(); column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(44);
            table.getColumnModel().getColumn(column).setCellRenderer(stageRenderer);
        }
    }

    static String stageAt(TimingRow row, int cycle) {
        Integer issue = row.getIssue();
        Integer start = row.getExecStart();
        Integer end = row.getExecEnd();
        Integer writeBack = row.getWriteBack();

        if (issue == null || cycle < issue) {
            return "";
        }
        if (cycle == issue) {
            return "IS";
        }
        if (start == null || cycle < start) {
            return "ST";
        }
        if (end == null || cycle <= end) {
            return "EX";
        }
        if (writeBack != null) {
            if (cycle == writeBack) {
                return "WB";
            }
            return cycle < writeBack ? "ST" : "";
        }
        String instruction = row.getInstruction().trim();
        int labelEnd = instruction.lastIndexOf(':');
        String opcode = instruction.substring(labelEnd + 1).trim().split("\\s+", 2)[0];
        IsaTable.Entry entry = IsaTable.lookup(opcode);
        return entry != null && entry.writesRegister() ? "ST" : "";
    }

    private static final class TimingModel extends AbstractTableModel {
        private List<TimingRow> rows = Collections.emptyList();
        private int cycle;
        private int firstCycle;
        private IntPredicate issueStalled = cycle -> false;

        @Override public int getRowCount() { return rows.size() + 1; }
        @Override public int getColumnCount() { return PAGE_SIZE + 2; }

        @Override
        public String getColumnName(int column) {
            if (column == 0) return "Instruction";
            if (column == 1) return "Iter";
            return Integer.toString(firstCycle + column - 2);
        }

        @Override
        public Object getValueAt(int rowIndex, int column) {
            int displayedCycle = firstCycle + column - 2;
            if (rowIndex == 0) {
                if (column == 0) return "Issue slot";
                if (column == 1) return "";
                return displayedCycle <= cycle && issueStalled.test(displayedCycle) ? "ST" : "";
            }
            TimingRow row = rows.get(rowIndex - 1);
            if (column == 0) return row.getInstruction();
            if (column == 1) return row.getIteration();
            return displayedCycle <= cycle ? stageAt(row, displayedCycle) : "";
        }
    }
}
