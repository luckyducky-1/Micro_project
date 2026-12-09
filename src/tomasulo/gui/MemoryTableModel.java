package tomasulo.gui;

import javax.swing.table.AbstractTableModel;

import tomasulo.memory.Memory;

final class MemoryTableModel extends AbstractTableModel {
    private static final String[] HEADERS = {"Byte address", "Bytes (hex)", "As double"};
    private Memory memory;
    private Memory previousMemory;

    void showMemory(Memory memory, int cycle) {
        if (this.memory == memory) {
            return;
        }
        previousMemory = memory != null && this.memory != null && cycle != 0
                && memory.size() == this.memory.size() ? this.memory : null;
        this.memory = memory;
        fireTableDataChanged();
    }

    boolean changed(int row) {
        if (previousMemory == null) {
            return false;
        }
        int address = row * Double.BYTES;
        int byteCount = Math.min(Double.BYTES, memory.size() - address);
        for (int offset = 0; offset < byteCount; offset++) {
            if (memory.getByte(address + offset) != previousMemory.getByte(address + offset)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public int getRowCount() {
        if (memory == null) {
            return 0;
        }
        return (memory.size() - 1) / Double.BYTES + 1;
    }

    @Override
    public int getColumnCount() {
        return HEADERS.length;
    }

    @Override
    public String getColumnName(int column) {
        return HEADERS[column];
    }

    @Override
    public Object getValueAt(int row, int column) {
        int address = row * Double.BYTES;
        int byteCount = Math.min(Double.BYTES, memory.size() - address);
        switch (column) {
            case 0: return address;
            case 1: return hexBytes(address, byteCount);
            case 2: return byteCount == Double.BYTES ? Double.toString(memory.readDouble(address)) : "";
            default: throw new IndexOutOfBoundsException("Column " + column);
        }
    }

    private String hexBytes(int address, int byteCount) {
        StringBuilder bytes = new StringBuilder();
        for (int offset = 0; offset < byteCount; offset++) {
            if (offset > 0) {
                bytes.append(' ');
            }
            int value = Byte.toUnsignedInt(memory.getByte(address + offset));
            bytes.append(Character.forDigit(value >>> 4, 16));
            bytes.append(Character.forDigit(value & 0xf, 16));
        }
        return bytes.toString();
    }
}
