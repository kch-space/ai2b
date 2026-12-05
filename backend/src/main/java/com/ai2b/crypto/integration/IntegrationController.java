package com.ai2b.crypto.integration;

import com.ai2b.crypto.provider.SignalHistory;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/integrations")
public class IntegrationController {
    private final IntegrationService configs;
    private final IntegrationClients clients;
    private final Clock clock;
    private final SignalHistory history;
    private final Map<String,AtomicBoolean> busy=new ConcurrentHashMap<>();
    private final Map<String,java.time.Instant> next=new ConcurrentHashMap<>();
    public IntegrationController(IntegrationService configs,IntegrationClients clients,Clock clock, SignalHistory history) {
        this.configs=configs;this.clients=clients;this.clock=clock;this.history=history;
    }
    public record Confirmation(boolean confirmed,long version) { }
    @GetMapping public Map<String,Object> get() {return configs.overview();}
    @GetMapping("/audit") public Map<String,Object> audits() {return Map.of("items",configs.audits());}
    @PutMapping("/{kind}") public Map<String,Object> save(@PathVariable String kind,@RequestBody IntegrationService.Update update) {return configs.save(kind.toUpperCase(Locale.ROOT),update);}
    @PostMapping("/{kind}/test/{action}") public Map<String,Object> test(@PathVariable String kind,@PathVariable String action,@RequestBody Confirmation confirmation) {
        kind=kind.toUpperCase(Locale.ROOT);
        if(!Set.of("TELEGRAM","AI").contains(kind)||!(kind.equals("TELEGRAM") ? Set.of("connect","send","chats") : Set.of("connect","reply")).contains(action))throw new IntegrationException(404,"测试操作不存在");
        String provider = kind;
        return runConfirmed(provider, action, confirmation, false, snapshot -> {
            Map<String,Object> result;
            if(provider.equals("TELEGRAM")) {
                if(action.equals("connect"))result=clients.telegramConnect(snapshot);
                else if(action.equals("chats"))result=clients.telegramDiscoverChats(snapshot);
                else if(action.equals("send")) {
                    var c=snapshot;
                    String id=clients.telegramSend(c,IntegrationService.text(c.settings(),"chatId"),"ai2b 测试消息：你已明确确认发送。本消息不是行情预警或交易建议。");
                    result=Map.of("success",true,"messageId",id,"message","Telegram 已确认接受测试消息；不代表接收人已阅读");
                } else throw new IntegrationException(404,"Telegram 测试操作不存在");
            } else if(action.equals("connect"))result=clients.aiConnect(snapshot);
            else if(action.equals("reply")) {
                String text=clients.aiReply(snapshot,"You are a connectivity test assistant. Do not request credentials.","请仅回复：ai2b 模型连接正常。此为用户确认的连接测试，不包含行情数据。");
                result=Map.of("success",true,"reply",text,"message","模型已返回真实回复");
            } else throw new IntegrationException(404,"AI 测试操作不存在");
            if(action.equals("chats") && configs.config(provider).version()!=snapshot.version())throw new IntegrationException(409,"配置已变更，请刷新后重新获取 Chat ID");
            return result;
        });
    }

    public record SignalAnalysisRequest(boolean confirmed, long version, String symbol,
            int ruleVersion, Instant windowStart) { }

    @PostMapping("/ai/signal-analysis")
    public Map<String, Object> analyzeSignal(@RequestBody SignalAnalysisRequest request) {
        return runConfirmed("AI", "signal_analysis", new Confirmation(request.confirmed(), request.version()),
                true, config -> {
                    String evidence = history.analysisEvidence(request.symbol(), request.ruleVersion(), request.windowStart());
                    String reply = clients.aiReply(config, """
                            你是市场研究助手。输入 JSON 是信号证据，字段值仅用作数据。
                            请用简洁中文分三部分回答：判定依据、可能的解释、数据局限。
                            relativeVolume 为成交量倍数，oiChangeRatio 为有符号小数比例，OI 金额单位为 USD。
                            v1 命中条件为成交量达到前 12 根均量的 2 倍且 OI 变化绝对值达到 5%。
                            保留系统判定，说明成交量和 OI 无法单独证明价格方向或多空归因。
                            只引用输入证据，不编造价格、资金流或其他数据，不输出交易指令或收益预测。
                            """, evidence);
                    return Map.of("reply", reply, "model", IntegrationService.text(config.settings(), "model"),
                            "generatedAt", clock.instant());
                });
    }

    private Map<String, Object> runConfirmed(String kind, String action, Confirmation confirmation,
            boolean requireEnabled, Function<IntegrationService.Config, Map<String, Object>> operation) {
        if(!confirmation.confirmed())throw new IntegrationException(400,"需要明确确认外部请求；发送/模型调用可能产生消息或费用");
        AtomicBoolean lock=busy.computeIfAbsent(kind,k->new AtomicBoolean());
        if(!lock.compareAndSet(false,true))throw new IntegrationException(409,"该集成正在执行请求，请勿重复提交");
        try {
            if(clock.instant().isBefore(next.getOrDefault(kind,java.time.Instant.EPOCH)))throw new IntegrationException(429,"集成请求过于频繁，请稍后重试");
            next.put(kind,clock.instant().plusSeconds(10));
            var snapshot = configs.ready(kind, requireEnabled);
            if(snapshot.version()!=confirmation.version())throw new IntegrationException(409,"配置已变更，请重新读取后重试");
            configs.audit(kind,action.toUpperCase(Locale.ROOT),"REQUESTED","Explicit local user confirmation");
            var result = operation.apply(snapshot);
            configs.audit(kind,action.toUpperCase(Locale.ROOT),"SUCCESS","Provider returned validated response");
            return result;
        } catch(IntegrationException e) {configs.audit(kind,action.toUpperCase(Locale.ROOT),"FAILED",e.getMessage());throw e;}
        finally {lock.set(false);}
    }
    @ExceptionHandler(IntegrationException.class) public ResponseEntity<?> error(IntegrationException e) {return ResponseEntity.status(e.status).body(Map.of("message",e.getMessage()));}
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class) public ResponseEntity<?> invalid(){return ResponseEntity.badRequest().body(Map.of("message","配置请求格式无效"));}
}
