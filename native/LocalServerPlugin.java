package ir.shahbarg.pasur;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@CapacitorPlugin(name = "LocalServer")
public class LocalServerPlugin extends Plugin {
    private static final int TARGET = 62;
    private static final int SUR_VALUE = 5;
    private static final int SUR_LIMIT = 50;
    private static final int TURN_SECONDS = 30;
    private static final String SUITS = "SHDC";
    private static final String RANKS = "A23456789TJQK";

    private volatile boolean running = false;
    private ServerSocket serverSocket = null;
    private int serverPort = 8000;
    private final SecureRandom rng = new SecureRandom();

    private final Object lock = new Object();
    private final Map<String, JSONObject> players = new HashMap<>();
    private final Map<String, GameRoom> rooms = new HashMap<>();

    static class GameRoom {
        String code;
        int count = 2;
        String difficulty = "medium";
        String mode = "create";
        boolean ranked = true;
        List<String> players = new ArrayList<>();
        int[] score = new int[]{0, 0};
        int dealer = 0;
        int round = 0;
        int version = 0;
        int move = 0;
        String status = "waiting";
        List<List<String>> hands = new ArrayList<>();
        List<String> board = new ArrayList<>();
        List<List<String>> taken = new ArrayList<>();
        int[] sur = new int[]{0, 0};
        List<String> deck = new ArrayList<>();
        int turn = 0;
        int phase = 0;
        Integer last = null;
        JSONArray report = null;
        Integer winner = null;
        Set<Integer> ready = new HashSet<>();
        List<JSONObject> chat = new ArrayList<>();
        String message = "در انتظار ورود حریف...";
        JSONObject event = null;
        double deadline = 0;
        double botAt = 0;
        double updated = 0;
    }

    @PluginMethod
    public void startServer(PluginCall call) {
        synchronized (lock) {
            if (running && serverSocket != null && !serverSocket.isClosed()) {
                call.resolve(buildStatus());
                return;
            }
            Exception lastErr = null;
            for (int p = 8000; p <= 8010; p++) {
                try {
                    ServerSocket ss = new ServerSocket(p, 32, InetAddress.getByName("0.0.0.0"));
                    serverSocket = ss;
                    serverPort = p;
                    running = true;
                    Thread acceptThread = new Thread(this::acceptLoop, "ShahBargLocalServer");
                    acceptThread.setDaemon(true);
                    acceptThread.start();
                    call.resolve(buildStatus());
                    return;
                } catch (Exception e) {
                    lastErr = e;
                }
            }
            call.reject("امکان راه‌اندازی سرور داخلی وجود ندارد: " + (lastErr != null ? lastErr.getMessage() : "نامشخص"));
        }
    }

    @PluginMethod
    public void stopServer(PluginCall call) {
        synchronized (lock) {
            running = false;
            try {
                if (serverSocket != null) serverSocket.close();
            } catch (Exception ignored) {}
            serverSocket = null;
            call.resolve(buildStatus());
        }
    }

    @PluginMethod
    public void getStatus(PluginCall call) {
        call.resolve(buildStatus());
    }

