package com.blockpanel.app.ai;

import android.content.Context;
import android.content.SharedPreferences;

import com.blockpanel.app.keepalive.PlayerNotificationHelper;
import com.mccontroller.mc.Json;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 后台三级日志唤醒引擎（L0 硬过滤 -> L1 本地安全正则初筛+7行窗口 -> L2 轻模型无上下文复核 -> L3 主模型记忆注入+单飞锁+高危闸门）。
 * 挂载在应用级 McSessionHolder 中，由保活服务维持运行，熄屏/退后台持续生效。
 */
public final class BackgroundAiWakeEngine {

    public interface Host {
        Map<String, Object> getMcSnapshot();
        Map<String, Object> execCommand(String command, int timeoutMs);
        String getActiveServerName();
        void onAiWakeLog(Map<String, Object> log);
        void onAiPendingConfirm(Map<String, Object> pending);
    }

    private static final int RING_CAPACITY = 50;
    private static final int MAX_REGEX_LEN = 200;
    private static final long POST_WINDOW_DELAY_MS = 1500L;
    private static final int MAX_QUEUE_PER_PROFILE = 5;

    private static final Pattern PAT_HIGH_RISK = Pattern.compile(
            "(?i)^/?(stop|restart|ban-ip|pardon-ip|deop|save-off)(\\s|$)|^/?whitelist\\s+off(\\s|$)|^/?kill\\s+@(a|e)(\\s|$)"
    );
    private static final Pattern PAT_BAN_IP = Pattern.compile("(?i)^/?ban-ip\\s+(\\S+)");
    private static final Pattern PAT_ERROR_LINE = Pattern.compile(
            "(?i)error|exception|failed|unknown|incorrect|invalid|denied|permission|timed out|refused|reset|disconnect|无法|失败|错误|异常|未知|权限|拒绝|超时|断开"
    );

    private final Context appContext;
    private final AiMemoryStore memoryStore;
    private final Host host;

    private final Object ringLock = new Object();
    private final Deque<LogRecord> ringLogs = new ArrayDeque<>(RING_CAPACITY + 4);
    private final AtomicLong logSeq = new AtomicLong(1);

    private final ConcurrentHashMap<String, Long> cooldownMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ProfileFlight> profileFlights = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, Map<String, Object>> pendingActions = new LinkedHashMap<>();
    private final Object pendingLock = new Object();

