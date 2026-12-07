package tomasulo.issue;

import tomasulo.memory.SimConfig;

/**
 * Read-only view of the integer and floating-point register files needed by the issue stage
 * when capturing ready operand values into Vj / Vk.
 *
 * <p>M3's register file class implements this interface directly when integrating.
 */
public interface RegisterFileView {
    long getIntRegister(int index);

    double getFpRegister(int index);

    /** Convenience adapter backed by a {@link SimConfig}'s preloaded register values. */
    static RegisterFileView fromConfig(SimConfig config) {
        return new RegisterFileView() {
            @Override
            public long getIntRegister(int index) {
                return index == 0 ? 0L : config.getIntRegister(index);
            }

            @Override
            public double getFpRegister(int index) {
                return config.getFpRegister(index);
            }
        };
    }
}
