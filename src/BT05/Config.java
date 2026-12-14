package BT05;

/**
 * @author Nhóm 09
 */
public class Config {

    public static final int MA_NHOM = 9;
    public static final int TCP_PORT = 7000 + MA_NHOM;   // 7009
    public static final int UDP_PORT = 8000 + MA_NHOM;   // 8009
    public static final String CHAO = "[G09] Dua xe mo phong";

    public static final int TRACK_LENGTH = 50;   // so o cua duong dua
    public static final int MIN_PLAYERS = 2;
    public static final int MAX_PLAYERS = 4;
    public static final int MAX_SPEED = 3;       // o moi nhip
    public static final int TICK_MS = 500;       // moi nhip xe chay 1 lan
    public static final int STATE_PER_SEC = 5;   // so goi STATE moi giay

    // true: co dong bo; false: tat dong bo de chung minh loi khi demo
    public static final boolean SAFE_MODE = true;
    // chi dung khi SAFE_MODE = false, de loi de xuat hien hon
    public static final int UNSAFE_DELAY_MS = 20;

    // true: server ghi log vi tri cua tung xe sau moi nhip
    public static final boolean LOG_TICK = true;

    // ---- Xu ly loi mang (R6) ----
    public static final int HEARTBEAT_MS = 5000;         // client gui PING moi 5 giay
    public static final int CLIENT_TIMEOUT_MS = 15000;   // 15 giay khong nhan duoc gi -> coi la mat ket noi
    public static final int RECONNECT_GRACE_MS = 15000;  // xe cho client ket noi lai toi da 15 giay
    public static final int RECONNECT_TRIES = 10;        // client thu ket noi lai toi da 10 lan
    public static final int RECONNECT_DELAY_MS = 2000;   // moi lan thu cach nhau 2 giay
    public static final int UDP_SILENCE_MS = 3000;       // client: 3 giay khong co STATE thi canh bao
}