    private final ScheduledExecutorService windowScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "bp-ai-window");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService routerPool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "bp-ai-router");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService mainPool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "bp-ai-main");
        t.setDaemon(true);
        return t;
    });

    public BackgroundAiWakeEngine(Context ctx, AiMemoryStore memoryStore, Host host) {
        this.appContext = ctx.getApplicationContext();
        this.memoryStore = memoryStore;
        this.host = host;
    }

    /** 终端收到任意新日志时调用（非阻塞） */
    public void onTerminalLine(Map<String, Object> entry) {
        if (entry == null) return;
        String kind = Json.str(entry, "kind", "");
        String text = Json.str(entry, "text", "");
        String ts = Json.str(entry, "ts", nowTimeStr());
        String server = Json.str(entry, "server", host.getActiveServerName());

        long seq = logSeq.getAndIncrement();
        LogRecord rec = new LogRecord(seq, ts, kind, text, server);
        synchronized (ringLock) {
            ringLogs.addLast(rec);
            while (ringLogs.size() > RING_CAPACITY) ringLogs.removeFirst();
        }

        // L0 硬过滤：绝对跳过自己或 Agent 发出的指令，杜绝死循环
        if ("out".equals(kind) || text.isEmpty()) return;

        windowScheduler.execute(() -> evaluateL1(rec));
    }

    private void evaluateL1(LogRecord hit) {
        AiSettings cfg = loadAiSettings();
        if (!cfg.triggersEnabled || !cfg.isConfigured()) return;
        List<TriggerRule> rules = loadTriggerRules();
        if (rules.isEmpty()) return;

        long now = System.currentTimeMillis();
        for (TriggerRule rule : rules) {
            if (!rule.enabled) continue;
            if (!isLogDrivenRule(rule)) continue;

            long cdMs = Math.max(5, rule.cooldownSec) * 1000L;
            Long lastMem = cooldownMap.get(rule.id);
            long lastFired = Math.max(rule.lastFiredAt, lastMem != null ? lastMem : 0L);
            if (now - lastFired < cdMs) continue;

            if (!matchesL1(rule, hit)) continue;

            // L1 命中：立即记录冷却，抓取前 3 行 + 命中行，并延迟 1.5s 收齐后 3 行
            cooldownMap.put(rule.id, now);
            final List<String> preLines = snapshotPreLines(hit.seq, 3);
            final String profileId = loadActiveProfileId();

            emitWakeLog(rule.id, "regex", true, "L1 本地初筛命中，等待 1.5s 聚合后文堆栈", Collections.<String>emptyList());

            windowScheduler.schedule(() -> {
                List<String> postLines = snapshotPostLines(hit.seq, 3);
                List<String> windowLines = new ArrayList<>(preLines.size() + 1 + postLines.size());
                windowLines.addAll(preLines);
                windowLines.add(hit.format());
                windowLines.addAll(postLines);
                String windowText = joinLines(windowLines);

                if (rule.useRouterModel) {
                    routerPool.execute(() -> runL2Router(cfg, profileId, rule, hit, windowText));
                } else {
                    enqueueL3Main(cfg, profileId, rule, hit, windowText, "L1 直通主模型");
                }
            }, POST_WINDOW_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void runL2Router(AiSettings cfg, String profileId, TriggerRule rule, LogRecord hit, String windowText) {
        String routerMdl = (cfg.routerModel != null && !cfg.routerModel.trim().isEmpty())
                ? cfg.routerModel.trim() : cfg.model;
        try {
            List<Object> messages = new ArrayList<>();
            messages.add(msg("system",
                    "你是 Minecraft 服务器日志复核路由器。禁止输出任何非 JSON 文字，必须严格返回："
                            + "{\"wake\":true或false,\"reason\":\"简短中文判断理由\"}。"
                            + "仅当日志窗口真实满足规则意图且需要管理员/Agent 介入时 wake=true，误报或噪音返回 wake=false。"));
            messages.add(msg("user",
                    "【触发规则】" + rule.name + "\n"
                            + "【规则意图】" + rule.prompt + "\n"
                            + "【前后文日志窗口（最多7行）】\n" + windowText));

            String content = AiAssistantClient.chatCompletion(
                    cfg.baseUrl, cfg.apiKey, routerMdl, messages, 0.0, 20000);
            Map<String, Object> parsed = parseJsonObjectSafe(content);
            boolean wake = parsed != null && Json.bool(parsed, "wake", false);
            String reason = parsed != null ? Json.str(parsed, "reason", "") : "Router 返回非 JSON，已静默拦截";

            emitWakeLog(rule.id, "router", wake, reason, Collections.<String>emptyList());
            if (wake) {
                enqueueL3Main(cfg, profileId, rule, hit, windowText, reason);
            }
        } catch (Throwable e) {
            String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            emitWakeLog(rule.id, "router", false, "L2 复核请求失败: " + err, Collections.<String>emptyList());
        }
    }

    private void enqueueL3Main(AiSettings cfg, String profileId, TriggerRule rule, LogRecord hit, String windowText, String routerReason) {
        ProfileFlight flight = profileFlights.computeIfAbsent(profileId, k -> new ProfileFlight());
        MainJob job = new MainJob(cfg, profileId, rule, hit, windowText, routerReason);
        boolean shouldStart = false;
        synchronized (flight.queue) {
            if (flight.queue.size() < MAX_QUEUE_PER_PROFILE) {
                flight.queue.addLast(job);
            }
            if (flight.running.compareAndSet(false, true)) {
                shouldStart = true;
            }
        }
        if (shouldStart) {
            mainPool.execute(() -> drainProfileFlight(flight));
        }
    }

    private void drainProfileFlight(ProfileFlight flight) {
        while (true) {
            MainJob job;
            synchronized (flight.queue) {
                job = flight.queue.pollFirst();
                if (job == null) {
                    flight.running.set(false);
                    return;
                }
            }
            try {
                executeL3MainJob(job);
            } catch (Throwable e) {
                String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                emitWakeLog(job.rule.id, "main", false, "L3 执行异常: " + err, Collections.<String>emptyList());
            }
        }
    }

    private void executeL3MainJob(MainJob job) throws Exception {
        Map<String, Object> fullSnap = host.getMcSnapshot();
        Map<String, Object> compactSnap = buildCompactSnapshot(fullSnap);
        String onlineState = Json.str(fullSnap, "state", "disconnected");

        List<Map<String, Object>> coreMemories = memoryStore.listMemories(job.profileId, "core");
        List<Map<String, Object>> topMemories = memoryStore.searchMemories(
                job.profileId, job.windowText + " " + job.rule.prompt, 5);

        String resolvedPrompt = resolveTemplate(job.rule.prompt, job.hit, fullSnap);

        List<Object> messages = new ArrayList<>();
        messages.add(msg("system",
                "你是 BlockPanel 后台运维主 Agent。请结合服务器快照、核心规则档案、历史经验与本次日志窗口做出处置。\n"
                        + "必须严格只输出一个 JSON 对象，禁止额外文本：\n"
                        + "{\"thought\":\"简短分析\",\"reply\":\"处置说明\",\"commands\":[\"/指令1\"],\"memorySummary\":\"可选：值得长期记住的一句话经验，无则留空\",\"notify\":{\"title\":\"可选主动通知标题\",\"body\":\"通知正文\",\"urgent\":false}}\n"
                        + "安全红线：严禁生成针对 127.0.0.1 / localhost / ::1 的 ban-ip 指令；无必要操作时 commands 返回空数组 []；仅在确实需要提醒管理员时才填写 notify，否则省略 notify。"));

        StringBuilder userCtx = new StringBuilder();
        userCtx.append("【触发规则】").append(job.rule.name).append("\n");
        userCtx.append("【执行指令/目标】").append(resolvedPrompt).append("\n");
        if (job.routerReason != null && !job.routerReason.isEmpty()) {
            userCtx.append("【L2复核说明】").append(job.routerReason).append("\n");
        }
        userCtx.append("【服务器实时快照】\n").append(Json.stringify(compactSnap)).append("\n");
        if (!coreMemories.isEmpty()) {
            userCtx.append("【Core 核心规则档案】\n").append(formatMemoriesForPrompt(coreMemories, 8)).append("\n");
        }
        if (!topMemories.isEmpty()) {
            userCtx.append("【检索命中的历史经验 Top 5】\n").append(formatMemoriesForPrompt(topMemories, 5)).append("\n");
        }
        userCtx.append("【本次日志上下文窗口】\n").append(job.windowText);

        messages.add(msg("user", userCtx.toString()));

        String raw = AiAssistantClient.chatCompletion(
                job.cfg.baseUrl, job.cfg.apiKey, job.cfg.model, messages, 0.2, 45000);
        Map<String, Object> parsed = parseJsonObjectSafe(raw);
        if (parsed == null) {
            emitWakeLog(job.rule.id, "main", true, "主模型返回文本: " + truncate(raw, 120), Collections.<String>emptyList());
            return;
        }

        String reply = Json.str(parsed, "reply", Json.str(parsed, "thought", "已完成处理"));
        String memSummary = Json.str(parsed, "memorySummary", "").trim();
        if (!memSummary.isEmpty()) {
            try {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("profile_id", job.profileId);
                m.put("category", "summary");
                m.put("tags", job.rule.name);
                m.put("content", memSummary);
                memoryStore.upsertMemory(m);
            } catch (Throwable ignored) {}
        }

        if (job.cfg.aiNotifyEnabled) {
            Object notifyObj = parsed.get("notify");
            if (notifyObj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> nm = (Map<String, Object>) notifyObj;
                String nTitle = Json.str(nm, "title", "").trim();
                String nBody = Json.str(nm, "body", "").trim();
                boolean nUrgent = Json.bool(nm, "urgent", false);
                if (!nTitle.isEmpty() || !nBody.isEmpty()) {
                    PlayerNotificationHelper.notifyAiAlert(
                            appContext,
                            host.getActiveServerName(),
                            nTitle.isEmpty() ? ("AI 提醒 · " + job.rule.name) : nTitle,
                            nBody.isEmpty() ? reply : nBody,
                            nUrgent
                    );
                }
            }
        }

        List<String> executedCmds = new ArrayList<>();
        Object cmdsObj = parsed.get("commands");
        if (cmdsObj instanceof List) {
            for (Object o : (List<?>) cmdsObj) {
                String cmd = o == null ? "" : String.valueOf(o).trim();
                if (cmd.isEmpty()) continue;

                // 不可绕过的红线 1：拦截回环 IP ban-ip
                if (isLoopbackBanCommand(cmd)) {
                    executedCmds.add("[已拦截回环封禁] " + cmd);
                    continue;
                }

                // 不可绕过的红线 2：高危指令绝对禁止后台自动执行 -> 入待确认队列 + 高优先级系统通知 + 推送前端
                if (isHighRiskCommand(cmd)) {
                    Map<String, Object> pending = enqueuePendingConfirm(
                            job.profileId, job.rule.name, cmd, reply);
                    PlayerNotificationHelper.notifyAiPendingConfirm(
                            appContext, host.getActiveServerName(), job.rule.name, cmd, reply);
                    host.onAiPendingConfirm(pending);
                    executedCmds.add("[高危待确认] " + cmd);
                    continue;
                }

                if (job.cfg.autoExec && "online".equals(onlineState)) {
                    host.execCommand(cmd, 2500);
                    executedCmds.add(cmd);
                } else {
                    executedCmds.add("[仅建议] " + cmd);
                }
            }
        }

        emitWakeLog(job.rule.id, "main", true, reply, executedCmds);
    }

    private Map<String, Object> enqueuePendingConfirm(String profileId, String triggerName, String command, String reason) {
        String id = "pend_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 6);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("profileId", profileId);
        item.put("triggerName", triggerName);
        item.put("command", command);
        item.put("reason", reason != null ? reason : "");
        item.put("ts", nowTimeStr());
        synchronized (pendingLock) {
            pendingActions.put(id, item);
            while (pendingActions.size() > 30) {
                String firstKey = pendingActions.keySet().iterator().next();
                pendingActions.remove(firstKey);
            }
        }
        return item;
    }

    public List<Map<String, Object>> getPendingAiActions() {
        synchronized (pendingLock) {
            return new ArrayList<>(pendingActions.values());
        }
    }

    public Map<String, Object> resolvePendingAiAction(String actionId, boolean approve) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", actionId);
        res.put("approved", approve);

        Map<String, Object> item;
        synchronized (pendingLock) {
            item = pendingActions.remove(actionId);
        }
        if (item == null) {
            res.put("ok", false);
            res.put("error", "未找到待确认指令或已处理");
            return res;
        }
        String cmd = Json.str(item, "command", "");
        res.put("command", cmd);

        if (!approve) {
            res.put("ok", true);
            res.put("executed", false);
            return res;
        }

        // 即便人工确认，仍然死守 127.0.0.1 回环封禁红线
        if (isLoopbackBanCommand(cmd)) {
            res.put("ok", false);
            res.put("executed", false);
            res.put("error", "安全拦截：禁止封禁 127.0.0.1 / localhost / ::1 回环地址");
            return res;
        }

        Map<String, Object> execRes = host.execCommand(cmd, 2500);
        res.put("ok", Json.bool(execRes, "ok", false));
        res.put("executed", true);
        res.put("execResult", execRes);
        return res;
    }

    /** 本地干测：用最近 limit（默认 50）条真实终端日志测试正则或关键词命中情况 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dryRunTriggerRegex(String regexOrKeywordsJson, int limit) {
        int maxScan = Math.max(1, Math.min(RING_CAPACITY, limit <= 0 ? RING_CAPACITY : limit));
        String compiledRegex = "";
        List<String> keywords = new ArrayList<>();

        if (regexOrKeywordsJson != null && !regexOrKeywordsJson.trim().isEmpty()) {
            String trimmed = regexOrKeywordsJson.trim();
            if (trimmed.startsWith("{")) {
                try {
                    Map<String, Object> m = Json.parseObject(trimmed);
                    compiledRegex = Json.str(m, "compiledRegex", Json.str(m, "regex", "")).trim();
                    Object kwObj = m.get("keywords");
                    if (kwObj instanceof List) {
                        for (Object o : (List<?>) kwObj) {
                            if (o != null && !String.valueOf(o).trim().isEmpty()) {
                                keywords.add(String.valueOf(o).trim());
                            }
                        }
                    }
                    String singleMatch = Json.str(m, "match", "").trim();
                    if (!singleMatch.isEmpty() && keywords.isEmpty()) keywords.add(singleMatch);
                } catch (Throwable e) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("ok", false);
                    err.put("valid", false);
                    err.put("matchCount", 0);
                    err.put("sampleMatches", Collections.emptyList());
                    err.put("error", "参数 JSON 解析失败: " + e.getMessage());
                    return err;
                }
            } else {
                compiledRegex = trimmed;
            }
        }

        RegexCheck check = null;
        if (!compiledRegex.isEmpty()) {
            check = validateAndCompileSafeRegex(compiledRegex);
        }

        List<LogRecord> snapshot;
        synchronized (ringLock) {
            snapshot = new ArrayList<>(ringLogs);
        }
        int start = Math.max(0, snapshot.size() - maxScan);

        int matchCount = 0;
        List<String> samples = new ArrayList<>();
        for (int i = start; i < snapshot.size(); i++) {
            LogRecord r = snapshot.get(i);
            if ("out".equals(r.kind) || r.text.isEmpty()) continue;
            boolean hit = false;
            if (check != null && check.valid && check.pattern != null) {
                try {
                    hit = check.pattern.matcher(r.text).find();
                } catch (Throwable ignored) {}
            } else if (!keywords.isEmpty()) {
                String lower = r.text.toLowerCase(Locale.ROOT);
                for (String kw : keywords) {
                    if (lower.contains(kw.toLowerCase(Locale.ROOT))) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                matchCount++;
                if (samples.size() < 8) samples.add(r.format());
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("valid", check == null ? !keywords.isEmpty() : check.valid);
        out.put("matchCount", matchCount);
        out.put("sampleMatches", samples);
        if (check != null && !check.valid && check.error != null) {
            out.put("error", check.error);
        }
        return out;
    }

    // ---------- 安全正则校验与防 ReDoS ----------
    public static RegexCheck validateAndCompileSafeRegex(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new RegexCheck(false, null, "正则不能为空");
        }
        String regex = raw.trim();
        if (regex.length() > MAX_REGEX_LEN) {
            return new RegexCheck(false, null, "正则长度超过限制（最大 " + MAX_REGEX_LEN + " 字符）");
        }
        // 禁止反向引用 (\1..\9, \k<name>)
        if (Pattern.compile("\\\\[1-9]|\\\\k<").matcher(regex).find()) {
            return new RegexCheck(false, null, "安全限制：禁止使用正则反向引用");
        }
        // 禁止嵌套量词 (例如 (a+)+, (.*)*, [a-z]+*, a{2,}+)
        if (hasNestedQuantifiers(regex)) {
            return new RegexCheck(false, null, "安全限制：检测到嵌套量词（防 ReDoS 回溯）");
        }
        try {
            Pattern p = Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
            return new RegexCheck(true, p, null);
        } catch (Throwable e) {
            return new RegexCheck(false, null, "正则语法错误: " + e.getMessage());
        }
    }

    private static boolean hasNestedQuantifiers(String regex) {
        boolean escaped = false;
        boolean inCharClass = false;
        boolean prevWasQuantifier = false;
        Deque<Boolean> groupHasQuantifier = new ArrayDeque<>();

        for (int i = 0; i < regex.length(); i++) {
            char c = regex.charAt(i);
            if (escaped) {
                escaped = false;
                prevWasQuantifier = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (inCharClass) {
                if (c == ']') inCharClass = false;
                continue;
            }
            if (c == '[') {
                inCharClass = true;
                prevWasQuantifier = false;
                continue;
            }
            if (c == '(') {
                groupHasQuantifier.push(Boolean.FALSE);
                prevWasQuantifier = false;
                continue;
            }
            if (c == ')') {
                boolean innerHadQ = !groupHasQuantifier.isEmpty() && Boolean.TRUE.equals(groupHasQuantifier.pop());
                if (innerHadQ && !groupHasQuantifier.isEmpty()) {
                    groupHasQuantifier.pop();
                    groupHasQuantifier.push(Boolean.TRUE);
                }
                if (innerHadQ && i + 1 < regex.length()) {
                    char next = regex.charAt(i + 1);
                    if (next == '+' || next == '*' || next == '{') return true;
                }
                prevWasQuantifier = false;
                continue;
            }
            boolean isQuant = (c == '+' || c == '*' || c == '{');
            if (isQuant) {
                if (prevWasQuantifier) return true;
                if (!groupHasQuantifier.isEmpty()) {
                    groupHasQuantifier.pop();
                    groupHasQuantifier.push(Boolean.TRUE);
                }
                prevWasQuantifier = true;
            } else if (c == '?') {
                // 允许非贪婪修饰符如 +? *?，但不允许连续 ??
                if (i > 0 && regex.charAt(i - 1) == '?') return true;
            } else {
                prevWasQuantifier = false;
            }
        }
        return false;
    }

    public static boolean isHighRiskCommand(String cmd) {
        if (cmd == null) return false;
        return PAT_HIGH_RISK.matcher(cmd.trim()).find();
    }

    public static boolean isLoopbackBanCommand(String cmd) {
        if (cmd == null) return false;
        Matcher m = PAT_BAN_IP.matcher(cmd.trim());
        if (!m.find()) return false;
        String target = m.group(1).trim().toLowerCase(Locale.ROOT).replaceAll("^\\[|\\]$", "");
        return "localhost".equals(target)
                || "::1".equals(target)
                || "0:0:0:0:0:0:0:1".equals(target)
                || "0.0.0.0".equals(target)
                || "::ffff:127.0.0.1".equals(target)
                || target.startsWith("127.");
    }

    // ---------- 规则读取与匹配辅助 ----------
    private boolean isLogDrivenRule(TriggerRule r) {
        if (!r.compiledRegex.isEmpty() || !r.keywords.isEmpty()) return true;
        return "chat_contains".equals(r.event) || "term_error".equals(r.event) || "keyword_hit".equals(r.event);
    }

    private boolean matchesL1(TriggerRule rule, LogRecord hit) {
        if (!rule.compiledRegex.isEmpty()) {
            RegexCheck rc = validateAndCompileSafeRegex(rule.compiledRegex);
            if (rc.valid && rc.pattern != null) {
                try {
                    return rc.pattern.matcher(hit.text).find();
                } catch (Throwable ignored) {}
            }
            // 正则非法或不安全时降级为 keywords 大小写不敏感子串匹配
            return matchesKeywords(rule.keywords, hit.text);
        }
        if (!rule.keywords.isEmpty()) {
            return matchesKeywords(rule.keywords, hit.text);
        }
        if ("term_error".equals(rule.event)) {
            if (!"warn".equals(hit.kind) && !PAT_ERROR_LINE.matcher(hit.text).find()) return false;
            return rule.match.isEmpty() || hit.text.toLowerCase(Locale.ROOT).contains(rule.match.toLowerCase(Locale.ROOT));
        }
        if ("chat_contains".equals(rule.event) || "keyword_hit".equals(rule.event)) {
            return !rule.match.isEmpty() && hit.text.toLowerCase(Locale.ROOT).contains(rule.match.toLowerCase(Locale.ROOT));
        }
        return false;
    }

    private static boolean matchesKeywords(List<String> keywords, String text) {
        if (keywords == null || keywords.isEmpty() || text == null) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        for (String kw : keywords) {
            if (kw != null && !kw.isEmpty() && lower.contains(kw.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private List<String> snapshotPreLines(long hitSeq, int count) {
        List<String> pre = new ArrayList<>(count);
        synchronized (ringLock) {
            List<LogRecord> all = new ArrayList<>(ringLogs);
            for (int i = all.size() - 1; i >= 0 && pre.size() < count; i--) {
                LogRecord r = all.get(i);
                if (r.seq < hitSeq) pre.add(0, r.format());
            }
        }
        return pre;
    }

    private List<String> snapshotPostLines(long hitSeq, int count) {
        List<String> post = new ArrayList<>(count);
        synchronized (ringLock) {
            for (LogRecord r : ringLogs) {
                if (r.seq > hitSeq) {
                    post.add(r.format());
                    if (post.size() >= count) break;
                }
            }
        }
        return post;
    }

    private void emitWakeLog(String triggerId, String stage, boolean woke, String reason, List<String> commands) {
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("ts", nowTimeStr());
        log.put("triggerId", triggerId != null ? triggerId : "");
        log.put("stage", stage);
        log.put("woke", woke);
        log.put("reason", reason != null ? reason : "");
        log.put("commands", commands != null ? commands : Collections.emptyList());
        host.onAiWakeLog(log);
    }

    private AiSettings loadAiSettings() {
        AiSettings s = new AiSettings();
        try {
            SharedPreferences sp = appContext.getSharedPreferences("blockpanel_prefs", Context.MODE_PRIVATE);
            String raw = sp.getString("aiConfig", "");
            if (raw != null && !raw.isEmpty()) {
                Map<String, Object> m = Json.parseObject(raw);
                s.baseUrl = Json.str(m, "baseUrl", "https://api.deepseek.com/v1").trim();
                s.apiKey = Json.str(m, "apiKey", "").trim();
                s.model = Json.str(m, "model", "deepseek-chat").trim();
                s.routerModel = Json.str(m, "routerModel", "").trim();
                s.autoExec = Json.bool(m, "autoExec", true);
                s.triggersEnabled = Json.bool(m, "triggersEnabled", true);
                s.aiNotifyEnabled = Json.bool(m, "aiNotifyEnabled", true);
            }
        } catch (Throwable ignored) {}
        return s;
    }

    @SuppressWarnings("unchecked")
    private List<TriggerRule> loadTriggerRules() {
        List<TriggerRule> out = new ArrayList<>();
        try {
            SharedPreferences sp = appContext.getSharedPreferences("blockpanel_prefs", Context.MODE_PRIVATE);
            String raw = sp.getString("aiTriggers", "");
            if (raw == null || raw.isEmpty()) return out;
            Object parsed = Json.parse(raw);
            if (!(parsed instanceof List)) return out;
            for (Object o : (List<?>) parsed) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) o;
                TriggerRule r = new TriggerRule();
                r.id = Json.str(m, "id", "");
                r.name = Json.str(m, "name", "未命名触发器");
                r.enabled = Json.bool(m, "enabled", true);
                r.event = Json.str(m, "event", "");
                r.match = Json.str(m, "match", "").trim();
                r.prompt = Json.str(m, "prompt", "").trim();
                r.compiledRegex = Json.str(m, "compiledRegex", "").trim();
                r.useRouterModel = Json.bool(m, "useRouterModel", false);
                r.cooldownSec = Math.max(5, Json.num(m, "cooldownSec", 30));
                Object lf = m.get("lastFiredAt");
                if (lf instanceof Number) r.lastFiredAt = ((Number) lf).longValue();
                Object kwObj = m.get("keywords");
                if (kwObj instanceof List) {
                    for (Object k : (List<?>) kwObj) {
                        if (k != null && !String.valueOf(k).trim().isEmpty()) {
                            r.keywords.add(String.valueOf(k).trim());
                        }
                    }
                }
                if (!r.id.isEmpty() && !r.prompt.isEmpty()) out.add(r);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private String loadActiveProfileId() {
        try {
            SharedPreferences sp = appContext.getSharedPreferences("blockpanel_prefs", Context.MODE_PRIVATE);
            String raw = sp.getString("activeProfileId", "default");
            if (raw != null && !raw.isEmpty()) {
                String clean = raw.replace("\"", "").trim();
                if (!clean.isEmpty()) return clean;
            }
        } catch (Throwable ignored) {}
        return "default";
    }

    private static Map<String, Object> buildCompactSnapshot(Map<String, Object> snap) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (snap == null) return m;
        String[] keys = {"state", "version", "loaderName", "username", "opLevel",
                "onlinePlayers", "maxPlayers", "worldTimeSlot", "worldWeather", "worldDifficulty"};
        for (String k : keys) {
            if (snap.containsKey(k)) m.put(k, snap.get(k));
        }
        Object players = snap.get("players");
        if (players instanceof List) {
            List<String> names = new ArrayList<>();
            for (Object p : (List<?>) players) {
                if (p instanceof Map) {
                    @SuppressWarnings("unchecked")
                    String u = Json.str((Map<String, Object>) p, "username", "");
                    if (!u.isEmpty()) names.add(u);
                }
            }
            m.put("players", names);
        }
        return m;
    }

    private static String formatMemoriesForPrompt(List<Map<String, Object>> list, int maxItems) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(maxItems, list.size());
        for (int i = 0; i < n; i++) {
            Map<String, Object> m = list.get(i);
            sb.append("- [").append(Json.str(m, "category", "playbook")).append("] ");
            String tags = Json.str(m, "tags", "");
            if (!tags.isEmpty()) sb.append("(").append(tags).append(") ");
            sb.append(Json.str(m, "content", "")).append("\n");
        }
        return sb.toString().trim();
    }

    private static String resolveTemplate(String tpl, LogRecord hit, Map<String, Object> snap) {
        String player = extractPlayer(hit.text);
        int online = snap != null ? Json.num(snap, "onlinePlayers", 0) : 0;
        return tpl
                .replace("{{player}}", player.isEmpty() ? "目标玩家" : player)
                .replace("{{text}}", hit.text)
                .replace("{{online}}", String.valueOf(online))
                .replace("{{time}}", nowTimeStr());
    }

    private static String extractPlayer(String text) {
        if (text == null) return "";
        Matcher m1 = Pattern.compile("^<([^>]{1,24})>\\s").matcher(text);
        if (m1.find()) return m1.group(1).trim();
        Matcher m2 = Pattern.compile("^\\[([^\\]]{1,24})\\]\\s").matcher(text);
        if (m2.find()) return m2.group(1).trim();
        return "";
    }

    private static Map<String, Object> msg(String role, String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private static Map<String, Object> parseJsonObjectSafe(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        Matcher fence = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE).matcher(s);
        if (fence.find()) s = fence.group(1).trim();
        try { return Json.parseObject(s); } catch (Throwable ignored) {}
        int first = s.indexOf('{');
        int last = s.lastIndexOf('}');
        if (first >= 0 && last > first) {
            try { return Json.parseObject(s.substring(first, last + 1)); } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    private static String nowTimeStr() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "..." : s;
    }

    public static final class RegexCheck {
        public final boolean valid;
        public final Pattern pattern;
        public final String error;
        RegexCheck(boolean valid, Pattern pattern, String error) {
            this.valid = valid;
            this.pattern = pattern;
            this.error = error;
        }
    }

    private static final class LogRecord {
        final long seq;
        final String ts;
        final String kind;
        final String text;
        final String server;
        LogRecord(long seq, String ts, String kind, String text, String server) {
            this.seq = seq;
            this.ts = ts;
            this.kind = kind;
            this.text = text;
            this.server = server;
        }
        String format() {
            return "[" + ts + "][" + kind + "] " + text;
        }
    }

    private static final class AiSettings {
        String baseUrl = "https://api.deepseek.com/v1";
        String apiKey = "";
        String model = "deepseek-chat";
        String routerModel = "";
        boolean autoExec = true;
        boolean triggersEnabled = true;
        boolean aiNotifyEnabled = true;

        boolean isConfigured() {
            if (baseUrl.isEmpty()) return false;
            boolean local = Pattern.compile("(?i)^https?://(127\\.0\\.0\\.1|localhost|192\\.168\\.|10\\.)")
                    .matcher(baseUrl).find();
            return local || !apiKey.isEmpty();
        }
    }

    private static final class TriggerRule {
        String id = "";
        String name = "";
        boolean enabled = true;
        String event = "";
        String match = "";
        String prompt = "";
        String compiledRegex = "";
        List<String> keywords = new ArrayList<>();
        boolean useRouterModel = false;
        int cooldownSec = 30;
        long lastFiredAt = 0L;
    }

    private static final class ProfileFlight {
        final AtomicBoolean running = new AtomicBoolean(false);
        final Deque<MainJob> queue = new ArrayDeque<>();
    }

    private static final class MainJob {
        final AiSettings cfg;
        final String profileId;
        final TriggerRule rule;
        final LogRecord hit;
        final String windowText;
        final String routerReason;
        MainJob(AiSettings cfg, String profileId, TriggerRule rule, LogRecord hit, String windowText, String routerReason) {
            this.cfg = cfg;
            this.profileId = profileId;
            this.rule = rule;
            this.hit = hit;
            this.windowText = windowText;
            this.routerReason = routerReason;
        }
    }
}
