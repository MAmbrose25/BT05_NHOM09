package BT05;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

/**
 * @author Nhóm 09
 */
public class RaceServer {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    /** Ket qua cua mot yeu cau JOIN. */
    public static class JoinResult {
        public final Car car;
        public final boolean rejoin;   // true: ket noi lai giua cuoc dua
        public final String error;     // khac null: bi tu choi

        private JoinResult(Car car, boolean rejoin, String error) {
            this.car = car;
            this.rejoin = rejoin;
            this.error = error;
        }

        static JoinResult ok(Car c) { return new JoinResult(c, false, null); }
        static JoinResult rejoined(Car c) { return new JoinResult(c, true, null); }
        static JoinResult fail(String e) { return new JoinResult(null, false, e); }
    }

    private final int numPlayers;
    private final Track track;
    private final CountDownLatch startSignal = new CountDownLatch(1);
    private final Car[] slots;              // slots[i] = xe co id i+1, lan i
    private final CarThread[] conns;        // ket noi hien tai cua tung xe (de gui RESULT)
    private final Set<Car> readySet = new HashSet<>();   // cac xe da nhan xong OK + MAP
    private int stopped = 0;                // so xe da dung han
    private volatile boolean raceOver = false;

    public RaceServer(int numPlayers) {
        this.numPlayers = numPlayers;
        this.track = new Track(numPlayers);
        this.slots = new Car[numPlayers];
        this.conns = new CarThread[numPlayers];
    }

    public Track getTrack() { return track; }
    public int getNumPlayers() { return numPlayers; }
    public CountDownLatch getStartSignal() { return startSignal; }
    public boolean isRaceOver() { return raceOver; }

    /** Ghi log: thoi diem, ten tuyen xu ly, noi dung. */
    public static void log(String msg) {
        System.out.println("[" + LocalTime.now().format(TIME_FMT) + "] ["
                + Thread.currentThread().getName() + "] " + msg);
    }

    /**
     * Xu ly JOIN: vao phong cho, hoac ket noi lai (cung ten) giua cuoc dua.
     */
    public synchronized JoinResult join(String name, InetAddress addr, int udpPort, CarThread ct) {
        boolean started = startSignal.getCount() == 0;

        for (int i = 0; i < numPlayers; i++) {
            Car c = slots[i];
            if (c != null && c.getName().equalsIgnoreCase(name)) {
                if (!started || c.isConnected()) {
                    return JoinResult.fail("ten da duoc dung");
                }
                Car.Status st = c.getStatus();
                if (st != Car.Status.RUN && st != Car.Status.WAIT) {
                    return JoinResult.fail("xe da het cuoc dua");
                }
                c.rebind(addr, udpPort);
                c.setConnected(true);
                conns[i] = ct;
                return JoinResult.rejoined(c);
            }
        }

        if (started) {
            return JoinResult.fail("cuoc dua da bat dau");
        }
        for (int i = 0; i < numPlayers; i++) {
            if (slots[i] == null) {
                Car car = new Car(i + 1, name, i, addr, udpPort);
                slots[i] = car;
                conns[i] = ct;
                track.addCar(car);
                return JoinResult.ok(car);
            }
        }
        return JoinResult.fail("cuoc dua da du nguoi");
    }

    /** Goi sau khi da gui xong OK + MAP. Du N nguoi san sang thi tha tin hieu xuat phat. */
    public synchronized void markReady(Car car) {
        if (slots[car.getId() - 1] != car) {
            return;   // xe nay da roi phong cho
        }
        readySet.add(car);
        if (startSignal.getCount() > 0 && readySet.size() == numPlayers) {
            log("Du " + numPlayers + " nguoi choi, phat tin hieu xuat phat");
            startSignal.countDown();
        }
    }

