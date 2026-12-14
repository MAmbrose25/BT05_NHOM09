package BT05;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Tuyen cua mot xe: cho xuat phat chung, roi chay theo nhip.
 * Lenh dieu khien tu client do tuyen phu "Cmd-<id>" doc va xu ly.
 * Neu day la ket noi lai giua cuoc dua thi tuyen nay chi doc lenh,
 * con viec lai xe do tuyen CarThread goc dam nhiem.
 * @author Nhóm 09
 */
public class CarThread extends Thread {

    private static final int JOIN_TIMEOUT_MS = 30000;

    private final Socket socket;
    private final RaceServer server;
    private final String remoteIp;
    private BufferedReader in;
    private PrintWriter out;
    private Car car;

    public CarThread(Socket socket, RaceServer server) {
        this.socket = socket;
        this.server = server;
        this.remoteIp = socket.getInetAddress().getHostAddress();
        setName("Conn-" + remoteIp + ":" + socket.getPort());
    }

    // nhieu tuyen (CarThread, Cmd, tuyen ket thuc cuoc dua) cung gui qua mot socket nen can dong bo
    private synchronized void send(String msg) {
        out.println(msg);
    }

    /** Duoc RaceServer goi khi cuoc dua ket thuc. */
    public void sendResult(String result) {
        send(result);
    }

    /** Log co kem IP client hien tai cua xe (R4). */
    private void clog(String msg) {
        String ip = (car != null) ? car.getClientAddress().getHostAddress() : remoteIp;
        RaceServer.log("[" + ip + "] " + msg);
    }

    private void closeQuietly() {
        try {
            socket.close();
        } catch (IOException ignored) { }
    }

