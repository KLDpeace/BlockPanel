import com.mccontroller.mc.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 桌面 JVM 端到端测试：验证 Pure Java MC 引擎连接 1.12.2 Forge FML1 / 1.20.1 Forge FML3 / 1.21.1 Fabric 的全流程。
 */
public final class McEngineTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        String mapJson = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
        ProtocolMap pmap = new ProtocolMap(mapJson);
        int port112 = Integer.parseInt(args[1]);
        int port120 = Integer.parseInt(args[2]);
        int port121 = Integer.parseInt(args[3]);

        // ---------- 1) 1.12.2 Forge FML1 + 状态同步 + 玩家加入通知 + 开创检测 + 单条删除 ----------
        {
            List<String> joinedEvents = Collections.synchronizedList(new ArrayList<>());
            List<String> creativeEvents = Collections.synchronizedList(new ArrayList<>());
            McControllerClient client = new McControllerClient(pmap, new McControllerClient.Listener() {
                @Override public void onStateChanged(Map<String, Object> snapshot) {}
                @Override public void onTerminalLine(Map<String, Object> entry) {}
                @Override public void onPlayerJoined(String username, int onlineCount) {
                    joinedEvents.add(username + ":" + onlineCount);
                }
                @Override public void onPlayerCreative(String username, boolean onJoin) {
                    creativeEvents.add(username + ":" + onJoin);
                }
            });
            client.setJoinNotifyGraceMs(350L);
            ServerPinger.PingResult ping = client.pingOnly("127.0.0.1", port112);
            check("forge-fml1".equals(ping.loader), "1.12.2 loader=" + ping.loader);
            check("1.12.2".equals(ping.version), "1.12.2 version=" + ping.version);
            check(ping.mods.size() == 3, "1.12.2 mods=" + ping.mods.size());
            check(ping.samplePlayers.size() == 2, "1.12.2 sample=" + ping.samplePlayers.size());

            McControllerClient.Config cfg = new McControllerClient.Config();
            cfg.host = "127.0.0.1";
            cfg.port = port112;
            cfg.username = "Root112";
            cfg.autoReconnect = false;
            client.connect(cfg);
            waitOnline(client, 6000);
            Thread.sleep(1000);

            Map<String, Object> snap = client.getSnapshot();
            check(Json.num(snap, "opLevel", 0) == 4, "1.12.2 opLevel=" + snap.get("opLevel"));
            check(Json.num(snap, "onlinePlayers", 0) == 3, "1.12.2 players=" + snap.get("onlinePlayers"));
            check("noon".equals(Json.str(snap, "worldTimeSlot", "")), "1.12.2 worldTimeSlot=" + snap.get("worldTimeSlot"));
            check("rain".equals(Json.str(snap, "worldWeather", "")), "1.12.2 worldWeather=" + snap.get("worldWeather"));
            check(Json.num(snap, "selfGamemode", -1) == 1, "1.12.2 selfGamemode=" + snap.get("selfGamemode"));
            check(Json.num(snap, "worldDifficulty", -1) == 2, "1.12.2 worldDifficulty=" + snap.get("worldDifficulty"));
            check(joinedEvents.size() == 1 && "Charlie:3".equals(joinedEvents.get(0)), "1.12.2 joinedEvents=" + joinedEvents);
            check(creativeEvents.size() == 1 && "Charlie:false".equals(creativeEvents.get(0)), "1.12.2 creativeEvents=" + creativeEvents);

            // 验证 3D 玩家视角追踪与 4 区块面剔除输出
            client.startSpectate("Alice");
            Map<String, Object> pov = client.getPovSnapshot(-1, true);
            check(Boolean.TRUE.equals(pov.get("lockedEntity")), "1.12.2 pov lockedEntity=" + pov.get("lockedEntity"));
            check(Json.num(pov, "chunkCount", 0) == 1, "1.12.2 pov chunkCount=" + pov.get("chunkCount"));
            check(Json.num(pov, "faceCount", 0) > 100, "1.12.2 pov faceCount=" + pov.get("faceCount"));
            check(!Json.str(pov, "facesB64", "").isEmpty(), "1.12.2 pov facesB64 non-empty");
            client.stopSpectate();

            List<Map<String, Object>> beforeLog = client.getTerminalLogCopy();
            check(!beforeLog.isEmpty(), "terminal log not empty");
            String delId = String.valueOf(beforeLog.get(0).get("id"));
            check(client.deleteTerminalEntry(delId), "deleteTerminalEntry should succeed");
            check(client.getTerminalLogCopy().size() == beforeLog.size() - 1, "terminal log shrunk by 1");

            Map<String, Object> r1 = client.execCommand("/op 123", 2000);
            check(Boolean.TRUE.equals(r1.get("ok")), "1.12.2 exec ok");
            check(Boolean.FALSE.equals(r1.get("timedOut")), "1.12.2 exec not timedOut");
            @SuppressWarnings("unchecked")
            List<String> replies = (List<String>) r1.get("replies");
            check(!replies.isEmpty() && replies.get(0).contains("123"), "1.12.2 reply=" + replies);

            client.shutdown();
            System.out.println("PASS Java Engine: 1.12.2 Forge FML1 + OP + WorldSync + JoinNotify + CreativeAlert + DelLog + Receipt (" + replies.get(0) + ")");
        }

        // ---------- 2) 1.20.1 Forge FML3 + AuthMe ----------
        {
            McControllerClient client = new McControllerClient(pmap, null);
            ServerPinger.PingResult ping = client.pingOnly("127.0.0.1", port120);
            check("forge-fml3".equals(ping.loader), "1.20.1 loader=" + ping.loader);
            check(ping.mods.size() == 3, "1.20.1 forgeData.d mods=" + ping.mods.size());

            McControllerClient.Config cfg = new McControllerClient.Config();
            cfg.host = "127.0.0.1";
            cfg.port = port120;
            cfg.username = "Admin20";
            cfg.authmePassword = "secret123";
            cfg.autoReconnect = false;
            client.connect(cfg);
            waitOnline(client, 6000);
            Thread.sleep(1300); // 等 AuthMe 自动 /login 发送完成

            Map<String, Object> r = client.execCommand("/gamemode creative", 2000);
            @SuppressWarnings("unchecked")
            List<String> replies = (List<String>) r.get("replies");
            check(!replies.isEmpty() && replies.get(0).contains("creative"), "1.20.1 reply=" + replies);

            client.shutdown();
            System.out.println("PASS Java Engine: 1.20.1 Forge FML3 + AuthMe + Receipt (" + replies.get(0) + ")");
        }

        // ---------- 3) 1.21.1 Configuration + Fabric Sync + NBT Chat ----------
        {
            McControllerClient client = new McControllerClient(pmap, null);
            McControllerClient.Config cfg = new McControllerClient.Config();
            cfg.host = "127.0.0.1";
            cfg.port = port121;
            cfg.username = "Admin21";
            cfg.autoReconnect = false;
            client.connect(cfg);
            waitOnline(client, 6000);
            Thread.sleep(300);

            Map<String, Object> r = client.execCommand("/time set day", 2000);
            @SuppressWarnings("unchecked")
            List<String> replies = (List<String>) r.get("replies");
            check(!replies.isEmpty() && replies.get(0).contains("day"), "1.21.1 reply=" + replies);

            client.shutdown();
            System.out.println("PASS Java Engine: 1.21.1 Configuration + Fabric Sync + NBT Chat (" + replies.get(0) + ")");
        }

        System.out.println("\nALL JAVA MC ENGINE TESTS PASSED!");
    }

    private static void waitOnline(McControllerClient c, long timeoutMs) throws Exception {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            Map<String, Object> s = c.getSnapshot();
            if ("online".equals(s.get("state"))) return;
            Thread.sleep(40);
        }
        throw new AssertionError("Timeout waiting online, state=" + c.getSnapshot().get("state") + ", stage=" + c.getSnapshot().get("stage") + ", err=" + c.getSnapshot().get("error"));
    }
}
