package BT05;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;

/**
 * Phat trang thai toan bo duong dua qua UDP, STATE_PER_SEC lan moi giay.
 * @author Nhóm 09
 */
public class StateBroadcaster extends Thread {

    private final RaceServer server;
    private final DatagramSocket socket;
    private int seq = 0;

    public StateBroadcaster(RaceServer server) throws SocketException {
        super("StateBroadcaster");
        this.server = server;
        this.socket = new DatagramSocket(Config.UDP_PORT);
        setDaemon(true);
    }

    private void broadcast() {
        seq++;
        String msg = "STATE " + seq + " " + server.getTrack().snapshot();
        byte[] data = msg.getBytes(StandardCharsets.UTF_8);
        int sent = 0;
        for (Car c : server.getTrack().getCars()) {
            try {
                socket.send(new DatagramPacket(data, data.length, c.getClientAddress(), c.getUdpPort()));
                sent++;
            } catch (IOException e) {
                RaceServer.log("Loi gui UDP toi xe " + c.getId() + ": " + e.getMessage());
            }
        }
        if (seq == 1 || seq % 10 == 0) {   // khoang 2 giay ghi log mot lan
            RaceServer.log("UDP STATE #" + seq + " -> " + sent + " client: " + msg);
        }
    }

    @Override
    public void run() {
        long period = 1000L / Config.STATE_PER_SEC;
        try {
            server.getStartSignal().await();
            RaceServer.log("Bat dau phat STATE tu cong UDP " + Config.UDP_PORT
                    + " (" + Config.STATE_PER_SEC + " lan/giay)");

            while (!server.isRaceOver()) {
                broadcast();
                Thread.sleep(period);
            }
            for (int i = 0; i < 3; i++) {   // vai goi cuoi de client thay trang thai ket thuc
                broadcast();
                Thread.sleep(period);
            }
            RaceServer.log("Ngung phat STATE (cuoc dua da ket thuc)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            socket.close();
        }
    }
}