package tomasulo.api;

/** Thrown by an engine when the program or configuration cannot be simulated. The message is shown to the user. */
public class SimulationException extends RuntimeException {
    public SimulationException(String message) {
        super(message);
    }
}
