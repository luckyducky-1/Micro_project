package tomasulo.api;

/** The two ways the simulator can run a program. The GUI switches between them. */
public enum SimMode {
    TOMASULO("Tomasulo (out of order)"),
    REGULAR_PIPELINE("Regular pipeline (in order)");

    private final String label;

    SimMode(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    @Override
    public String toString() {
        return label;
    }
}
