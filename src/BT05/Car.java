package BT05;

import java.net.InetAddress;

/**
 * @author Nhóm 09
 */
public class Car {

    public enum Status { WAIT, RUN, CRASH, FOUL, FINISH, LOST }

    private final int id;
    private final String name;
    private volatile InetAddress clientAddress; // lay tu ket noi TCP, doi duoc khi ket noi lai
    private volatile int udpPort;               // client khai bao khi JOIN

    private volatile int lane;
    private volatile int pos = 0;
    private volatile int speed = 1;
    private volatile int rank = 0;
    private volatile Status status = Status.WAIT;
    private volatile boolean connected = true;  // false: client dang mat ket noi

    public Car(int id, String name, int lane, InetAddress clientAddress, int udpPort) {
        this.id = id;
        this.name = name;
        this.lane = lane;
        this.clientAddress = clientAddress;
        this.udpPort = udpPort;
    }

    public int getId() { return id; }
    public String getName() { return name; }
    public InetAddress getClientAddress() { return clientAddress; }
    public int getUdpPort() { return udpPort; }

    /** Client ket noi lai co the tu IP/cong UDP khac. */
    public void rebind(InetAddress addr, int udpPort) {
        this.clientAddress = addr;
        this.udpPort = udpPort;
    }

    public boolean isConnected() { return connected; }
    public void setConnected(boolean connected) { this.connected = connected; }

    public int getLane() { return lane; }
    public void setLane(int lane) { this.lane = lane; }

    public int getPos() { return pos; }
    public void setPos(int pos) { this.pos = pos; }

    public int getSpeed() { return speed; }

    public int getRank() { return rank; }
    public void setRank(int rank) { this.rank = rank; }

    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    /** Tang toc, khong vuot MAX_SPEED. Tra ve false neu da dat toc do toi da. */
    public boolean speedUp() {
        if (speed >= Config.MAX_SPEED) return false;
        speed++;
        return true;
    }

    /** Giam toc, khong thap hon 1. Tra ve false neu dang o toc do thap nhat. */
    public boolean slowDown() {
        if (speed <= 1) return false;
        speed--;
        return true;
    }
}