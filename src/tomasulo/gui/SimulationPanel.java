package tomasulo.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;

import tomasulo.api.SimMode;
import tomasulo.api.SimulationSnapshot;
import tomasulo.api.SimulationSnapshot.StationGroupView;

final class SimulationPanel extends JPanel {
    private static final Color BUSY = new Color(255, 244, 200);
    private static final Color PENDING = new Color(255, 230, 230);

    private final ReadOnlyModel timingModel = new ReadOnlyModel();
    private final JTable timingTable = new JTable(timingModel);
    private final JTabbedPane timingTabs = new JTabbedPane();
    private final PipelineTimingPanel pipelineTiming = new PipelineTimingPanel();
    private final JPanel stationsPanel = new JPanel(new GridLayout(0, 3, 6, 0));
    private final List<String> stationNames = new ArrayList<>();
    private final List<ReadOnlyModel> stationModels = new ArrayList<>();
    private final ReadOnlyModel intModel = new ReadOnlyModel();
    private final ReadOnlyModel fpModel = new ReadOnlyModel();
    private final ReadOnlyModel cacheModel = new ReadOnlyModel();
    private final MemoryTableModel memoryModel = new MemoryTableModel();
    private final JPanel memoryView = memoryBox();
    private final JTabbedPane memoryTabs = new JTabbedPane();
    private final JLabel cacheSummary = new JLabel(" ");
    private final DefaultListModel<String> queueModel = new DefaultListModel<>();
    private final JLabel cdbLabel = new JLabel("Bus idle");
    private final JTextArea eventsArea = new JTextArea(5, 24);

    SimulationPanel() {
        super(new BorderLayout());

        JScrollPane timing = new JScrollPane(timingTable);
        timing.setBorder(BorderFactory.createTitledBorder("Instruction timing (by loop iteration)"));
        timingTabs.addTab("Timing summary", timing);
        timingTabs.setPreferredSize(new Dimension(900, 175));

        stationsPanel.setBorder(BorderFactory.createTitledBorder("Reservation stations and buffers"));

        JPanel bottom = new JPanel(new GridBagLayout());
        JPanel cache = cacheBox();
        memoryTabs.addTab("Cache", cache);
        Component[] views = {registerBox("Integer registers", intModel, true),
            registerBox("FP registers", fpModel, true), memoryTabs, sideBox()};
        GridBagConstraints layout = new GridBagConstraints();
        layout.gridy = 0;
        layout.weighty = 1;
        layout.fill = GridBagConstraints.BOTH;
        for (int i = 0; i < views.length; i++) {
            layout.gridx = i;
            layout.weightx = i == 2 ? 1.7 : 1;
            layout.insets = new Insets(0, i == 0 ? 0 : 6, 0, 0);
            views[i].setPreferredSize(new Dimension(0, views[i].getPreferredSize().height));
            views[i].setMinimumSize(new Dimension(0, 0));
            bottom.add(views[i], layout);
        }

        JSplitPane lower = new JSplitPane(JSplitPane.VERTICAL_SPLIT, stationsPanel, bottom);
        lower.setResizeWeight(0.4);
        lower.setBorder(null);
        JSplitPane all = new JSplitPane(JSplitPane.VERTICAL_SPLIT, timingTabs, lower);
        all.setResizeWeight(0.2);
        all.setBorder(null);
        add(all, BorderLayout.CENTER);
        showSnapshot(null);
    }

    void showSnapshot(SimulationSnapshot s) {
        showSnapshot(s, cycle -> false);
    }

    void showSnapshot(SimulationSnapshot s, IntPredicate issueStalled) {
        boolean regular = s != null && s.getMode() == SimMode.REGULAR_PIPELINE;
        pipelineTiming.showSnapshot(regular ? s : null, issueStalled);
        if (regular && timingTabs.indexOfComponent(pipelineTiming) < 0) {
            timingTabs.addTab("Pipeline stages", pipelineTiming);
            timingTabs.setSelectedComponent(pipelineTiming);
        } else if (!regular) {
            timingTabs.remove(pipelineTiming);
        }

        // Both engines put a copy of memory in every snapshot, so the Memory tab is shown in either mode.
        memoryModel.showMemory(s != null ? s.getMemory() : null, s != null ? s.getCycle() : 0);
        if (memoryTabs.indexOfComponent(memoryView) < 0) {
            memoryTabs.addTab("Memory", memoryView);
        }

        if (s == null) {
            timingModel.setDataVector(new Object[0][], SnapshotViews.TIMING_HEADERS);
            intModel.setDataVector(new Object[0][], SnapshotViews.REGISTER_HEADERS);
            fpModel.setDataVector(new Object[0][], SnapshotViews.REGISTER_HEADERS);
            cacheModel.setDataVector(new Object[0][], SnapshotViews.CACHE_HEADERS);
            cacheSummary.setText(" ");
            queueModel.clear();
            cdbLabel.setText("Bus idle");
            eventsArea.setText("");
            return;
        }
        timingModel.setDataVector(SnapshotViews.timingRows(s), SnapshotViews.TIMING_HEADERS);
        setWidths(timingTable, 35, 200, 40, 50, 75, 75, 95);
        timingTable.getColumnModel().getColumn(0).setMaxWidth(50);
        timingTable.getColumnModel().getColumn(2).setMaxWidth(60);
        scrollToLastRow(timingTable);

        showStations(s);

        intModel.setDataVector(SnapshotViews.intRegisterRows(s), SnapshotViews.REGISTER_HEADERS);
        fpModel.setDataVector(SnapshotViews.fpRegisterRows(s), SnapshotViews.REGISTER_HEADERS);
        cacheModel.setDataVector(SnapshotViews.cacheRows(s), SnapshotViews.CACHE_HEADERS);
        cacheSummary.setText(SnapshotViews.cacheSummary(s));

        queueModel.clear();
        for (String line : SnapshotViews.queueLines(s)) {
            queueModel.addElement(line);
        }
        cdbLabel.setText(SnapshotViews.cdbText(s));
        eventsArea.setText(SnapshotViews.eventsText(s));
        eventsArea.setCaretPosition(0);
    }