    /**
     * Mot ket noi TCP da dong (ngat dot ngot, het thoi gian PING, hoac client gui QUIT).
     */
    public synchronized void connectionClosed(Car car, CarThread ct, boolean quit) {
        int idx = car.getId() - 1;
        if (conns[idx] != ct) {
            return;   // da co ket noi moi thay the
        }
        conns[idx] = null;   // xoa khoi danh sach ket noi dung chung

        if (startSignal.getCount() > 0) {   // dang o phong cho
            slots[idx] = null;
            readySet.remove(car);
            track.removeCar(car);
            log("Xe " + car.getId() + " (" + car.getName() + ") roi phong cho, giai phong cho");
            ct.interrupt();   // dung tuyen dang cho xuat phat
            return;
        }

        Car.Status st = car.getStatus();
        if (st == Car.Status.RUN || st == Car.Status.WAIT) {
            if (quit) {
                track.markLost(car);
                log("Xe " + car.getId() + " (" + car.getName() + ") thoat giua cuoc dua -> bi loai");
            } else {
                car.setConnected(false);
                log("Xe " + car.getId() + " (" + car.getName() + ") mat ket noi giua cuoc dua, xe tam dung, "
                        + "cho ket noi lai toi da " + (Config.RECONNECT_GRACE_MS / 1000) + " giay");
            }
        }
    }

    /** Het thoi gian cho ket noi lai: neu van mat ket noi thi xe bi loai. */
    public synchronized boolean expireIfStillLost(Car car) {
        if (car.isConnected()) {
            return false;
        }
        return track.markLost(car);
    }

    /** Goi khi mot xe da dung han. Du N xe dung thi ket thuc cuoc dua va gui RESULT. */
    public synchronized void carStopped() {
        stopped++;
        if (stopped == numPlayers && !raceOver) {
            String result = buildResult();
            log("CUOC DUA KET THUC: " + result);
            for (CarThread t : conns) {
                if (t != null) {
                    t.sendResult(result);
                }
            }
            raceOver = true;
        }
    }

    private String buildResult() {
        StringBuilder sb = new StringBuilder("RESULT");
        for (Car c : track.getRanking()) {
            sb.append(' ').append(c.getRank()).append(':').append(c.getName());
        }
        for (Car c : track.getCars()) {
            if (c.getStatus() != Car.Status.FINISH) {
                sb.append(" -:").append(c.getName()).append('(').append(c.getStatus()).append(')');
            }
        }
        return sb.toString();
    }

    public void start() throws IOException {
        try (ServerSocket serverSocket = new ServerSocket(Config.TCP_PORT)) {
            new StateBroadcaster(this).start();

            System.out.println(Config.CHAO);
            try {
                System.out.println("May server: " + InetAddress.getLocalHost().getHostAddress());
            } catch (IOException ignored) { }
            System.out.println("Cong TCP: " + Config.TCP_PORT + " | Cong UDP: " + Config.UDP_PORT
                    + " | So nguoi choi: " + numPlayers + " | SAFE_MODE = " + Config.SAFE_MODE);
            log("Dang cho client ket noi...");

            while (true) {
                Socket socket = serverSocket.accept();   // tuyen chinh chi accept
                new CarThread(socket, this).start();
            }
        }
    }

    private static int readNumPlayers(String[] args) {
        if (args.length > 0) {
            try {
                int n = Integer.parseInt(args[0]);
                if (n >= Config.MIN_PLAYERS && n <= Config.MAX_PLAYERS) return n;
            } catch (NumberFormatException ignored) { }
        }
        Scanner sc = new Scanner(System.in);
        while (true) {
            System.out.print("Nhap so nguoi choi (" + Config.MIN_PLAYERS + "-" + Config.MAX_PLAYERS + "): ");
            try {
                int n = Integer.parseInt(sc.nextLine().trim());
                if (n >= Config.MIN_PLAYERS && n <= Config.MAX_PLAYERS) return n;
            } catch (NumberFormatException ignored) { }
            System.out.println("Gia tri khong hop le.");
        }
    }

    public static void main(String[] args) throws IOException {
        System.out.println("NHOM 09");
        int n = readNumPlayers(args);
        new RaceServer(n).start();
    }
}