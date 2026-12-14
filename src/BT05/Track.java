package BT05;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Duong dua dung chung cho tat ca CarThread.
 * @author Nhóm 09
 */
public class Track {

    private final int numLanes;
    private final int length;
    private final boolean[][] obstacle;                 // [lan][o]
    private final List<Car> cars = new CopyOnWriteArrayList<>();
    private final List<Car> ranking = new ArrayList<>(); // thu tu ve dich
    private final Object lock = new Object();
    private final Random rnd = new Random();

    public Track(int numLanes) {
        this.numLanes = numLanes;
        this.length = Config.TRACK_LENGTH;
        this.obstacle = new boolean[numLanes][length];
        generateObstacles();
    }

    /** Moi lan co 2-4 vat can, o 5..length-3, khong co cot nao bi chan het cac lan. */
    private void generateObstacles() {
        for (int lane = 0; lane < numLanes; lane++) {
            int count = 2 + rnd.nextInt(3);
            int placed = 0;
            while (placed < count) {
                int p = 5 + rnd.nextInt(length - 7);
                if (obstacle[lane][p] || columnCount(p) >= numLanes - 1) continue;
                obstacle[lane][p] = true;
                placed++;
            }
        }
    }

    private int columnCount(int p) {
        int c = 0;
        for (int l = 0; l < numLanes; l++) if (obstacle[l][p]) c++;
        return c;
    }

    // ---- Dong bo: SAFE_MODE = false thi bo synchronized ----
    private <T> T run(Supplier<T> action) {
        if (Config.SAFE_MODE) {
            synchronized (lock) {
                return action.get();
            }
        }
        return action.get();
    }

    private void delayIfUnsafe() {
        if (!Config.SAFE_MODE) {
            try {
                Thread.sleep(Config.UNSAFE_DELAY_MS);
            } catch (InterruptedException ignored) { }
        }
    }

    public int getNumLanes() { return numLanes; }
    public int getLength() { return length; }
    public boolean hasObstacle(int lane, int pos) { return obstacle[lane][pos]; }
    public void addCar(Car c) { cars.add(c); }
    public void removeCar(Car c) { cars.remove(c); }
    public List<Car> getCars() { return cars; }

    /** Xe c tien len c.getSpeed() o, kiem tra tung o mot. */
    public Car.Status move(Car c) {
        return run(() -> {
            if (c.getStatus() != Car.Status.RUN) return c.getStatus();
            for (int i = 0; i < c.getSpeed(); i++) {
                int next = c.getPos() + 1;
                c.setPos(next);
                if (obstacle[c.getLane()][next]) {
                    c.setStatus(Car.Status.CRASH);
                    return Car.Status.CRASH;
                }
                if (next >= length - 1) {
                    doFinish(c);
                    return Car.Status.FINISH;
                }
            }
            return Car.Status.RUN;
        });
    }

    private void doFinish(Car c) {
        c.setStatus(Car.Status.FINISH);
        delayIfUnsafe();
        c.setRank(ranking.size() + 1);
        ranking.add(c);
    }

    /** Danh dau xe bi loai vi mat ket noi. Chi doi neu xe dang RUN hoac WAIT. */
    public boolean markLost(Car c) {
        return run(() -> {
            if (c.getStatus() == Car.Status.RUN || c.getStatus() == Car.Status.WAIT) {
                c.setStatus(Car.Status.LOST);
                return true;
            }
            return false;
        });
    }

    /**
     * Chuyen lan: dir = -1 (LEFT, len lan tren), +1 (RIGHT, xuong lan duoi).
     * Tra ve "OK", "CRASH", "FOUL" hoac "ERR <ly do>".
     */
    public String changeLane(Car c, int dir) {
        return run(() -> {
            if (c.getStatus() != Car.Status.RUN) return "ERR xe khong con chay";
            int newLane = c.getLane() + dir;
            if (newLane < 0 || newLane >= numLanes) return "ERR ra ngoai duong";
            int p = c.getPos();
            if (obstacle[newLane][p]) {
                c.setLane(newLane);
                c.setStatus(Car.Status.CRASH);
                return "CRASH";
            }
            if (isOccupied(newLane, p, c)) {
                c.setStatus(Car.Status.FOUL);
                return "FOUL";
            }
            delayIfUnsafe();          // khoang giua "kiem tra" va "cap nhat"
            c.setLane(newLane);
            return "OK";
        });
    }

    private boolean isOccupied(int lane, int pos, Car self) {
        for (Car o : cars) {
            if (o != self && o.getStatus() == Car.Status.RUN
                    && o.getLane() == lane && o.getPos() == pos) {
                return true;
            }
        }
        return false;
    }

    /** Chuoi trang thai de gui trong goi STATE: "1:0:12:RUN 2:1:15:RUN" */
    public String snapshot() {
        return run(() -> {
            StringBuilder sb = new StringBuilder();
            for (Car c : cars) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(c.getId()).append(':').append(c.getLane()).append(':')
                  .append(c.getPos()).append(':').append(c.getStatus());
            }
            return sb.toString();
        });
    }

    /** Ban do vat can gui cho client: "MAP 3 50 0:7,19,33 1:12,40 2:5,25" */
    public String mapString() {
        StringBuilder sb = new StringBuilder("MAP " + numLanes + " " + length);
        for (int l = 0; l < numLanes; l++) {
            sb.append(' ').append(l).append(':');
            boolean first = true;
            for (int p = 0; p < length; p++) {
                if (obstacle[l][p]) {
                    if (!first) sb.append(',');
                    sb.append(p);
                    first = false;
                }
            }
        }
        return sb.toString();
    }

    public List<Car> getRanking() {
        return run(() -> new ArrayList<>(ranking));
    }
}