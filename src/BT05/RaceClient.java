package BT05;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.Scanner;

/**
 * Client dua xe: gui lenh qua TCP, nhan trang thai qua UDP, ve duong dua bang ky tu.
 * Tu dong ket noi lai khi mat TCP.
 * @author Nhóm 09
 */
public class RaceClient {

    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int DRAW_INTERVAL_MS = 450;
    private static final int LOOK_AHEAD = 3;   // thay vat can trong 3 o thi chuyen lan
    private static final int SAFE_GAP = 3;     // khoang cach an toan voi xe khac khi chuyen lan

    /** Server tu choi JOIN (da gui dong ERR ...). */
    private static class RefusedException extends IOException {
        RefusedException(String msg) { super(msg); }
    }

    private final String host;
    private final String name;
    private final int udpPort;
    private final boolean auto;

    private volatile Socket socket;
    private volatile BufferedReader in;
    private volatile PrintWriter out;
    private DatagramSocket udp;

    private int myId;
    private int numLanes;
    private int length;
    private boolean[][] obstacle;

    // trang thai duong dua do UDP cap nhat, duoc bao ve boi stateLock
    private final Object stateLock = new Object();
    private int[] lane;
    private int[] pos;
    private String[] status;
    private int lastSeq = 0;
    private int received = 0;
    private int dropped = 0;
    private String lastDrawn = "";
    private long lastDrawTime = 0;

    private volatile boolean started = false;
    private volatile boolean over = false;
    private volatile boolean connected = false;
    private volatile boolean udpSilent = false;
    private volatile long lastCmdTime = 0;
    private final Random rnd = new Random();

    public RaceClient(String host, String name, int udpPort, boolean auto) {
        this.host = host;
        this.name = name;
        this.udpPort = udpPort;
        this.auto = auto;
    }

    // ------------------------------------------------------------------
    // Ket noi TCP va JOIN (dung cho lan dau va ca khi ket noi lai)
    // ------------------------------------------------------------------