    @Override
    public void run() {
        try {
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);

            RaceServer.log("Client ket noi: IP " + remoteIp
                    + ", ten may " + socket.getInetAddress().getHostName()
                    + ", cong " + socket.getPort());

            send(Config.CHAO);

            RaceServer.JoinResult jr = handleJoin();
            if (jr == null) {
                closeQuietly();
                return;
            }

            startCommandReader();   // tuyen phu doc lenh

            if (jr.rejoin) {
                // xe da co tuyen rieng dang chay; ket noi nay chi doc lenh
                send("START");
                return;
            }

            server.markReady(car);
            waitForStart();
            drive();                // chay theo nhip den khi xe dung
            server.carStopped();    // bao server: xe nay da dung

        } catch (SocketTimeoutException e) {
            RaceServer.log("Het thoi gian cho JOIN tu " + remoteIp + ", dong ket noi");
            send("ERR het thoi gian cho JOIN");
            closeQuietly();
        } catch (IOException e) {
            RaceServer.log("Loi ket noi voi " + remoteIp + ": " + e.getMessage());
            closeQuietly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closeQuietly();
        }
        // luu y: xe dung xong van KHONG dong socket, de con nhan RESULT
    }

    /** Doc dong JOIN <ten> <congUDP>. Tra ve null neu bi tu choi (da gui ERR). */
    private RaceServer.JoinResult handleJoin() throws IOException {
        socket.setSoTimeout(JOIN_TIMEOUT_MS);
        String line = in.readLine();
        if (line == null) {
            RaceServer.log("Client " + remoteIp + " dong ket noi truoc khi JOIN");
            return null;
        }

        String[] p = line.trim().split("\\s+");
        int udpPort = -1;
        if (p.length == 3 && p[0].equalsIgnoreCase("JOIN")) {
            try {
                udpPort = Integer.parseInt(p[2]);
            } catch (NumberFormatException ignored) { }
        }
        if (udpPort < 1 || udpPort > 65535) {
            send("ERR cu phap: JOIN <ten> <cong UDP>");
            RaceServer.log("JOIN sai cu phap tu " + remoteIp + ": " + line);
            return null;
        }

        RaceServer.JoinResult jr = server.join(p[1], socket.getInetAddress(), udpPort, this);
        if (jr.error != null) {
            send("ERR " + jr.error);
            RaceServer.log("Tu choi JOIN cua " + p[1] + " tu " + remoteIp + ": " + jr.error);
            return null;
        }

        car = jr.car;
        setName(jr.rejoin ? "Rejoin-" + car.getId() : "CarThread-" + car.getId());
        socket.setSoTimeout(Config.CLIENT_TIMEOUT_MS);   // client phai gui PING thuong xuyen

        send("OK " + car.getId() + " " + car.getLane());
        send(server.getTrack().mapString());
        clog((jr.rejoin ? "KET NOI LAI: " : "JOIN: ") + car.getName() + " -> xe " + car.getId()
                + ", lan " + car.getLane()
                + ", UDP " + car.getClientAddress().getHostAddress() + ":" + car.getUdpPort());
        return jr;
    }

    /** Cho tin hieu xuat phat chung, roi chuyen xe sang trang thai RUN. */
    private void waitForStart() throws InterruptedException {
        clog("Xe " + car.getId() + " san sang, cho xuat phat...");
        server.getStartSignal().await();
        if (car.getStatus() == Car.Status.WAIT) {
            car.setStatus(Car.Status.RUN);
        }
        send("START");
        clog("XUAT PHAT xe " + car.getId());
    }

    /**
     * Moi nhip cho xe tien len theo toc do hien tai, den khi xe khong con RUN.
     * Neu client mat ket noi thi xe dung lai cho, qua han thi bi loai (LOST).
     */
    private void drive() throws InterruptedException {
        Track track = server.getTrack();
        long lostSince = 0;
        while (car.getStatus() == Car.Status.RUN) {
            Thread.sleep(Config.TICK_MS);
            if (car.getStatus() != Car.Status.RUN) {
                break;   // co the da bi danh dau LOST (client QUIT) trong luc cho
            }

            if (!car.isConnected()) {
                long now = System.currentTimeMillis();
                if (lostSince == 0) {
                    lostSince = now;
                    clog("Xe " + car.getId() + " tam dung, cho client ket noi lai...");
                } else if (now - lostSince >= Config.RECONNECT_GRACE_MS) {
                    if (server.expireIfStillLost(car)) {
                        break;
                    }
                }
                continue;
            }
            if (lostSince != 0) {
                clog("Xe " + car.getId() + " da ket noi lai, tiep tuc chay");
                lostSince = 0;
            }

            Car.Status st = track.move(car);
            if (st == Car.Status.RUN && Config.LOG_TICK) {
                clog("Xe " + car.getId() + " (" + car.getName() + ") lan " + car.getLane()
                        + ", o " + car.getPos() + ", toc do " + car.getSpeed());
            }
        }

        switch (car.getStatus()) {
            case CRASH:
                clog("Xe " + car.getId() + " CHAM VAT CAN tai lan " + car.getLane()
                        + ", o " + car.getPos() + " -> bi loai");
                break;
            case FOUL:
                clog("Xe " + car.getId() + " VI PHAM chuyen lan -> bi xu thua");
                break;
            case FINISH:
                clog("Xe " + car.getId() + " VE DICH, hang " + car.getRank());
                break;
            case LOST:
                clog("Xe " + car.getId() + " MAT KET NOI qua lau -> bi loai");
                break;
            default:
                break;
        }
    }

    // ------------------- Tuyen phu doc lenh -------------------

    private void startCommandReader() {
        Thread t = new Thread(this::readCommands, "Cmd-" + car.getId());
        t.start();
    }

    private void readCommands() {
        String reason = "client ngat ket noi";
        boolean quit = false;
        try {
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) {
                    continue;
                }
                String cmd = line.toUpperCase();
                if (cmd.equals("PING")) {
                    send("PONG");
                    continue;
                }
                if (cmd.equals("QUIT")) {
                    send("BYE");
                    reason = "client thoat (QUIT)";
                    quit = true;
                    break;
                }
                String reply = execute(cmd);
                clog("Xe " + car.getId() + " lenh " + cmd + " -> " + reply);
                send(reply);
            }
        } catch (SocketTimeoutException e) {
            reason = "khong nhan duoc gi tu client trong " + (Config.CLIENT_TIMEOUT_MS / 1000)
                    + " giay (mat PING)";
        } catch (IOException e) {
            reason = "mat ket noi (" + e.getMessage() + ")";
        } finally {
            closeQuietly();
        }
        clog("Xe " + car.getId() + ": " + reason);
        server.connectionClosed(car, this, quit);
    }

    /** Thuc hien mot lenh dieu khien, tra ve dong phan hoi gui lai client. */
    private String execute(String cmd) {
        Car.Status st = car.getStatus();
        if (st == Car.Status.WAIT) {
            return "ERR chua xuat phat";
        }
        if (st != Car.Status.RUN) {
            return "ERR xe khong con chay";
        }
        switch (cmd) {
            case "FAST":
                return car.speedUp() ? "OK" : "ERR da dat toc do toi da";
            case "SLOW":
                return car.slowDown() ? "OK" : "ERR dang o toc do thap nhat";
            case "LEFT":
                return laneReply(server.getTrack().changeLane(car, -1));
            case "RIGHT":
                return laneReply(server.getTrack().changeLane(car, +1));
            default:
                return "ERR lenh khong hop le";
        }
    }

    private String laneReply(String result) {
        switch (result) {
            case "CRASH":
                return "ERR cham vat can, bi loai";
            case "FOUL":
                return "ERR vi pham: chuyen lan vao o co xe, bi xu thua";
            default:
                return result;   // "OK" hoac "ERR ..."
        }
    }
}