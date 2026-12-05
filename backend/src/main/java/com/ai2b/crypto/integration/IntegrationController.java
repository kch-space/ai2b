package com.ai2b.crypto.integration;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/integrations")
public class IntegrationController {
    private final IntegrationService configs;
    private final IntegrationClients clients;
    private final Clock clock;
    private final Map<String,AtomicBoolean> busy=new ConcurrentHashMap<>();
    private final Map<String,java.time.Instant> next=new ConcurrentHashMap<>();
    public IntegrationController(IntegrationService configs,IntegrationClients clients,Clock clock) {this.configs=configs;this.clients=clients;this.clock=clock;}
    public record Confirmation(boolean confirmed,long version) { }
    @GetMapping public Map<String,Object> get() {return configs.overview();}
    @GetMapping("/audit") public Map<String,Object> audits() {return Map.of("items",configs.audits());}
    @PutMapping("/{kind}") public Map<String,Object> save(@PathVariable String kind,@RequestBody IntegrationService.Update update) {return configs.save(kind.toUpperCase(Locale.ROOT),update);}
    @PostMapping("/{kind}/test/{action}") public Map<String,Object> test(@PathVariable String kind,@PathVariable String action,@RequestBody Confirmation confirmation) {
        kind=kind.toUpperCase(Locale.ROOT);
        if(!Set.of("TELEGRAM","AI").contains(kind)||!(kind.equals("TELEGRAM") ? Set.of("connect","send","chats") : Set.of("connect","reply")).contains(action))throw new IntegrationException(404,"测试操作不存在");
        if(!confirmation.confirmed())throw new IntegrationException(400,"需要明确确认外部请求；发送/模型调用可能产生消息或费用");
        AtomicBoolean lock=busy.computeIfAbsent(kind,k->new AtomicBoolean());
        if(!lock.compareAndSet(false,true))throw new IntegrationException(409,"该集成正在执行请求，请勿重复提交");
        try {
            if(clock.instant().isBefore(next.getOrDefault(kind,java.time.Instant.EPOCH)))throw new IntegrationException(429,"测试请求过于频繁，请稍后重试");
            next.put(kind,clock.instant().plusSeconds(10));
            var snapshot = configs.ready(kind, false);
            if(snapshot.version()!=confirmation.version())throw new IntegrationException(409,"配置已变更，请重新读取后测试");
            configs.audit(kind,action.toUpperCase(Locale.ROOT),"REQUESTED","Explicit local user confirmation");
            Map<String,Object> result;
            if(kind.equals("TELEGRAM")) {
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
            if(action.equals("chats") && configs.config(kind).version()!=snapshot.version())throw new IntegrationException(409,"配置已变更，请刷新后重新获取 Chat ID");
            configs.audit(kind,action.toUpperCase(Locale.ROOT),"SUCCESS","Provider returned validated response");
            return result;
        } catch(IntegrationException e) {configs.audit(kind,action.toUpperCase(Locale.ROOT),"FAILED",e.getMessage());throw e;}
        finally {lock.set(false);}
    }
    @ExceptionHandler(IntegrationException.class) public ResponseEntity<?> error(IntegrationException e) {return ResponseEntity.status(e.status).body(Map.of("message",e.getMessage()));}
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class) public ResponseEntity<?> invalid(){return ResponseEntity.badRequest().body(Map.of("message","配置请求格式无效"));}
}