    private void openTcpAndJoin() throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, Config.TCP_PORT), CONNECT_TIMEOUT_MS);
            s.setSoTimeout(READ_TIMEOUT_MS);
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter w = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);

            InetAddress sv = s.getInetAddress();
            System.out.println("Dia chi cuc bo: " + s.getLocalAddress().getHostAddress()
                    + ":" + s.getLocalPort());
            System.out.println("Server da phan giai: " + sv.getHostName() + " / " + sv.getHostAddress()
                    + ":" + s.getPort());

            String hello = r.readLine();
            if (hello == null) {
                throw new IOException("server dong ket noi ngay khi vua ket noi");
            }
            System.out.println("Server: " + hello);

            w.println("JOIN " + name + " " + udpPort);
            String reply = r.readLine();
            if (reply == null) {
                throw new IOException("server dong ket noi khi dang JOIN");
            }
            if (!reply.startsWith("OK")) {
                throw new RefusedException(reply);
            }
            String[] rp = reply.split("\\s+");
            int id = Integer.parseInt(rp[1]);
            int ln = Integer.parseInt(rp[2]);

            String mapLine = r.readLine();
            if (mapLine == null || !mapLine.startsWith("MAP")) {
                throw new IOException("khong nhan duoc ban do tu server: " + mapLine);
            }
            parseMap(mapLine);
            synchronized (stateLock) {
                myId = id;
                lane[id] = ln;
            }

            s.setSoTimeout(Config.CLIENT_TIMEOUT_MS);   // server tra PONG moi vai giay
            socket = s;
            in = r;
            out = w;
            connected = true;
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        } catch (RuntimeException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw new IOException("phan hoi cua server sai dinh dang: " + e.getMessage());
        }
    }

    private void firstConnect() {
        try {
            udp = new DatagramSocket(udpPort);   // mo UDP truoc khi JOIN
            udp.setSoTimeout(Config.UDP_SILENCE_MS);
        } catch (SocketException e) {
            System.out.println("Khong mo duoc cong UDP " + udpPort + " (co the dang bi chuong trinh khac dung): "
                    + e.getMessage());
            System.exit(1);
        }

        try {
            openTcpAndJoin();
        } catch (RefusedException e) {
            System.out.println("JOIN bi tu choi: " + e.getMessage());
            if (e.getMessage().contains("ten da duoc dung")) {
                System.out.println("Hay chay lai voi mot ten khac.");
            }
            System.exit(1);
        } catch (UnknownHostException e) {
            System.out.println("Khong phan giai duoc dia chi server: " + host);
            System.exit(1);
        } catch (SocketTimeoutException e) {
            System.out.println("Het thoi gian cho server (" + host + ":" + Config.TCP_PORT + ").");
            System.exit(1);
        } catch (IOException e) {
            System.out.println("Khong ket noi duoc toi server " + host + ":" + Config.TCP_PORT
                    + " - " + e.getMessage());
            System.exit(1);
        }

        System.out.println("Da vao cuoc dua: xe " + myId + ", lan " + lane[myId]
                + " | " + numLanes + " lan, duong dai " + length + " o");
        System.out.println("Dang cho du nguoi choi de xuat phat...");
    }

    /** MAP <so lan> <do dai> 0:7,19,33 1:12,40 ... */
    private void parseMap(String line) {
        String[] t = line.trim().split("\\s+");
        int nl = Integer.parseInt(t[1]);
        int len = Integer.parseInt(t[2]);
        boolean[][] ob = new boolean[nl][len];
        for (int i = 3; i < t.length; i++) {
            String[] kv = t[i].split(":", 2);
            int l = Integer.parseInt(kv[0]);
            if (kv.length < 2 || kv[1].isEmpty()) {
                continue;
            }
            for (String s : kv[1].split(",")) {
                ob[l][Integer.parseInt(s)] = true;
            }
        }
        synchronized (stateLock) {
            numLanes = nl;
            length = len;
            obstacle = ob;
            if (lane == null) {   // lan dau: khoi tao; ket noi lai thi giu nguyen trang thai cu
                lane = new int[nl + 1];
                pos = new int[nl + 1];
                status = new String[nl + 1];
                for (int i = 0; i <= nl; i++) {
                    status[i] = "WAIT";
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Luong TCP: START, phan hoi lenh, PONG, RESULT; tu ket noi lai
    // ------------------------------------------------------------------

    private void tcpLoop() {
        while (!over) {
            try {
                String line;
                while ((line = in.readLine()) != null) {
                    if (handleServerLine(line)) {
                        return;
                    }
                }
                System.out.println("!!! Server dong ket noi TCP.");
            } catch (SocketTimeoutException e) {
                System.out.println("!!! Khong nhan duoc phan hoi (PONG) tu server trong "
                        + (Config.CLIENT_TIMEOUT_MS / 1000) + " giay.");
            } catch (IOException e) {
                if (over) {
                    return;
                }
                System.out.println("!!! Loi doc TCP: " + e.getMessage());
            }
            if (over) {
                return;
            }
            if (!reconnect()) {
                System.out.println("Khong the ket noi lai toi server. Thoat chuong trinh.");
                shutdown(1);
                return;
            }
        }
    }

    /** Tra ve true neu da nhan RESULT (cuoc dua ket thuc). */
    private boolean handleServerLine(String line) {
        if (line.equals("PONG")) {
            return false;
        }
        if (line.equals("START")) {
            if (!started) {
                started = true;
                System.out.println(">>> XUAT PHAT!");
            } else {
                System.out.println(">>> Da vao lai cuoc dua dang dien ra.");
            }
            return false;
        }
        if (line.startsWith("RESULT")) {
            finish(line);
            return true;
        }
        System.out.println("Server: " + line);
        return false;
    }

    private boolean reconnect() {
        connected = false;
        closeTcpQuietly();
        System.out.println("!!! MAT KET NOI TCP. Thu ket noi lai toi da " + Config.RECONNECT_TRIES
                + " lan, moi lan cach " + (Config.RECONNECT_DELAY_MS / 1000) + " giay...");
        for (int i = 1; i <= Config.RECONNECT_TRIES && !over; i++) {
            try {
                Thread.sleep(Config.RECONNECT_DELAY_MS);
            } catch (InterruptedException e) {
                return false;
            }
            try {
                openTcpAndJoin();
                System.out.println(">>> DA KET NOI LAI (lan thu " + i + ")");
                return true;
            } catch (RefusedException e) {
                System.out.println("Server tu choi: " + e.getMessage());
                if (!e.getMessage().contains("ten da duoc dung")) {
                    return false;   // khong the vao lai (xe da bi loai, cuoc dua da dong...)
                }
                // "ten da duoc dung": server chua nhan ra ket noi cu da chet, thu lai sau
            } catch (IOException e) {
                System.out.println("Ket noi lai lan " + i + " that bai: " + e.getMessage());
            }
        }
        return false;
    }

    private void finish(String result) {
        over = true;
        String frame;
        synchronized (stateLock) {
            frame = buildFrame();
        }
        System.out.println(frame);
        System.out.println("===== KET QUA CUOC DUA =====");
        String[] t = result.split("\\s+");
        for (int i = 1; i < t.length; i++) {
            System.out.println("  " + t[i]);
        }
        synchronized (stateLock) {
            System.out.println("Goi STATE: nhan " + received + ", bo vi cu " + dropped
                    + ", mat (uoc tinh) " + Math.max(0, lastSeq - (received - dropped)));
        }
        sendCommand("QUIT");
        try {
            Thread.sleep(300);
        } catch (InterruptedException ignored) { }
        shutdown(0);
    }

    // ------------------------------------------------------------------
    // Luong heartbeat: gui PING de server biet client con song
    // ------------------------------------------------------------------

    private void heartbeatLoop() {
        while (!over) {
            try {
                Thread.sleep(Config.HEARTBEAT_MS);
            } catch (InterruptedException e) {
                return;
            }
            if (connected) {
                sendCommand("PING");
            }
        }
    }

    // ------------------------------------------------------------------
    // Luong UDP: nhan STATE, bo goi cu, ve duong dua
    // ------------------------------------------------------------------

    private void udpLoop() {
        byte[] buf = new byte[2048];
        while (!udp.isClosed()) {
            try {
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                udp.receive(dp);
                if (udpSilent) {
                    udpSilent = false;
                    System.out.println("... Da nhan lai goi STATE qua UDP.");
                }
                handleState(new String(dp.getData(), 0, dp.getLength(), StandardCharsets.UTF_8));
            } catch (SocketTimeoutException e) {
                if (started && !over && !udpSilent) {
                    udpSilent = true;
                    System.out.println("!!! Canh bao: " + (Config.UDP_SILENCE_MS / 1000)
                            + " giay khong nhan duoc goi STATE (mat goi UDP hoac mang cham).");
                }
            } catch (IOException e) {
                return;   // socket bi dong khi thoat chuong trinh
            }
        }
    }

    private void handleState(String msg) {
        String[] t = msg.trim().split("\\s+");
        if (t.length < 2 || !t[0].equals("STATE")) {
            return;
        }
        int seq;
        try {
            seq = Integer.parseInt(t[1]);
        } catch (NumberFormatException e) {
            return;
        }

        String frame = null;
        String ownMsg = null;
        synchronized (stateLock) {
            received++;
            if (seq <= lastSeq) {      // goi den muon, cu hon goi da hien thi
                dropped++;
                return;
            }
            lastSeq = seq;

            boolean statusChanged = false;
            for (int i = 2; i < t.length; i++) {
                String[] f = t[i].split(":");
                if (f.length != 4) {
                    continue;
                }
                try {
                    int id = Integer.parseInt(f[0]);
                    if (id < 1 || id > numLanes) {
                        continue;
                    }
                    lane[id] = Integer.parseInt(f[1]);
                    pos[id] = Integer.parseInt(f[2]);
                    if (!status[id].equals(f[3])) {
                        status[id] = f[3];
                        statusChanged = true;
                        if (id == myId && !f[3].equals("RUN")) {
                            ownMsg = "*** Xe cua ban: " + describe(f[3]);
                        }
                    }
                } catch (NumberFormatException e) {
                    // bo qua truong loi
                }
            }

            String sig = signature();
            long now = System.currentTimeMillis();
            if (!sig.equals(lastDrawn) && (statusChanged || now - lastDrawTime >= DRAW_INTERVAL_MS)) {
                frame = buildFrame();
                lastDrawn = sig;
                lastDrawTime = now;
            }
        }
        if (frame != null) {
            System.out.println(frame);
        }
        if (ownMsg != null) {
            System.out.println(ownMsg);
        }
    }

    private String describe(String st) {
        switch (st) {
            case "CRASH": return "cham vat can, bi loai";
            case "FOUL": return "vi pham chuyen lan, bi xu thua";
            case "FINISH": return "ve dich!";
            case "LOST": return "mat ket noi qua lau, bi loai";
            default: return st;
        }
    }

    // goi trong stateLock
    private String signature() {
        StringBuilder sb = new StringBuilder();
        for (int id = 1; id <= numLanes; id++) {
            sb.append(lane[id]).append(':').append(pos[id]).append(':').append(status[id]).append(' ');
        }
        return sb.toString();
    }

    private char carChar(int id) {
        switch (status[id]) {
            case "CRASH": return 'X';
            case "FOUL": return '!';
            case "FINISH": return 'F';
            case "LOST": return '?';
            default: return (char) ('0' + id);
        }
    }

    // goi trong stateLock
    private String buildFrame() {
        StringBuilder sb = new StringBuilder();
        sb.append("---- STATE #").append(lastSeq).append(" ----\n");
        for (int l = 0; l < numLanes; l++) {
            char[] row = new char[length];
            for (int p = 0; p < length; p++) {
                row[p] = obstacle[l][p] ? '#' : '.';
            }
            row[length - 1] = 'D';
            for (int id = 1; id <= numLanes; id++) {
                if (lane[id] == l && pos[id] >= 0 && pos[id] < length) {
                    row[pos[id]] = carChar(id);
                }
            }
            sb.append("Lan ").append(l).append(" |").append(row).append("|\n");
        }
        for (int id = 1; id <= numLanes; id++) {
            sb.append("Xe ").append(id).append(id == myId ? " (ban)" : "")
              .append(": o ").append(pos[id]).append(' ').append(status[id]);
            sb.append(id < numLanes ? " | " : "");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Gui lenh va che do tu lai
    // ------------------------------------------------------------------

    private synchronized void sendCommand(String cmd) {
        PrintWriter w = out;
        if (w != null) {
            w.println(cmd);
        }
    }

    private void autopilotLoop() {
        while (!over) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
            if (!started || !connected) {
                continue;
            }
            String cmd = decideAutopilot();
            if (cmd != null) {
                System.out.println("Tu lai gui: " + cmd);
                sendCommand(cmd);
                lastCmdTime = System.currentTimeMillis();
            }
        }
    }

    /** Tra ve LEFT/RIGHT neu can ne vat can va co lan an toan, nguoc lai tra ve null. */
    private String decideAutopilot() {
        if (System.currentTimeMillis() - lastCmdTime < 700) {
            return null;   // doi lenh truoc co hieu luc
        }
        synchronized (stateLock) {
            if (lastSeq == 0 || !"RUN".equals(status[myId])) {
                return null;
            }
            int l = lane[myId];
            int p = pos[myId];

            boolean threat = false;
            for (int d = 1; d <= LOOK_AHEAD && p + d < length; d++) {
                if (obstacle[l][p + d]) {
                    threat = true;
                }
            }
            if (!threat) {
                return null;
            }

            int first = rnd.nextBoolean() ? -1 : 1;
            for (int k = 0; k < 2; k++) {
                int dir = (k == 0) ? first : -first;
                int nl = l + dir;
                if (nl < 0 || nl >= numLanes) {
                    continue;
                }
                if (laneClear(nl, p)) {
                    return dir < 0 ? "LEFT" : "RIGHT";
                }
            }
        }
        return null;
    }

    // goi trong stateLock
    private boolean laneClear(int nl, int p) {
        for (int d = 0; d <= LOOK_AHEAD + 1; d++) {
            if (p + d < length && obstacle[nl][p + d]) {
                return false;
            }
        }
        for (int id = 1; id <= numLanes; id++) {
            if (id != myId && "RUN".equals(status[id]) && lane[id] == nl
                    && Math.abs(pos[id] - p) <= SAFE_GAP) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Chay chuong trinh
    // ------------------------------------------------------------------

    private void closeTcpQuietly() {
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) { }
        }
    }

    private void shutdown(int code) {
        over = true;
        closeTcpQuietly();
        if (udp != null) {
            udp.close();
        }
        System.exit(code);
    }

    private String toCommand(String s) {
        switch (s) {
            case "F": case "FAST": return "FAST";
            case "S": case "SLOW": return "SLOW";
            case "L": case "LEFT": return "LEFT";
            case "R": case "RIGHT": return "RIGHT";
            case "Q": case "QUIT": return "QUIT";
            default: return null;
        }
    }

    public void run() {
        firstConnect();

        startDaemon(this::tcpLoop, "Client-TCP");
        startDaemon(this::udpLoop, "Client-UDP");
        startDaemon(this::heartbeatLoop, "Client-Ping");
        if (auto) {
            startDaemon(this::autopilotLoop, "Client-Auto");
            System.out.println("Che do TU LAI dang bat. Co the go them FAST/SLOW/LEFT/RIGHT/QUIT.");
        } else {
            System.out.println("Lenh: FAST (F), SLOW (S), LEFT (L), RIGHT (R), QUIT (Q)");
        }
        System.out.println("Lenh thu nghiem: DROP (gia lap mat ket noi TCP de thu tinh nang ket noi lai)");

        Scanner sc = new Scanner(System.in);
        while (!over && sc.hasNextLine()) {
            String line = sc.nextLine().trim().toUpperCase();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equals("DROP")) {
                System.out.println("(Gia lap mat mang: dong ket noi TCP)");
                closeTcpQuietly();
                continue;
            }
            String cmd = toCommand(line);
            if (cmd == null) {
                System.out.println("Lenh khong hop le. Dung: FAST, SLOW, LEFT, RIGHT, QUIT, DROP");
                continue;
            }
            if (!connected) {
                System.out.println("Dang mat ket noi, lenh " + cmd + " chua duoc gui.");
                continue;
            }
            sendCommand(cmd);
            if (cmd.equals("QUIT")) {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException ignored) { }
                shutdown(0);
            }
        }
        while (!over) {   // het du lieu ban phim: cho cuoc dua ket thuc
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void startDaemon(Runnable r, String threadName) {
        Thread t = new Thread(r, threadName);
        t.setDaemon(true);
        t.start();
    }

    private static String ask(Scanner sc, String prompt, String def) {
        System.out.print(prompt + (def != null ? " [" + def + "]" : "") + ": ");
        String s = sc.nextLine().trim();
        return s.isEmpty() && def != null ? def : s;
    }

    public static void main(String[] args) {
        System.out.println("NHOM 09");

        String host;
        String name;
        int udpPort;
        boolean auto;
        try {
            if (args.length >= 3) {
                host = args[0];
                name = args[1];
                udpPort = Integer.parseInt(args[2]);
                auto = args.length >= 4 && args[3].equalsIgnoreCase("auto");
            } else {
                Scanner sc = new Scanner(System.in);
                host = ask(sc, "Dia chi server (IP hoac ten may)", "localhost");
                name = ask(sc, "Ten nguoi choi (khong dau)", "Player");
                udpPort = Integer.parseInt(ask(sc, "Cong UDP de nhan trang thai", "9001"));
                auto = ask(sc, "Che do tu lai? (c/k)", "k").equalsIgnoreCase("c");
            }
        } catch (NumberFormatException e) {
            System.out.println("Cong UDP phai la so nguyen.");
            return;
        }
        name = name.replaceAll("\\s+", "_");
        new RaceClient(host, name, udpPort, auto).run();
    }
}