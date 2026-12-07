package tomasulo.stations;

public class ReservationStation {
    final String tag;
    boolean busy;
    String op;

    Number vj;
    Number vk;
    String qj;
    String qk;
    long issueOrder;

    ReservationStation(String tag) {
        this.tag = tag;
    }

    public String getTag() { return tag; }
    public boolean isBusy() { return busy; }
    public void setBusy(boolean busy) { this.busy = busy; }
    public String getOp() { return op; }
    public void setOp(String op) { this.op = op; }
    public Number getVj() { return vj; }
    public void setVj(Number vj) { this.vj = vj; }
    public Number getVk() { return vk; }
    public void setVk(Number vk) { this.vk = vk; }
    public String getQj() { return qj; }
    public void setQj(String qj) { this.qj = qj; }
    public String getQk() { return qk; }
    public void setQk(String qk) { this.qk = qk; }
    public long getIssueOrder() { return issueOrder; }
    public void setIssueOrder(long issueOrder) { this.issueOrder = issueOrder; }

    public void clear() {
        busy = false;
        op = null;
        vj = null;
        vk = null;
        qj = null;
        qk = null;
        issueOrder = 0;
    }
    public static void main(String[] args) {
        ReservationStation station = new ReservationStation("Add1");

        station.busy = true;
        station.op = "ADD.D";
        station.vj = 2.5;
        station.qk = "Mul1";

        System.out.println(station.tag + " holds " + station.op);
        System.out.println("First operand is ready: " + station.vj);
        System.out.println("Second operand is waiting for: " + station.qk);
    }
}