    boolean showsMemoryTab() {
        return memoryTabs.indexOfComponent(memoryView) >= 0;
    }

    MemoryTableModel memoryModel() {
        return memoryModel;
    }

    private void showStations(SimulationSnapshot s) {
        List<String> names = new ArrayList<>();
        for (StationGroupView group : s.getGroups()) {
            names.add(group.getName());
        }
        if (!names.equals(stationNames)) {
            stationsPanel.removeAll();
            stationModels.clear();
            stationNames.clear();
            stationNames.addAll(names);
            for (String name : names) {
                ReadOnlyModel model = new ReadOnlyModel();
                stationModels.add(model);
                JTable table = new JTable(model);
                table.setDefaultRenderer(Object.class, new RowShader(SnapshotViews.STATION_BUSY_COLUMN, SnapshotViews.YES));
                JScrollPane scroll = new JScrollPane(table);
                scroll.setBorder(BorderFactory.createTitledBorder(name));
                scroll.setPreferredSize(new Dimension(300, 105));
                stationsPanel.add(scroll);
            }
            stationsPanel.revalidate();
        }
        for (int i = 0; i < stationModels.size(); i++) {
            stationModels.get(i).setDataVector(SnapshotViews.stationRows(s.getGroups().get(i)), SnapshotViews.STATION_HEADERS);
            JTable table = tableOf(i);
            if (table != null) {
                setWidths(table, 45, 35, 50, 45, 45, 45, 45, 35, 30);
            }
        }
    }

    private JTable tableOf(int stationIndex) {
        Component box = stationsPanel.getComponent(stationIndex);
        if (box instanceof JScrollPane) {
            return (JTable) ((JScrollPane) box).getViewport().getView();
        }
        return null;
    }

    private JScrollPane registerBox(String title, ReadOnlyModel model, boolean shadePending) {
        JTable table = new JTable(model);
        if (shadePending) {
            table.setDefaultRenderer(Object.class, new RowShader(2, null));
        }
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createTitledBorder(title + " (shaded registers are waiting)"));
        return scroll;
    }

    private JPanel memoryBox() {
        JTable table = new JTable(memoryModel);
        setWidths(table, 80, 155, 75);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable source, Object value,
                    boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(source, value, selected, focus, row, column);
                if (!selected) {
                    setBackground(memoryModel.changed(row) ? BUSY : source.getBackground());
                }
                return this;
            }
        });
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        panel.add(new JLabel("Shaded rows changed since the last view"), BorderLayout.SOUTH);
        return panel;
    }

    private JPanel cacheBox() {
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.setBorder(BorderFactory.createTitledBorder("Data cache"));
        panel.add(new JScrollPane(new JTable(cacheModel)), BorderLayout.CENTER);
        panel.add(cacheSummary, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel sideBox() {
        JPanel panel = new JPanel(new BorderLayout(0, 6));

        JList<String> queue = new JList<>(queueModel);
        queue.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane queueScroll = new JScrollPane(queue);
        queueScroll.setBorder(BorderFactory.createTitledBorder("Instruction queue (next to issue at the top)"));

        JPanel cdb = new JPanel(new BorderLayout());
        cdb.setBorder(BorderFactory.createTitledBorder("Common data bus"));
        cdb.add(cdbLabel, BorderLayout.CENTER);

        eventsArea.setEditable(false);
        eventsArea.setLineWrap(true);
        eventsArea.setWrapStyleWord(true);
        JScrollPane eventsScroll = new JScrollPane(eventsArea);
        eventsScroll.setBorder(BorderFactory.createTitledBorder("This cycle"));

        JPanel lower = new JPanel(new BorderLayout(0, 6));
        lower.add(cdb, BorderLayout.NORTH);
        lower.add(eventsScroll, BorderLayout.CENTER);

        panel.add(queueScroll, BorderLayout.NORTH);
        panel.add(lower, BorderLayout.CENTER);
        queueScroll.setPreferredSize(new Dimension(200, 110));
        return panel;
    }

    private static void setWidths(JTable table, int... widths) {
        for (int i = 0; i < widths.length && i < table.getColumnModel().getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
    }

    private static void scrollToLastRow(JTable table) {
        SwingUtilities.invokeLater(() -> {
            int last = table.getRowCount() - 1;
            if (last >= 0) {
                table.scrollRectToVisible(table.getCellRect(last, 0, true));
            }
        });
    }

    private static final class ReadOnlyModel extends DefaultTableModel {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    }

    private static final class RowShader extends DefaultTableCellRenderer {
        private final int column;
        private final String marker;

        RowShader(int column, String marker) {
            this.column = column;
            this.marker = marker;
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                       boolean focus, int row, int col) {
            Component c = super.getTableCellRendererComponent(table, value, selected, focus, row, col);
            if (!selected) {
                Object flag = table.getModel().getValueAt(row, column);
                String text = flag == null ? "" : flag.toString();
                boolean shade = marker == null ? !text.isEmpty() : text.equals(marker);
                c.setBackground(shade ? (marker == null ? PENDING : BUSY) : table.getBackground());
            }
            return c;
        }
    }
}