    @Override
    protected void handleOnDestroy() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {}
        super.handleOnDestroy();
    }

    private JSObject buildStatus() {
        JSObject ret = new JSObject();
        String ip = getLocalIpAddress();
        ret.put("running", running);
        ret.put("port", serverPort);
        ret.put("ip", ip);
        ret.put("url", "http://" + ip + ":" + serverPort);
        ret.put("localUrl", "http://127.0.0.1:" + serverPort);
        return ret;
    }

    private String getLocalIpAddress() {
        String fallback = "127.0.0.1";
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return fallback;
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName().toLowerCase();
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                for (InetAddress addr : Collections.list(addrs)) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (host == null) continue;
                        if (name.contains("ap") || name.contains("swlan") || name.contains("wlan") || name.contains("rndis")) {
                            return host;
                        }
                        if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                            fallback = host;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket client = serverSocket.accept();
                Thread t = new Thread(() -> handleClient(client), "ShahBargClient");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
            int prev1 = -1, prev2 = -1, prev3 = -1;
            int b;
            while ((b = in.read()) != -1) {
                headerBuf.write(b);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') break;
                if (headerBuf.size() > 16384) return;
                prev3 = prev2;
                prev2 = prev1;
                prev1 = b;
            }
            if (headerBuf.size() == 0) return;

            String headerStr = headerBuf.toString("UTF-8");
            String[] lines = headerStr.split("\r\n");
            if (lines.length == 0) return;
            String[] reqLine = lines[0].split(" ");
            if (reqLine.length < 2) return;
            String method = reqLine[0].toUpperCase();
            String path = reqLine[1].split("\\?")[0];

            int contentLength = 0;
            for (int i = 1; i < lines.length; i++) {
                String lower = lines[i].toLowerCase();
                if (lower.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(lines[i].substring(15).trim());
                    } catch (Exception ignored) {}
                }
            }

            if (method.equals("OPTIONS")) {
                sendResponse(out, 204, "text/plain; charset=utf-8", new byte[0]);
                return;
            }

            if (method.equals("GET") && (path.equals("/") || path.equals("/status"))) {
                String html = "<!DOCTYPE html><html dir='rtl' lang='fa'><meta charset='utf-8'><body style='background:#0b221c;color:#eac273;font-family:sans-serif;text-align:center;padding:40px'><h2>سرور داخلی شاه‌برگ فعال است</h2><p>پورت: " + serverPort + "</p></body></html>";
                sendResponse(out, 200, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8));
                return;
            }

            if (!method.equals("POST") || !path.equals("/api")) {
                JSONObject err = new JSONObject().put("error", "مسیر نامعتبر");
                sendResponse(out, 404, "application/json; charset=utf-8", err.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }

            if (contentLength < 0 || contentLength > 20000) {
                JSONObject err = new JSONObject().put("error", "درخواست نامعتبر");
                sendResponse(out, 400, "application/json; charset=utf-8", err.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }

            byte[] bodyBytes = new byte[contentLength];
            int read = 0;
            while (read < contentLength) {
                int r = in.read(bodyBytes, read, contentLength - read);
                if (r == -1) break;
                read += r;
            }
            String bodyStr = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
            JSONObject data = bodyStr.trim().isEmpty() ? new JSONObject() : new JSONObject(bodyStr);

            JSONObject result;
            synchronized (lock) {
                result = processApi(data);
            }
            sendResponse(out, 200, "application/json; charset=utf-8", result.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            try {
                JSONObject err = new JSONObject().put("error", e.getMessage());
                sendResponse(socket.getOutputStream(), 400, "application/json; charset=utf-8", err.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
        } catch (Exception e) {
            try {
                JSONObject err = new JSONObject().put("error", "خطای سرور داخلی");
                sendResponse(socket.getOutputStream(), 500, "application/json; charset=utf-8", err.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {}
        }
    }

    private void sendResponse(OutputStream out, int code, String contentType, byte[] body) throws Exception {
        String statusText = code == 200 ? "OK" : code == 204 ? "No Content" : code == 400 ? "Bad Request" : code == 404 ? "Not Found" : "Error";
        String headers = "HTTP/1.1 " + code + " " + statusText + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                + "Access-Control-Allow-Headers: Content-Type\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        if (body.length > 0) out.write(body);
        out.flush();
    }

    // ---------- Game Logic ----------

    private double nowSec() {
        return System.currentTimeMillis() / 1000.0;
    }

    private char rankOf(String card) {
        return card.charAt(0);
    }

    private int numberOf(String card) {
        char r = rankOf(card);
        if (r == 'A') return 1;
        if (r == 'T') return 10;
        if (r >= '2' && r <= '9') return r - '0';
        return 0;
    }

    private List<List<String>> options(String card, List<String> board) {
        char r = rankOf(card);
        List<List<String>> results = new ArrayList<>();
        if (r == 'J') {
            List<String> take = new ArrayList<>();
            for (String c : board) {
                char cr = rankOf(c);
                if (cr != 'Q' && cr != 'K') take.add(c);
            }
            if (!take.isEmpty()) results.add(take);
            return results;
        }
        if (r == 'Q' || r == 'K') {
            for (String c : board) {
                if (rankOf(c) == r) {
                    List<String> single = new ArrayList<>();
                    single.add(c);
                    results.add(single);
                }
            }
            return results;
        }
        int need = 11 - numberOf(card);
        List<String> nums = new ArrayList<>();
        for (String c : board) if (numberOf(c) > 0) nums.add(c);
        findSums(nums, 0, need, new ArrayList<>(), results);
        return results;
    }

    private void findSums(List<String> cards, int start, int remaining, List<String> selected, List<List<String>> results) {
        if (remaining == 0) {
            results.add(new ArrayList<>(selected));
            return;
        }
        for (int i = start; i < cards.size(); i++) {
            int val = numberOf(cards.get(i));
            if (val <= remaining) {
                selected.add(cards.get(i));
                findSums(cards, i + 1, remaining - val, selected, results);
                selected.remove(selected.size() - 1);
            }
        }
    }

    private int cardPoints(List<String> cards) {
        int s = 0;
        for (String c : cards) {
            char r = rankOf(c);
            if (r == 'A' || r == 'J') s++;
            if (c.equals("2C")) s += 2;
            if (c.equals("TD")) s += 3;
        }
        return s;
    }

    private int clubCount(List<String> cards) {
        int n = 0;
        for (String c : cards) if (c.charAt(1) == 'C') n++;
        return n;
    }

    private String cleanName(String s) {
        String t = s == null ? "" : s.trim();
        if (t.length() > 18) t = t.substring(0, 18);
        return t.isEmpty() ? "بازیکن" : t;
    }

    private String randomHex(int bytesLen) {
        byte[] b = new byte[bytesLen];
        rng.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private JSONObject playerInfo(String pid) throws Exception {
        if (pid.startsWith("BOT")) {
            return new JSONObject()
                    .put("name", "کامپیوتر " + pid.substring(3))
                    .put("avatar", 5)
                    .put("wins", 0)
                    .put("losses", 0);
        }
        JSONObject p = players.get(pid);
        if (p == null) {
            return new JSONObject().put("name", "بازیکن").put("avatar", 0).put("wins", 0).put("losses", 0);
        }
        return new JSONObject(p.toString());
    }

    private String generateRoomCode() {
        while (true) {
            String code = String.valueOf(100000 + rng.nextInt(900000));
            if (!rooms.containsKey(code)) return code;
        }
    }

    private void deal(GameRoom g) {
        for (int r = 0; r < 4; r++) {
            for (int i = 0; i < g.count; i++) {
                int seat = (g.dealer + 1 + i) % g.count;
                if (!g.deck.isEmpty()) {
                    g.hands.get(seat).add(g.deck.remove(g.deck.size() - 1));
                }
            }
        }
        g.phase++;
    }

    private boolean canSur(GameRoom g, String card, int t) {
        int lastPhase = 12 / g.count;
        if (rankOf(card) == 'J') return false;
        if (g.score[t] >= SUR_LIMIT) return false;
        if (g.phase == lastPhase) return false;
        return true;
    }

    private void startRound(GameRoom g) {
        List<String> deck = new ArrayList<>();
        for (int si = 0; si < SUITS.length(); si++) {
            for (int ri = 0; ri < RANKS.length(); ri++) {
                deck.add("" + RANKS.charAt(ri) + SUITS.charAt(si));
            }
        }
        Collections.shuffle(deck, rng);
        g.deck = deck;
        g.hands = new ArrayList<>();
        for (int i = 0; i < g.count; i++) g.hands.add(new ArrayList<>());
        g.board = new ArrayList<>();
        g.taken = new ArrayList<>();
        g.taken.add(new ArrayList<>());
        g.taken.add(new ArrayList<>());
        g.sur = new int[]{0, 0};
        g.last = null;
        g.phase = 0;
        g.round++;
        g.turn = (g.dealer + 1) % g.count;
        g.status = "playing";
        g.ready.clear();
        g.report = null;
        g.winner = null;

        deal(g);

        List<String> rejected = new ArrayList<>();
        while (g.board.size() < 4 && !deck.isEmpty()) {
            String card = deck.remove(deck.size() - 1);
            if (rankOf(card) == 'J') rejected.add(card);
            else g.board.add(card);
        }
        deck.addAll(rejected);
        Collections.shuffle(deck, rng);

        g.message = "دور جدید آغاز شد";
        g.deadline = nowSec() + TURN_SECONDS;
        g.botAt = nowSec() + 1.0;
        g.move++;
        try {
            g.event = new JSONObject().put("type", "deal").put("id", g.move);
        } catch (Exception ignored) {}
        g.version++;
        g.updated = nowSec();
    }

    private void endRound(GameRoom g) throws Exception {
        if (g.last != null) {
            g.taken.get(g.last).addAll(g.board);
            g.board.clear();
        }
        JSONArray report = new JSONArray();
        for (int t = 0; t < 2; t++) {
            List<String> cards = g.taken.get(t);
            int aces = 0, jacks = 0;
            for (String c : cards) {
                if (rankOf(c) == 'A') aces++;
                if (rankOf(c) == 'J') jacks++;
            }
            int two = cards.contains("2C") ? 2 : 0;
            int ten = cards.contains("TD") ? 3 : 0;
            int cc = clubCount(cards);
            int bonus = cc >= 7 ? 7 : 0;
            int surScore = g.sur[t] * SUR_VALUE;
            int total = aces + jacks + two + ten + bonus + surScore;
            g.score[t] += total;
            report.put(new JSONObject()
                    .put("aces", aces).put("jacks", jacks)
                    .put("two", two).put("ten", ten)
                    .put("clubs", cc).put("bonus", bonus)
                    .put("sur", surScore).put("total", total));
        }
        g.report = report;
        g.dealer = (g.dealer + 1) % g.count;
        g.deadline = 0;

        int a = g.score[0], b = g.score[1];
        if (Math.max(a, b) >= TARGET && a != b) {
            int winner = a > b ? 0 : 1;
            g.winner = winner;
            g.status = "finished";
            g.message = "🏆 بازی به پایان رسید";
            if (g.ranked) {
                for (int i = 0; i < g.players.size(); i++) {
                    String pid = g.players.get(i);
                    if (pid.startsWith("BOT")) continue;
                    JSONObject p = players.get(pid);
                    if (p == null) continue;
                    if (i % 2 == winner) p.put("wins", p.optInt("wins", 0) + 1);
                    else p.put("losses", p.optInt("losses", 0) + 1);
                }
            }
        } else {
            g.status = "result";
            g.message = "دور به پایان رسید";
        }
    }

    private boolean sameSet(List<String> a, List<String> b) {
        if (a.size() != b.size()) return false;
        return new HashSet<>(a).equals(new HashSet<>(b));
    }

    private void playCard(GameRoom g, int seat, String card, List<String> selected) throws Exception {
        if (!g.status.equals("playing")) throw new IllegalArgumentException("بازی فعال نیست");
        if (seat != g.turn) throw new IllegalArgumentException("نوبت شما نیست");
        if (card == null || !g.hands.get(seat).contains(card)) throw new IllegalArgumentException("این کارت در دست شما نیست");
        if (new HashSet<>(selected).size() != selected.size()) throw new IllegalArgumentException("انتخاب تکراری");
        for (String c : selected) {
            if (!g.board.contains(c)) throw new IllegalArgumentException("کارت انتخابی روی زمین نیست");
        }

        List<List<String>> valid = options(card, g.board);
        if (!valid.isEmpty()) {
            boolean ok = false;
            for (List<String> combo : valid) {
                if (sameSet(combo, selected)) { ok = true; break; }
            }
            if (!ok) throw new IllegalArgumentException("ترکیب انتخابی صحیح نیست");
        } else if (!selected.isEmpty()) {
            throw new IllegalArgumentException("امکان برداشت وجود ندارد");
        }

        List<String> prevBoard = new ArrayList<>(g.board);
        g.hands.get(seat).remove(card);
        int t = seat % 2;
        String name = playerInfo(g.players.get(seat)).optString("name", "بازیکن");
        String effect = "drop";

        if (!selected.isEmpty()) {
            g.board.removeAll(selected);
            g.taken.get(t).addAll(selected);
            g.taken.get(t).add(card);
            g.last = t;
            g.message = name + "، " + selected.size() + " کارت برداشت";
            effect = "take";
            if (g.board.isEmpty() && canSur(g, card, t)) {
                if (g.sur[1 - t] > 0) {
                    g.sur[1 - t]--;
                    g.message = "🔥 سور حریف خنثی شد!";
                } else {
                    g.sur[t]++;
                    g.message = "🔥 سور! " + name;
                }
                effect = "sur";
            }
        } else {
            g.board.add(card);
            g.message = name + " یک کارت روی زمین گذاشت";
        }

        g.turn = (seat + 1) % g.count;
        g.move++;
        JSONObject ev = new JSONObject()
                .put("type", effect).put("seat", seat).put("card", card)
                .put("selected", new JSONArray(selected)).put("id", g.move)
                .put("name", name).put("round", g.round).put("phase", g.phase)
                .put("before", new JSONArray(prevBoard)).put("after", new JSONArray(g.board))
                .put("message", g.message);

        boolean anyHand = false;
        for (List<String> h : g.hands) if (!h.isEmpty()) anyHand = true;
        if (!anyHand) {
            if (!g.deck.isEmpty()) {
                deal(g);
                g.message += " — پخش کارت جدید";
                ev.put("deal", true);
            } else {
                endRound(g);
            }
        }
        g.event = ev;
        if (g.status.equals("playing")) g.deadline = nowSec() + TURN_SECONDS;
        g.botAt = nowSec() + 0.9 + rng.nextDouble() * 0.6;
        g.version++;
        g.updated = nowSec();
    }

    private void computerMove(GameRoom g, String level) throws Exception {
        if (!g.status.equals("playing")) return;
        int seat = g.turn;
        int t = seat % 2;
        double bestVal = -999999;
        String bestCard = null;
        List<String> bestSel = new ArrayList<>();

        for (String card : g.hands.get(seat)) {
            List<List<String>> choices = options(card, g.board);
            if (choices.isEmpty()) {
                choices = new ArrayList<>();
                choices.add(new ArrayList<>());
            }
            for (List<String> sel : choices) {
                double val = rng.nextDouble();
                if (!sel.isEmpty()) {
                    List<String> gained = new ArrayList<>(sel);
                    gained.add(card);
                    val += sel.size() * 2;
                    val += cardPoints(gained) * 9;
                    val += clubCount(gained) * 4;
                    if (sel.size() == g.board.size() && canSur(g, card, t)) val += 45;
                    if (rankOf(card) == 'J') val -= 3;
                } else {
                    List<String> one = new ArrayList<>();
                    one.add(card);
                    val -= cardPoints(one) * 8;
                    if (card.charAt(1) == 'C') val -= 3;
                    if (rankOf(card) == 'J') val -= 6;
                }
                if ("easy".equals(level)) val = rng.nextDouble() * 5 + (sel.isEmpty() ? 0 : 2);
                if (val > bestVal) {
                    bestVal = val;
                    bestCard = card;
                    bestSel = sel;
                }
            }
        }
        if (bestCard != null) playCard(g, seat, bestCard, bestSel);
    }

    private JSONObject liveScore(GameRoom g, int t) throws Exception {
        List<String> cards = g.taken.get(t);
        int aces = 0, jacks = 0;
        for (String c : cards) {
            if (rankOf(c) == 'A') aces++;
            if (rankOf(c) == 'J') jacks++;
        }
        int two = cards.contains("2C") ? 2 : 0;
        int ten = cards.contains("TD") ? 3 : 0;
        int cc = clubCount(cards);
        int bonus = cc >= 7 ? 7 : 0;
        int sur = g.sur[t] * SUR_VALUE;
        int current = aces + jacks + two + ten + bonus + sur;
        int confirmed = g.score[t];
        int total = g.status.equals("playing") ? confirmed + current : confirmed;
        return new JSONObject()
                .put("aces", aces).put("jacks", jacks)
                .put("two", two).put("ten", ten)
                .put("clubCount", cc).put("bonus", bonus)
                .put("sur", sur).put("current", current)
                .put("confirmed", confirmed).put("total", total);
    }

    private void tickRoom(GameRoom g) throws Exception {
        if (!g.status.equals("playing")) return;
        String pid = g.players.get(g.turn);
        double now = nowSec();
        if (pid.startsWith("BOT") && now >= g.botAt) {
            computerMove(g, g.difficulty);
        } else if (!pid.startsWith("BOT") && g.deadline > 0 && now >= g.deadline) {
            computerMove(g, "easy");
        }
    }

    private JSONObject buildState(GameRoom g, String pid) throws Exception {
        tickRoom(g);
        int seat = g.players.indexOf(pid);
        int t = seat % 2;

        JSONArray playersArr = new JSONArray();
        for (String p : g.players) playersArr.put(playerInfo(p));

        JSONArray handCounts = new JSONArray();
        for (int i = 0; i < g.count; i++) {
            handCounts.put(i < g.hands.size() ? g.hands.get(i).size() : 0);
        }

        JSONObject choicesObj = new JSONObject();
        if (g.status.equals("playing") && g.turn == seat && seat < g.hands.size()) {
            for (String c : g.hands.get(seat)) {
                JSONArray opts = new JSONArray();
                for (List<String> combo : options(c, g.board)) {
                    opts.put(new JSONArray(combo));
                }
                choicesObj.put(c, opts);
            }
        }

        JSONArray chatArr = new JSONArray();
        for (JSONObject m : g.chat) chatArr.put(m);

        return new JSONObject()
                .put("code", g.code)
                .put("count", g.count)
                .put("players", playersArr)
                .put("me", seat)
                .put("team", t)
                .put("hand", seat < g.hands.size() ? new JSONArray(g.hands.get(seat)) : new JSONArray())
                .put("handCounts", handCounts)
                .put("board", new JSONArray(g.board))
                .put("score", new JSONArray().put(g.score[0]).put(g.score[1]))
                .put("sur", new JSONArray().put(g.sur[0]).put(g.sur[1]))
                .put("clubs", new JSONArray().put(clubCount(g.taken.get(0))).put(clubCount(g.taken.get(1))))
                .put("taken", new JSONArray().put(g.taken.get(0).size()).put(g.taken.get(1).size()))
                .put("turn", g.turn)
                .put("phase", g.phase)
                .put("round", g.round)
                .put("deck", g.deck.size())
                .put("status", g.status)
                .put("message", g.message)
                .put("choices", choicesObj)
                .put("history", new JSONArray())
                .put("live", new JSONArray().put(liveScore(g, 0)).put(liveScore(g, 1)))
                .put("target", TARGET)
                .put("winner", g.winner == null ? JSONObject.NULL : g.winner)
                .put("report", g.report == null ? JSONObject.NULL : g.report)
                .put("chat", chatArr)
                .put("seconds", Math.max(0, g.deadline - nowSec()))
                .put("ready", g.ready.contains(seat))
                .put("move", g.move)
                .put("version", g.version)
                .put("event", g.event == null ? JSONObject.NULL : g.event);
    }

    private JSONObject processApi(JSONObject data) throws Exception {
        String action = data.optString("action", "");

        if (action.equals("register")) {
            String token = randomHex(32);
            JSONObject prof = new JSONObject()
                    .put("name", cleanName(data.optString("name", "")))
                    .put("avatar", Math.max(0, Math.min(7, data.optInt("avatar", 0))))
                    .put("wins", 0)
                    .put("losses", 0);
            players.put(token, prof);
            return new JSONObject().put("token", token).put("profile", new JSONObject(prof.toString()));
        }

        String token = data.optString("token", "");
        if (token.isEmpty() || !players.containsKey(token)) {
            throw new IllegalArgumentException("نشست معتبر نیست");
        }
        JSONObject user = players.get(token);

        if (action.equals("profile")) return new JSONObject(user.toString());

        if (action.equals("edit")) {
            user.put("name", cleanName(data.optString("name", "")));
            user.put("avatar", Math.max(0, Math.min(7, data.optInt("avatar", 0))));
            return new JSONObject(user.toString());
        }

        if (action.equals("ranking")) {
            JSONArray arr = new JSONArray();
            for (JSONObject p : players.values()) {
                if (p.optInt("wins", 0) + p.optInt("losses", 0) > 0) arr.put(new JSONObject(p.toString()));
            }
            return new JSONObject().put("ranking", arr);
        }

        if (action.equals("create") || action.equals("match") || action.equals("bot")) {
            int count = data.optInt("count", 2) == 4 ? 4 : 2;
            String difficulty = data.optString("difficulty", "medium");

            if (action.equals("match")) {
                for (GameRoom existing : rooms.values()) {
                    if (existing.status.equals("waiting") && existing.mode.equals("match") && existing.count == count && !existing.players.contains(token)) {
                        existing.players.add(token);
                        if (existing.players.size() == existing.count) {
                            startRound(existing);
                        } else {
                            existing.version++;
                            existing.message = "در انتظار " + (existing.count - existing.players.size()) + " بازیکن دیگر...";
                        }
                        return new JSONObject().put("room", existing.code);
                    }
                }
            }

            GameRoom g = new GameRoom();
            g.code = generateRoomCode();
            g.count = count;
            g.difficulty = difficulty;
            g.mode = action;
            g.ranked = !action.equals("bot");
            g.dealer = rng.nextInt(count);
            g.players.add(token);
            g.taken.add(new ArrayList<>());
            g.taken.add(new ArrayList<>());
            for (int i = 0; i < count; i++) g.hands.add(new ArrayList<>());
            g.updated = nowSec();

            if (action.equals("bot")) {
                for (int i = 1; i < count; i++) g.players.add("BOT" + i);
                startRound(g);
            } else {
                g.message = "کد اتاق: " + g.code + " — منتظر حریف...";
                g.version++;
            }
            rooms.put(g.code, g);
            return new JSONObject().put("room", g.code);
        }

        String code = data.optString("room", "");
        GameRoom g = rooms.get(code);
        if (g == null) throw new IllegalArgumentException("اتاق پیدا نشد یا منقضی شده است");

        if (action.equals("join")) {
            if (!g.players.contains(token)) {
                if (!g.status.equals("waiting") || g.players.size() >= g.count) {
                    throw new IllegalArgumentException("ظرفیت اتاق تکمیل است");
                }
                g.players.add(token);
                if (g.players.size() == g.count) startRound(g);
                else {
                    g.version++;
                    g.message = "در انتظار " + (g.count - g.players.size()) + " بازیکن دیگر...";
                }
            }
            return new JSONObject().put("room", code);
        }

        if (!g.players.contains(token)) throw new IllegalArgumentException("عضو اتاق نیستید");
        int seat = g.players.indexOf(token);

        if (action.equals("state")) return buildState(g, token);

        if (action.equals("play")) {
            if (data.optInt("move", -1) != g.move) throw new IllegalArgumentException("وضعیت بازی تغییر کرده است");
            List<String> sel = new ArrayList<>();
            JSONArray selArr = data.optJSONArray("selected");
            if (selArr != null) {
                for (int i = 0; i < selArr.length(); i++) sel.add(selArr.getString(i));
            }
            playCard(g, seat, data.optString("card", ""), sel);
            return new JSONObject().put("ok", true);
        }

        if (action.equals("next")) {
            if (!g.status.equals("result")) throw new IllegalArgumentException("دور بعد قابل شروع نیست");
            g.ready.add(seat);
            boolean allReady = true;
            for (int i = 0; i < g.players.size(); i++) {
                if (!g.players.get(i).startsWith("BOT") && !g.ready.contains(i)) {
                    allReady = false;
                    break;
                }
            }
            if (allReady) startRound(g);
            else {
                g.version++;
                g.message = "منتظر تأیید بازیکن دیگر...";
            }
            return new JSONObject().put("ok", true);
        }

        if (action.equals("chat")) {
            String text = data.optString("text", "").trim();
            if (text.length() > 100) text = text.substring(0, 100);
            if (text.isEmpty()) throw new IllegalArgumentException("پیام خالی است");
            g.chat.add(new JSONObject().put("name", user.optString("name")).put("text", text).put("seat", seat));
            if (g.chat.size() > 30) g.chat = g.chat.subList(g.chat.size() - 30, g.chat.size());
            g.version++;
            return new JSONObject().put("ok", true);
        }

        if (action.equals("leave")) {
            if (g.status.equals("waiting")) {
                g.players.remove(token);
                if (g.players.isEmpty()) rooms.remove(code);
            } else {
                g.players.set(seat, "BOT" + (seat + 1));
                g.ranked = false;
                boolean allBots = true;
                for (String p : g.players) if (!p.startsWith("BOT")) allBots = false;
                if (allBots) rooms.remove(code);
            }
            g.version++;
            return new JSONObject().put("ok", true);
        }

        throw new IllegalArgumentException("درخواست نامعتبر");
    }
}
